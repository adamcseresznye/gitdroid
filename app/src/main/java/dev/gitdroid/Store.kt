package dev.gitdroid

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Repo(val name: String, val branch: String, val dir: String, val status: String)

/** All app state. Use from the main thread. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("gitdroid", Context.MODE_PRIVATE)
    private val reposDir = File(context.filesDir, "repos")

    fun gitDir(name: String) = File(reposDir, "$name.git")

    var root: String?
        get() = prefs.getString("root", null)
        set(value) = prefs.edit().putString("root", value).apply()

    val account: Account?
        get() = prefs.getString("login", null)?.let {
            Account(prefs.getLong("id", 0), it, prefs.getString("name", it)!!)
        }

    /** Encrypted with a key that never leaves the Android Keystore. */
    val token: String?
        get() = prefs.getString("token", null)?.let { stored ->
            runCatching {
                val bytes = Base64.decode(stored, Base64.NO_WRAP)
                val cipher = Cipher.getInstance(TRANSFORM)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
                String(cipher.doFinal(bytes, 12, bytes.size - 12))
            }.getOrNull()
        }

    fun signIn(token: String, account: Account) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(token.toByteArray())
        prefs.edit()
            .putString("token", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putString("login", account.login)
            .putString("name", account.name)
            .putLong("id", account.id)
            .apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("token", null) as SecretKey?)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder("token", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    var repos: List<Repo>
        get() {
            val array = JSONArray(prefs.getString("repos", "[]"))
            return (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Repo(o.getString("name"), o.getString("branch"), o.getString("dir"), o.getString("status"))
            }
        }
        set(value) {
            val array = JSONArray()
            value.forEach {
                array.put(
                    JSONObject().put("name", it.name).put("branch", it.branch)
                        .put("dir", it.dir).put("status", it.status)
                )
            }
            prefs.edit().putString("repos", array.toString()).apply()
        }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
