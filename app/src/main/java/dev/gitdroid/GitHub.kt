package dev.gitdroid

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Account(val id: Long, val login: String, val name: String)

/** [expiresAt] is in epoch milliseconds; 0 means the token does not expire. */
data class Tokens(val access: String, val refresh: String?, val expiresAt: Long)

data class RemoteRepo(val name: String, val branch: String, val private: Boolean, val canPush: Boolean, val account: Long)

/** A pending sign-in: the user types [userCode] at [url] while the app polls with [deviceCode]. */
data class DeviceCode(
    val deviceCode: String,
    val userCode: String,
    val url: String,
    val expiresAt: Long,
    val intervalSeconds: Int,
)

sealed interface Poll {
    data class Done(val tokens: Tokens) : Poll
    data class Wait(val extraSeconds: Int) : Poll
    data class Failed(val message: String) : Poll
}

class SignInNeeded(message: String) : Exception(message)

/** GitHub sign-in (OAuth device flow) and API calls. Blocking: call off the main thread. */
object GitHub {
    // Public identifier of the GitDroid OAuth app. The device flow needs no client secret.
    private const val CLIENT_ID = "Ov23lieXoXRTdmPxroYe"
    private const val DEVICE_PAGE = "https://github.com/login/device"

    fun startSignIn(): DeviceCode {
        // "workflow" lets a sync include files under .github/workflows.
        val json = form("https://github.com/login/device/code", "scope" to "repo workflow")
        if (!json.has("device_code")) error(json.optString("error_description", "GitHub did not issue a code"))
        val url = json.optString("verification_uri")
        return DeviceCode(
            json.getString("device_code"),
            json.getString("user_code"),
            if (url.startsWith("https://github.com/")) url else DEVICE_PAGE,
            System.currentTimeMillis() + json.getLong("expires_in") * 1000,
            json.optInt("interval", 5),
        )
    }

    fun poll(code: DeviceCode): Poll {
        val json = form(
            "https://github.com/login/oauth/access_token",
            "device_code" to code.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
        )
        if (json.has("access_token")) return Poll.Done(tokens(json))
        return when (json.optString("error")) {
            "authorization_pending" -> Poll.Wait(0)
            "slow_down" -> Poll.Wait(5)
            "expired_token" -> Poll.Failed("The code expired. Get a new one.")
            "access_denied" -> Poll.Failed("You cancelled on GitHub. Get a new code to try again.")
            else -> Poll.Failed(json.optString("error_description", "GitHub refused the sign-in"))
        }
    }

    fun refresh(refreshToken: String): Tokens {
        val json = form(
            "https://github.com/login/oauth/access_token",
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
        )
        if (!json.has("access_token")) throw SignInNeeded("Your GitHub sign-in expired. Add the account again.")
        return tokens(json)
    }

    private fun tokens(json: JSONObject): Tokens {
        val seconds = json.optLong("expires_in", 0)
        return Tokens(
            json.getString("access_token"),
            json.optString("refresh_token").ifEmpty { null },
            if (seconds > 0) System.currentTimeMillis() + seconds * 1000 else 0,
        )
    }

    fun account(token: String): Account {
        val json = JSONObject(get(token, "/user"))
        val login = json.getString("login")
        val name = if (json.isNull("name")) login else json.getString("name").ifBlank { login }
        return Account(json.getLong("id"), login, name)
    }

    fun repos(token: String, account: Long): List<RemoteRepo> {
        val all = mutableListOf<RemoteRepo>()
        var page = 1
        do {
            val array = JSONArray(get(token, "/user/repos?per_page=100&sort=full_name&page=${page++}"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                all += RemoteRepo(
                    o.getString("full_name"),
                    o.getString("default_branch"),
                    o.getBoolean("private"),
                    o.optJSONObject("permissions")?.optBoolean("push") ?: false,
                    account,
                )
            }
        } while (array.length() == 100)
        return all
    }

    private fun get(token: String, path: String): String = request("https://api.github.com$path") {
        it.setRequestProperty("Authorization", "Bearer $token")
        it.setRequestProperty("Accept", "application/vnd.github+json")
    }.let { (code, body) ->
        if (code == 401) throw SignInNeeded("GitHub no longer accepts this sign-in. Add the account again.")
        if (code != 200) error("GitHub answered with error $code")
        body
    }

    private fun form(url: String, vararg fields: Pair<String, String>): JSONObject {
        val data = (listOf("client_id" to CLIENT_ID) + fields)
            .joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val (code, body) = request(url) {
            it.setRequestProperty("Accept", "application/json")
            it.doOutput = true
            it.outputStream.use { out -> out.write(data.toByteArray()) }
        }
        return runCatching { JSONObject(body) }.getOrElse { error("GitHub answered with error $code") }
    }

    private fun request(url: String, setUp: (HttpURLConnection) -> Unit): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "GitDroid")
            setUp(connection)
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            connection.disconnect()
        }
    }
}
