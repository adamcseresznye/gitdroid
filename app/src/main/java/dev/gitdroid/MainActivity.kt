package dev.gitdroid

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var store: Store
    private var repos = emptyList<Repo>()
    private var confirmDialog: AlertDialog? = null

    private val adapter = object : BaseAdapter() {
        override fun getCount() = repos.size
        override fun getItem(position: Int) = repos[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled ?: layoutInflater.inflate(R.layout.row, parent, false)
            val repo = repos[position]
            val busy = Syncer.running[repo.name]
            row.findViewById<TextView>(R.id.name).text = repo.name
            row.findViewById<TextView>(R.id.status).text = busy ?: repo.status
            row.findViewById<Button>(R.id.sync).apply {
                isEnabled = busy == null
                contentDescription = "Sync ${repo.name}"
                setOnClickListener { if (ready()) Syncer.sync(this@MainActivity, repo.name) }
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
        list.setOnItemClickListener { _, _, position, _ -> showRepo(repos[position]) }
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

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, ADD, 0, "Add repo").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, SYNC_ALL, 1, "Sync all").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, SETTINGS, 2, "Settings")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            ADD -> if (ready()) loadRepoList()
            SYNC_ALL -> if (ready()) repos.forEach { Syncer.sync(this, it.name) }
            SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** Opens Settings and returns false while setup is incomplete. */
    private fun ready(): Boolean {
        val ok = store.token != null && store.root != null && Environment.isExternalStorageManager()
        if (!ok) {
            toast("Finish setup first")
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        return ok
    }

    private fun loadRepoList() {
        val token = store.token ?: return
        toast("Loading your repos…")
        thread {
            val result = runCatching { GitHub.repos(token) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess(::pickRepo).onFailure { message("Could not list repos", it.message) }
            }
        }
    }

    private fun pickRepo(all: List<RemoteRepo>) {
        val added = repos.map { it.name }.toSet()
        val available = all.filter { it.name !in added }
        if (available.isEmpty()) return message("Add repo", "No other repos are visible to your token.")

        var shown = available
        val names = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf())
        fun show(query: String) {
            shown = available.filter { it.name.contains(query.trim(), ignoreCase = true) }
            names.clear()
            names.addAll(shown.map { if (it.private) "${it.name} (private)" else it.name })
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
        val list = ListView(this).apply { adapter = names }
        val side = (20 * resources.displayMetrics.density).toInt()
        val noMatch = TextView(this).apply {
            text = "No match. Check on GitHub that your token includes this repo."
            setPadding(0, side, 0, side)
            visibility = View.GONE
        }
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
        val empty = !dir.exists() || dir.list()?.isEmpty() == true
        if (overlaps || !empty) {
            return message("Folder already in use", "Move or rename ${dir.path}, or choose another folder in Settings.")
        }
        if (!dir.isDirectory && !dir.mkdirs()) return message("Could not create folder", dir.path)
        store.gitDir(remote.name).deleteRecursively()
        store.repos = current + Repo(remote.name, remote.branch, dir.path, "Not synced yet")
        refresh()
        Syncer.sync(this, remote.name)
    }

    private fun showRepo(repo: Repo) {
        AlertDialog.Builder(this)
            .setTitle(repo.name)
            .setMessage("Folder: ${repo.dir}\nBranch: ${repo.branch}\n\n${repo.status}")
            .setPositiveButton("Close", null)
            .setNeutralButton("Remove…") { _, _ -> confirmRemove(repo) }
            .show()
    }

    private fun confirmRemove(repo: Repo) {
        if (repo.name in Syncer.running) return toast("Wait for the sync to finish")
        AlertDialog.Builder(this)
            .setTitle("Remove ${repo.name}?")
            .setMessage(
                "The files stay in ${repo.dir}. Changes that were not synced will not reach GitHub. " +
                    "To add this repo again, move or delete that folder first."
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
        const val ADD = 1
        const val SYNC_ALL = 2
        const val SETTINGS = 3
    }
}
