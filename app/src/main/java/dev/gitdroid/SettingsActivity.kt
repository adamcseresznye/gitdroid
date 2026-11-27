package dev.gitdroid

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.MenuItem
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.settings)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        findViewById<Button>(R.id.save).setOnClickListener { signIn() }
        findViewById<Button>(R.id.folder).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER)
        }
        findViewById<Button>(R.id.access).setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        findViewById<TextView>(R.id.account).text = store.account
            ?.takeIf { store.token != null }
            ?.let { "Signed in as ${it.login}" } ?: "Not signed in"
        findViewById<TextView>(R.id.root).text = store.root ?: "No folder chosen"
        val allowed = Environment.isExternalStorageManager()
        findViewById<TextView>(R.id.accessState).text =
            if (allowed) "File access allowed" else "File access not allowed yet"
    }

    private fun signIn() {
        val field = findViewById<EditText>(R.id.token)
        val token = field.text.toString().trim()
        // Anything else cannot be a token, and an invalid header error would echo it on screen.
        if (token.isEmpty() || token.any { it !in '!'..'~' }) return toast("That is not a valid token")
        val button = findViewById<Button>(R.id.save)
        button.isEnabled = false
        thread {
            val result = runCatching { GitHub.account(token) }
            runOnUiThread {
                button.isEnabled = true
                result.onSuccess {
                    store.signIn(token, it)
                    field.text.clear()
                    show()
                }.onFailure { toast("Sign in failed: ${it.message}") }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode != PICK_FOLDER || resultCode != RESULT_OK || uri == null) return
        // The picker returns "volume:path"; Git needs a real file path.
        if (uri.authority != "com.android.externalstorage.documents") {
            return toast("Pick a folder under the phone's own storage")
        }
        val id = DocumentsContract.getTreeDocumentId(uri)
        val volume = id.substringBefore(':')
        val base = when (volume) {
            "primary" -> Environment.getExternalStorageDirectory()
            "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else -> File("/storage", volume)
        }
        store.root = File(base, id.substringAfter(':')).path.trimEnd('/')
        show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != android.R.id.home) return super.onOptionsItemSelected(item)
        finish()
        return true
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val PICK_FOLDER = 1
    }
}
