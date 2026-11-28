package dev.gitdroid

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import org.eclipse.jgit.lib.EmptyProgressMonitor
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * Runs syncs one at a time, outliving the screen. Public members are main-thread only.
 * shortcut: no foreground service, so Android may kill a long sync once the app is in the background
 * (the next sync recovers). Add a service if large repos get interrupted.
 */
object Syncer {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Repo name to progress text, for repos queued or syncing. */
    val running = HashMap<String, String>()

    /** Repo name to number of deletions waiting for the user's yes. */
    val toConfirm = LinkedHashMap<String, Int>()

    var listener: (() -> Unit)? = null

    fun sync(context: Context, name: String, allowedDeletions: Int = 0) {
        if (name in running) return
        val store = Store(context.applicationContext)
        val repo = store.repos.find { it.name == name } ?: return
        val account = store.accounts.find { it.id == repo.account }
        val gitDir = store.gitDir(name)
        toConfirm.remove(name)
        running[name] = "Waiting…"
        listener?.invoke()

        worker.execute {
            var deletions: Int? = null
            val status = try {
                check(Environment.isExternalStorageManager()) { "Allow file access in Settings" }
                check(account != null) { "Add the GitHub account for this repo in Settings" }
                val token = store.token(account.id)
                val monitor = object : EmptyProgressMonitor() {
                    override fun beginTask(title: String, totalWork: Int) {
                        main.post {
                            running[name] = "$title…"
                            listener?.invoke()
                        }
                    }
                }
                val who = PersonIdent(account.name, "${account.id}+${account.login}@users.noreply.github.com")
                val result = RepoSync(
                    gitDir, File(repo.dir), "https://github.com/$name.git", repo.branch,
                    UsernamePasswordCredentialsProvider("x-access-token", token), monitor,
                ).sync(who, allowedDeletions)
                describe(result)
            } catch (e: NeedsConfirm) {
                deletions = e.deletions
                "Not synced: ${e.deletions} deleted files need your confirmation"
            } catch (e: Throwable) {
                // Includes Errors: a failed sync must show up in the list, not crash the app.
                android.util.Log.e("GitDroid", "sync of a repo failed", e)
                "Failed: ${e.message ?: e.javaClass.simpleName}"
            }
            main.post {
                running.remove(name)
                deletions?.let { toConfirm[name] = it }
                store.repos = store.repos.map { if (it.name == name) it.copy(status = status) else it }
                listener?.invoke()
            }
        }
    }

    private fun describe(result: SyncResult): String {
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val what = when {
            result.pulled && result.pushed -> "downloaded and uploaded changes"
            result.pulled -> "downloaded changes"
            result.pushed -> "uploaded changes"
            else -> "up to date"
        }
        var text = "Synced $time: $what"
        if (result.conflictCopies.isNotEmpty()) {
            text += "\nKept both versions: ${result.conflictCopies.joinToString()}"
        }
        if (result.skippedLarge.isNotEmpty()) {
            text += "\nNot uploaded (over 100 MB): ${result.skippedLarge.joinToString()}"
        }
        return text
    }
}
