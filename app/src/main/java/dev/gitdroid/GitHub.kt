package dev.gitdroid

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Account(val id: Long, val login: String, val name: String)

data class RemoteRepo(val name: String, val branch: String, val private: Boolean)

/** The two GitHub API calls the app needs. Blocking: call off the main thread. */
object GitHub {
    fun account(token: String): Account {
        val json = JSONObject(get(token, "/user"))
        val login = json.getString("login")
        val name = if (json.isNull("name")) login else json.getString("name").ifBlank { login }
        return Account(json.getLong("id"), login, name)
    }

    fun repos(token: String): List<RemoteRepo> {
        val all = mutableListOf<RemoteRepo>()
        var page = 1
        do {
            val array = JSONArray(get(token, "/user/repos?per_page=100&sort=full_name&page=${page++}"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                all += RemoteRepo(o.getString("full_name"), o.getString("default_branch"), o.getBoolean("private"))
            }
        } while (array.length() == 100)
        return all
    }

    private fun get(token: String, path: String): String {
        val connection = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "GitDroid")
            val code = connection.responseCode
            if (code == 401) error("GitHub rejected the token")
            if (code != 200) error("GitHub answered with error $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
