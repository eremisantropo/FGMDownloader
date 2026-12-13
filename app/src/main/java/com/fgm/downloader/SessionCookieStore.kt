package com.fgm.downloader

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import java.io.File

object SessionCookieStore {

    private const val SESSION_FILE_NAME = "session_cookies.txt"
    private const val LEGACY_FILE_NAME = "manual_cookies.txt"

    private val TRACKED_DOMAINS = listOf(
        "https://x.com",
        "https://twitter.com",
        "https://mobile.x.com",
        "https://www.instagram.com",
        "https://instagram.com",
        "https://www.threads.net",
        "https://threads.net",
        "https://www.facebook.com",
        "https://m.facebook.com"
    )

    fun exportFromCookieManager(context: Context, activeUrl: String = ""): File {
        val cm = CookieManager.getInstance()
        cm.flush()

        val targets = (TRACKED_DOMAINS + activeUrl)
            .map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()

        val sb = StringBuilder()
        sb.append("# Netscape HTTP Cookie File\n")

        targets.forEach { page ->
            val host = runCatching { Uri.parse(page).host }.getOrNull().orEmpty().lowercase()
            if (host.isNotBlank()) {
                val cookieDomain = if (host.startsWith(".")) host else ".$host"
                val rawHeader = cm.getCookie(page).orEmpty()
                rawHeader.split(";")
                    .map { it.trim() }
                    .filter { it.contains("=") }
                    .forEach { pair ->
                        val idx = pair.indexOf("=")
                        val name = pair.substring(0, idx).trim()
                        val value = pair.substring(idx + 1).trim()
                        if (name.isNotEmpty()) {
                            sb.append("$cookieDomain\tTRUE\t/\tTRUE\t1893456000\t$name\t$value\n")
                        }
                    }
            }
        }

        val outFile = File(context.filesDir, SESSION_FILE_NAME)
        outFile.writeText(sb.toString())
        return outFile
    }

    fun importCookieText(context: Context, rawContent: String): File {
        val cleaned = rawContent.trim()
        val sessionFile = File(context.filesDir, SESSION_FILE_NAME)
        val legacyFile = File(context.filesDir, LEGACY_FILE_NAME)
        sessionFile.writeText(cleaned)
        legacyFile.writeText(cleaned)
        return sessionFile
    }

    fun resolveActiveCookieFile(context: Context): File? {
        val sessionFile = File(context.filesDir, SESSION_FILE_NAME)
        if (sessionFile.exists() && sessionFile.length() > 40L) {
            return sessionFile
        }
        val legacyFile = File(context.filesDir, LEGACY_FILE_NAME)
        if (legacyFile.exists() && legacyFile.length() > 40L) {
            return legacyFile
        }
        return null
    }
}
