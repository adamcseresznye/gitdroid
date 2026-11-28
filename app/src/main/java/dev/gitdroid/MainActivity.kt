package dev.gitdroid

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var store: Store
    private var repos = emptyList<Repo>()
    private var confirmDialog: AlertDialog? = null
    private var loadingRepos = false

    private val lines = intArrayOf(
        R.color.line_orange, R.color.line_blue, R.color.line_green, R.color.line_purple, R.color.line_amber,
    )

    private val adapter = object : BaseAdapter() {
        override fun getCount() = repos.size
        override fun getItem(position: Int) = repos[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled ?: layoutInflater.inflate(R.layout.row, parent, false)
            val repo = repos[position]
            val busy = Syncer.running[repo.name]
            val color = getColor(lines[position % lines.size])
            row.findViewById<RailView>(R.id.rail).apply {
                this.color = color
                moving = busy != null
            }
            row.findViewById<TextView>(R.id.name).text = repo.name.substringAfter('/')
            row.findViewById<TextView>(R.id.place).text =
                "${repo.name.substringBefore('/')} · ${shortPath(repo.dir)}"
            row.findViewById<TextView>(R.id.status).apply {
                text = busy ?: repo.status
                val failed = busy == null && (repo.status.startsWith("Failed") || repo.status.startsWith("Not synced:"))
                setTextColor(getColor(if (failed) R.color.error else R.color.ink))
            }
            row.findViewById<Button>(R.id.sync).apply {
                isEnabled = busy == null
                alpha = if (busy == null) 1f else 0.5f
                text = if (busy == null) "Sync" else "Syncing…"
                backgroundTintList = ColorStateList.valueOf(color)
                contentDescription = "$text ${repo.name}"
                setOnClickListener { if (ready()) Syncer.sync(this@MainActivity, repo.name) }
            }
            row.findViewById<Button>(R.id.open).apply {
                contentDescription = "Open folder of ${repo.name}"
                setOnClickListener { openFolder(File(repo.dir)) }
            }
            row.findViewById<View>(R.id.more).apply {
                contentDescription = "More options for ${repo.name}"
                setOnClickListener { showMenu(it, repo) }
            }
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.main)
        val list = findViewById<ListView>(R.id.list)
        list.adapter = adapter
        list.emptyView = findViewById(R.id.empty)
        findViewById<View>(R.id.syncAll).setOnClickListener {
            if (ready()) repos.forEach { Syncer.sync(this, it.name) }
        }
        findViewById<View>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.add).setOnClickListener { if (ready()) loadRepoList() }
        if (savedInstanceState == null && !SetupActivity.complete(store)) openSetup()
    }

    private val onSyncChange: () -> Unit = { refresh() }

    override fun onStart() {
        super.onStart()
        Syncer.listener = onSyncChange
        refresh()
    }

    override fun onStop() {
        // A newer copy of this screen starts before the old one stops; leave its listener alone.
        if (Syncer.listener === onSyncChange) Syncer.listener = null
        confirmDialog?.dismiss()
        confirmDialog = null
        super.onStop()
    }

    private fun refresh() {
        repos = store.repos
        adapter.notifyDataSetChanged()
        val ready = SetupActivity.complete(store)
        findViewById<Button>(R.id.add).text = if (ready) "Add repo" else "Finish setup"
        findViewById<View>(R.id.syncAll).visibility = if (repos.isEmpty()) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.emptyText).text =
            if (ready) "Add a repo and its files appear in ${shortPath(store.root!!)}."
            else "A few steps link GitHub to this phone."
        if (Syncer.running.isEmpty()) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        askAboutDeletions()
    }

    private fun askAboutDeletions() {
        if (confirmDialog != null) return
        val (name, count) = Syncer.toConfirm.entries.firstOrNull()?.toPair() ?: return
        fun answered() {
            Syncer.toConfirm.remove(name)
            confirmDialog = null
        }
        confirmDialog = AlertDialog.Builder(this)
            .setTitle(name)
            .setMessage("$count files were deleted, moved or renamed in this folder. Remove them from their old places on GitHub too?")
            .setCancelable(false)
            .setPositiveButton("Delete on GitHub") { _, _ ->
                answered()
                Syncer.sync(this, name, count)
            }
            .setNegativeButton("Cancel") { _, _ ->
                answered()
                askAboutDeletions()
            }
            .show()
    }

    private fun openSetup() = startActivityForResult(Intent(this, SetupActivity::class.java), SETUP)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == SETUP && resultCode == SetupActivity.RESULT_ADD_REPO) loadRepoList()
    }

    /** Opens setup and returns false while it is incomplete. */
    private fun ready(): Boolean {
        val ok = SetupActivity.complete(store)
        if (!ok) openSetup()
        return ok
    }

    private fun loadRepoList() {
        if (loadingRepos) return
        loadingRepos = true
        toast("Loading your repos…")
        val accounts = store.accounts
        thread {
            val results = accounts.map { account ->
                account to runCatching { GitHub.repos(store.token(account.id), account.id) }
            }
            runOnUiThread {
                loadingRepos = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val failures = results.mapNotNull { (account, result) ->
                    result.exceptionOrNull()?.let { "@${account.login}: ${it.message}" }
                }
                if (failures.isNotEmpty()) message("Could not list all repos", failures.joinToString("\n"))
                // A repo seen by two accounts is added through one that can upload to it.
                val found = results.flatMap { it.second.getOrDefault(emptyList()) }
                    .sortedByDescending { it.canPush }
                    .distinctBy { it.name.lowercase() }
                    .sortedBy { it.name.lowercase() }
                if (found.isNotEmpty() || failures.isEmpty()) pickRepo(found)
            }
        }
    }

    private fun pickRepo(all: List<RemoteRepo>) {
        val added = repos.map { it.name }.toSet()
        val available = all.filter { it.name !in added }
        if (available.isEmpty()) return message("Add repo", "There are no other repos to add.")
        val logins = store.accounts.associate { it.id to it.login }

        var shown = available
        val names = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf())
        fun show(query: String) {
            shown = available.filter { it.name.contains(query.trim(), ignoreCase = true) }
            names.clear()
            names.addAll(shown.map { repo ->
                val notes = listOfNotNull(
                    "private".takeIf { repo.private },
                    "download only".takeIf { !repo.canPush },
                    logins[repo.account]?.let { "via @$it" }?.takeIf { logins.size > 1 },
                )
                if (notes.isEmpty()) repo.name else "${repo.name}\n${notes.joinToString(" · ")}"
            })
        }
        show("")
        val search = EditText(this).apply {
            hint = "Search"
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) = show(s.toString())
            })
        }
        val side = (20 * resources.displayMetrics.density).toInt()
        val noMatch = TextView(this).apply {
            text = "No repo matches. Is it on another GitHub account? Add that account in Settings."
            setPadding(0, side, 0, side)
            visibility = View.GONE
        }
        val list = ListView(this).apply { adapter = names }
        list.emptyView = noMatch
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, 0, side, 0)
            addView(search)
            addView(noMatch)
            addView(list)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Add repo").setView(content)
            .setNegativeButton("Cancel", null).show()
        list.setOnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            add(shown[position])
        }
    }

    private fun add(remote: RemoteRepo) {
        val root = store.root ?: return
        val current = store.repos
        var dir = File(root, remote.name.substringAfter('/'))
        if (current.any { it.dir.equals(dir.path, ignoreCase = true) }) {
            dir = File(root, remote.name.replace('/', '-'))
        }
        // One repo folder inside another would upload one repo's files into the other.
        val path = dir.path.lowercase() + "/"
        val overlaps = current.any {
            val other = it.dir.lowercase() + "/"
            path.startsWith(other) || other.startsWith(path)
        }
        if (overlaps) {
            return message(
                "Folder already in use",
                "Another repo syncs ${shortPath(dir.path)}. Choose another folder in Settings.",
            )
        }
        if (!dir.exists() || dir.list()?.isEmpty() == true) return start(remote, dir)
        if (dir.list() == null) return message("Cannot use this folder", "${shortPath(dir.path)} is not a readable folder.")
        // Typically the files a removed repo left behind. With no shared history nothing gets deleted.
        val public = if (remote.private) "" else "\n\nThis repo is public: uploaded files are visible to everyone."
        AlertDialog.Builder(this)
            .setTitle("Files are already there")
            .setMessage(
                "${shortPath(dir.path)} is not empty. Sync it with ${remote.name}?\n\n" +
                    "Files only on the phone are uploaded, files only on GitHub are downloaded, " +
                    "and where they differ both versions are kept.$public"
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Sync these files") { _, _ -> start(remote, dir) }
            .show()
    }

    private fun start(remote: RemoteRepo, dir: File) {
        val current = store.repos
        if (current.any { it.name == remote.name }) return
        if (!dir.isDirectory && !dir.mkdirs()) return message("Could not create folder", dir.path)
        store.gitDir(remote.name).deleteRecursively()
        store.repos = current + Repo(remote.name, remote.branch, dir.path, "Not synced yet", remote.account)
        refresh()
        Syncer.sync(this, remote.name)
    }

    private fun showMenu(anchor: View, repo: Repo) {
        PopupMenu(this, anchor).apply {
            menu.add("Details").setOnMenuItemClickListener {
                message(repo.name, "Folder: ${repo.dir}\nBranch: ${repo.branch}\n\n${repo.status}")
                true
            }
            menu.add("View on GitHub").setOnMenuItemClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${repo.name}")))
                } catch (e: ActivityNotFoundException) {
                    toast("No browser found")
                }
                true
            }
            menu.add("Remove from GitDroid").setOnMenuItemClickListener {
                confirmRemove(repo)
                true
            }
        }.show()
    }

    private fun confirmRemove(repo: Repo) {
        if (repo.name in Syncer.running) return toast("Wait for the sync to finish")
        AlertDialog.Builder(this)
            .setTitle("Remove ${repo.name}?")
            .setMessage(
                "The files stay in ${shortPath(repo.dir)}. Changes that were not synced will not reach GitHub " +
                    "unless you add this repo again."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                if (repo.name in Syncer.running) return@setPositiveButton toast("Wait for the sync to finish")
                Syncer.toConfirm.remove(repo.name)
                store.repos = store.repos.filter { it.name != repo.name }
                store.gitDir(repo.name).deleteRecursively()
                refresh()
            }
            .show()
    }

    private fun message(title: String, text: String?) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private companion object {
        const val SETUP = 1
    }
}
