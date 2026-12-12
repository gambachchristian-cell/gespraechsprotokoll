package com.example.gespraech

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Prüft, ob auf GitHub ein neuerer Build liegt (die Release-Beschreibung enthält die Commit-ID). */
object Updater {
    private const val REPO = "gambachchristian-cell/gespraechsprotokoll"
    const val APK_URL = "https://github.com/$REPO/releases/download/latest-build/app-debug.apk"

    suspend fun newerAvailable(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://api.github.com/repos/$REPO/releases/tags/latest-build").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            val latest = try {
                JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("body").trim()
            } finally { c.disconnect() }
            latest.isNotEmpty() && BuildConfig.COMMIT != "dev" && latest != BuildConfig.COMMIT
        }.getOrDefault(false)
    }
}
