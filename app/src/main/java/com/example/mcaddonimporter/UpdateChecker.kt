package com.example.mcaddonimporter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

object UpdateChecker {

    private const val API_URL =
        "https://api.github.com/repos/Nicgamer58/mcaddon-importer/releases/latest"

    data class Update(val version: String, val url: String, val notes: String?)

    suspend fun check(currentVersion: String): Update? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URI.create(API_URL).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "MCAddon-Importer")
            }
            if (conn.responseCode != 200) return@withContext null

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name").trim().removePrefix("v")
            if (tag.isBlank() || compare(tag, currentVersion) <= 0) return@withContext null

            var apkUrl: String? = null
            json.optJSONArray("assets")?.let { assets ->
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name").endsWith(".apk", true)) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                        break
                    }
                }
            }
            val page = json.optString("html_url").takeIf { it.isNotBlank() }
            val url = apkUrl ?: page ?: return@withContext null

            Update(tag, url, json.optString("body").takeIf { it.isNotBlank() })
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** Confronto numerico: "1.10.0" > "1.9.2". Parti non numeriche ignorate. */
    fun compare(a: String, b: String): Int {
        val pa = a.split('.', '-').mapNotNull { it.toIntOrNull() }
        val pb = b.split('.', '-').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}
