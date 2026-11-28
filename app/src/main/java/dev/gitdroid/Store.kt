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

data class Repo(val name: String, val branch: String, val dir: String, val status: String, val account: Long)

/** All app state. Change [repos] from the main thread only; account methods are thread-safe. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("gitdroid", Context.MODE_PRIVATE)
    private val reposDir = File(context.filesDir, "repos")

    fun gitDir(name: String) = File(reposDir, "$name.git")

    var root: String?
        get() = prefs.getString("root", null)
        set(value) = prefs.edit().putString("root", value).apply()

    val accounts: List<Account>
        get() = jsonList("accounts").map { Account(it.getLong("id"), it.getString("login"), it.getString("name")) }

    /** Grows with every sign-in, so a recreated screen can tell that one finished. */
    val signIns: Int get() = prefs.getInt("signIns", 0)

    fun saveAccount(account: Account, tokens: Tokens) = synchronized(LOCK) {
        val others = accounts.filter { it.id != account.id }
        prefs.edit()
            .putString("accounts", toJson(others + account))
            .putString(tokenKey(account.id), encrypt(tokens))
            .putInt("signIns", signIns + 1)
            // The pasted token of version 0.1 is no longer used.
            .remove("token").remove("login").remove("name")
            .commit()
    }

    fun removeAccount(id: Long) = synchronized(LOCK) {
        prefs.edit()
            .putString("accounts", toJson(accounts.filter { it.id != id }))
            .remove(tokenKey(id))
            .commit()
    }

    /** A usable access token, refreshed first when it is about to expire. Blocking. */
    fun token(id: Long): String = synchronized(LOCK) {
        val tokens = prefs.getString(tokenKey(id), null)?.let(::decrypt)
            ?: throw SignInNeeded("Add the GitHub account for this repo in Settings.")
        if (tokens.expiresAt == 0L || tokens.expiresAt - System.currentTimeMillis() > REFRESH_MARGIN) {
            return tokens.access
        }
        val refresh = tokens.refresh ?: throw SignInNeeded("Your GitHub sign-in expired. Add the account again.")
        val fresh = GitHub.refresh(refresh)
        // GitHub voids the old pair at once, so write the new one to disk before using it.
        prefs.edit().putString(tokenKey(id), encrypt(fresh)).commit()
        fresh.access
    }

    var repos: List<Repo>
        get() = jsonList("repos").map {
            Repo(
                it.getString("name"), it.getString("branch"), it.getString("dir"), it.getString("status"),
                // Repos added by version 0.1 belong to the account whose id it stored.
                it.optLong("account", prefs.getLong("id", 0)),
            )
        }
        set(value) {
            val array = JSONArray()
            value.forEach {
                array.put(
                    JSONObject().put("name", it.name).put("branch", it.branch)
                        .put("dir", it.dir).put("status", it.status).put("account", it.account)
                )
            }
            prefs.edit().putString("repos", array.toString()).apply()
        }

    private fun jsonList(key: String): List<JSONObject> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun toJson(accounts: List<Account>): String {
        val array = JSONArray()
        accounts.forEach { array.put(JSONObject().put("id", it.id).put("login", it.login).put("name", it.name)) }
        return array.toString()
    }

    private fun tokenKey(id: Long) = "tokens_$id"

    /** Encrypted with a key that never leaves the Android Keystore. */
    private fun encrypt(tokens: Tokens): String {
        val json = JSONObject().put("access", tokens.access).put("refresh", tokens.refresh ?: "")
            .put("expiresAt", tokens.expiresAt)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): Tokens? = runCatching {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12)))
        Tokens(json.getString("access"), json.getString("refresh").ifEmpty { null }, json.getLong("expiresAt"))
    }.getOrNull()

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

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val REFRESH_MARGIN = 5 * 60_000L
        val LOCK = Any()
    }
}
