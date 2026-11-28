package dev.gitdroid

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

/** Walks the user through setup, one step per screen: account, file access, folder. */
class SetupActivity : Activity() {
    private lateinit var store: Store
    private val main = Handler(Looper.getMainLooper())
    private val pollTask = Runnable { poll() }

    private var linking = false
    private var code: DeviceCode? = null
    private var signInsBefore = 0
    private var interval = 5
    private var lastPoll = 0L
    private var busy = false
    private var problem: String? = null
    private var resumed = false
    private var polling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.setup)
        linking = intent.getBooleanExtra(ADD_ACCOUNT, false) || store.accounts.isEmpty()
        savedInstanceState?.let { state ->
            linking = state.getBoolean("linking")
            signInsBefore = state.getInt("signInsBefore")
            state.getString("device")?.let {
                interval = state.getInt("interval")
                code = DeviceCode(
                    it, state.getString("user")!!, state.getString("url")!!, state.getLong("expires"), interval,
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("linking", linking)
        outState.putInt("signInsBefore", signInsBefore)
        code?.let {
            outState.putString("device", it.deviceCode)
            outState.putString("user", it.userCode)
            outState.putString("url", it.url)
            outState.putLong("expires", it.expiresAt)
            outState.putInt("interval", interval)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (code != null && store.signIns > signInsBefore) linked()
        render()
        // Coming back from the browser: ask GitHub as soon as its rate limit allows.
        schedulePoll()
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(pollTask)
        super.onPause()
    }

    private fun render() {
        when {
            linking -> accountStep()
            !Environment.isExternalStorageManager() -> filesStep()
            store.root == null -> folderStep()
            else -> doneStep()
        }
    }

    private fun accountStep() {
        val pending = code
        when {
            pending != null -> {
                val another = if (store.accounts.isEmpty()) "" else
                    "\n\nGitHub links the account your browser is signed in to. For a different one, switch accounts on that page first."
                show(
                    0, "Enter this code on GitHub",
                    "1. Tap the button below. It copies the code and opens GitHub.\n" +
                        "2. Paste the code and tap Continue.\n" +
                        "3. Tap Authorize, then come back here." + another,
                    codeText = pending.userCode,
                    waiting = "Waiting for you to tap Authorize on GitHub…",
                    primary = "Copy code and open GitHub" to { openGitHub(pending) },
                    secondary = "Get a new code" to { startSignIn() },
                )
            }
            else -> show(
                0, "Link your GitHub account",
                "You sign in on GitHub's own page. GitDroid never sees your password.\n\n" +
                    "GitHub will ask you to let GitDroid read and change your repositories, so it can sync them.",
                error = problem,
                waiting = if (busy) "Asking GitHub for a code…" else null,
                primary = "Sign in with GitHub" to { startSignIn() },
                secondary = if (store.accounts.isEmpty()) null else ("Cancel" to { finish() }),
            )
        }
    }

    private fun filesStep() = show(
        1, "Allow file access",
        "Your repos become normal folders that other apps can open. Android calls this \"All files access\".\n\n" +
            "Tap the button, switch it on for GitDroid, then go back.",
        primary = "Allow file access" to { startActivity(fileAccessIntent(this)) },
    )

    private fun folderStep() {
        val suggested = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GitDroid",
        )
        show(
            2, "Where should your files go?",
            "Each repo gets its own folder inside the one you choose. ${shortPath(suggested.path)} is easy to find in any file app.",
            error = problem,
            primary = "Use ${shortPath(suggested.path)}" to { useFolder(suggested) },
            secondary = "Choose another folder" to {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER)
            },
        )
    }

    private fun doneStep() {
        val first = store.repos.isEmpty()
        val names = store.accounts.joinToString { "@${it.login}" }
        show(
            3, "You're ready",
            "Linked: $names\nFiles go to: ${shortPath(store.root!!)}" +
                if (first) "\n\nNow pick a repo to bring to your phone." else "",
            primary = (if (first) "Add your first repo" else "Done") to {
                if (first) setResult(RESULT_ADD_REPO)
                finish()
            },
        )
    }

    private fun show(
        step: Int,
        title: String,
        body: String,
        codeText: String? = null,
        waiting: String? = null,
        error: String? = null,
        primary: Pair<String, () -> Unit>,
        secondary: Pair<String, () -> Unit>? = null,
    ) {
        findViewById<StepsView>(R.id.steps).step = step
        findViewById<TextView>(R.id.title).text = title
        findViewById<TextView>(R.id.body).text = body
        text(R.id.code, codeText)
        findViewById<TextView>(R.id.code).contentDescription =
            codeText?.let { "Code: " + it.toList().joinToString(" ") }
        text(R.id.error, error)
        findViewById<View>(R.id.waiting).visibility = if (waiting == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.waitingText).text = waiting
        button(R.id.primary, primary)
        button(R.id.secondary, secondary)
        findViewById<Button>(R.id.primary).isEnabled = !busy
    }

    private fun text(id: Int, value: String?) = findViewById<TextView>(id).run {
        text = value
        visibility = if (value == null) View.GONE else View.VISIBLE
    }

    private fun button(id: Int, action: Pair<String, () -> Unit>?) = findViewById<Button>(id).run {
        visibility = if (action == null) View.GONE else View.VISIBLE
        text = action?.first
        setOnClickListener { action?.second?.invoke() }
    }

    private fun startSignIn() {
        if (busy) return
        main.removeCallbacks(pollTask)
        code = null
        problem = null
        busy = true
        render()
        thread {
            val result = runCatching { GitHub.startSignIn() }
            main.post {
                busy = false
                result.onSuccess {
                    code = it
                    interval = it.intervalSeconds
                    signInsBefore = store.signIns
                    lastPoll = System.currentTimeMillis()
                }.onFailure { problem = "Could not reach GitHub. Check your connection and try again.\n(${it.message})" }
                if (!isDestroyed) {
                    render()
                    schedulePoll()
                }
            }
        }
    }

    private fun openGitHub(pending: DeviceCode) {
        copy("GitHub code", pending.userCode)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pending.url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Open ${pending.url} in a browser", Toast.LENGTH_LONG).show()
        }
    }

    private fun schedulePoll() {
        main.removeCallbacks(pollTask)
        if (code == null || !resumed) return
        val due = lastPoll + interval * 1000L - System.currentTimeMillis()
        main.postDelayed(pollTask, due.coerceAtLeast(0))
    }

    private fun poll() {
        val pending = code ?: return
        // A code works once: two polls in flight could report a failure after a success.
        if (busy || polling) return
        polling = true
        lastPoll = System.currentTimeMillis()
        val appContext = applicationContext
        thread {
            // The account is saved here, so a screen rotation cannot lose a finished sign-in.
            val result = runCatching {
                val answer = GitHub.poll(pending)
                if (answer is Poll.Done) {
                    Store(appContext).saveAccount(GitHub.account(answer.tokens.access), answer.tokens)
                }
                answer
            }
            main.post {
                polling = false
                if (isDestroyed) return@post
                if (code != pending) return@post schedulePoll()
                when (val answer = result.getOrNull()) {
                    is Poll.Done -> linked()
                    is Poll.Wait -> interval += answer.extraSeconds
                    // The screen this one replaced may have finished the sign-in already.
                    is Poll.Failed -> if (store.signIns > signInsBefore) linked() else {
                        code = null
                        problem = answer.message
                    }
                    // A network hiccup: keep the code and try again, until it expires.
                    null -> if (System.currentTimeMillis() > pending.expiresAt) {
                        code = null
                        problem = "The code expired before GitHub answered. Get a new one."
                    }
                }
                render()
                schedulePoll()
            }
        }
    }

    private fun linked() {
        code = null
        linking = false
        problem = null
        store.accounts.lastOrNull()?.let {
            Toast.makeText(this, "Linked @${it.login}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun useFolder(folder: File) {
        if (!folder.isDirectory && !folder.mkdirs()) {
            problem = "Could not create ${shortPath(folder.path)}. Choose another folder."
        } else {
            problem = null
            store.root = folder.path
        }
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode != PICK_FOLDER || resultCode != RESULT_OK || uri == null) return
        val folder = pickedFolder(uri)
        if (folder == null) {
            problem = "Pick a folder under the phone's own storage."
            render()
        } else {
            useFolder(folder)
        }
    }

    companion object {
        const val ADD_ACCOUNT = "addAccount"
        const val RESULT_ADD_REPO = RESULT_FIRST_USER
        private const val PICK_FOLDER = 1

        fun complete(store: Store) =
            store.accounts.isNotEmpty() && store.root != null && Environment.isExternalStorageManager()
    }
}
