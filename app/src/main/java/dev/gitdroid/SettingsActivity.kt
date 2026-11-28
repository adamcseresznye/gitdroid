package dev.gitdroid

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.io.File

class SettingsActivity : Activity() {
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.settings)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<Button>(R.id.addAccount).setOnClickListener {
            startActivity(
                Intent(this, SetupActivity::class.java).putExtra(SetupActivity.ADD_ACCOUNT, true)
            )
        }
        findViewById<Button>(R.id.folder).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER)
        }
        findViewById<Button>(R.id.openRoot).setOnClickListener {
            store.root?.let { openFolder(File(it)) }
        }
        findViewById<Button>(R.id.access).setOnClickListener { startActivity(fileAccessIntent(this)) }
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        val list = findViewById<ViewGroup>(R.id.accounts)
        list.removeAllViews()
        store.accounts.forEach { account ->
            val row = layoutInflater.inflate(R.layout.account, list, false)
            row.findViewById<TextView>(R.id.login).text = "@${account.login}"
            row.findViewById<TextView>(R.id.fullName).text = account.name
            row.findViewById<Button>(R.id.remove).apply {
                contentDescription = "Remove @${account.login}"
                setOnClickListener { confirmRemove(account) }
            }
            list.addView(row)
        }
        findViewById<View>(R.id.noAccounts).visibility =
            if (store.accounts.isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.root).text = store.root?.let(::shortPath) ?: "No folder chosen"
        findViewById<View>(R.id.openRoot).visibility = if (store.root == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.accessState).text =
            if (Environment.isExternalStorageManager()) "Allowed" else "Not allowed yet. Syncing needs it."
    }

    private fun confirmRemove(account: Account) {
        if (Syncer.running.isNotEmpty()) return toast("Wait for the sync to finish")
        val used = store.repos.count { it.account == account.id }
        val effect = when (used) {
            0 -> "No repo uses it."
            1 -> "1 repo uses it and stops syncing until you add the account again. Its files stay."
            else -> "$used repos use it and stop syncing until you add the account again. Their files stay."
        }
        AlertDialog.Builder(this)
            .setTitle("Remove @${account.login}?")
            .setMessage("GitDroid forgets this sign-in on this phone. $effect")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                store.removeAccount(account.id)
                show()
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode != PICK_FOLDER || resultCode != RESULT_OK || uri == null) return
        val folder = pickedFolder(uri) ?: return toast("Pick a folder under the phone's own storage")
        store.root = folder.path
        show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val PICK_FOLDER = 1
    }
}
