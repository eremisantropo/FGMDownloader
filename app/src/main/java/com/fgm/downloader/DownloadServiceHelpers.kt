package com.fgm.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object DownloadServiceHelpers {

    const val CHANNEL_ID = "fgm_downloader_channel"
    const val NOTIF_ID = 1301
    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun normalizeAndResolveUrl(raw: String): String {
        var current = raw.trim()

        if (current.contains("l.facebook.com/l.php") || current.contains("lm.facebook.com/l.php")) {
            val match = Regex("""[?&]u=([^&]+)""").find(current)
            if (match != null) {
                current = runCatching {
                    URLDecoder.decode(match.groupValues[1], "UTF-8")
                }.getOrDefault(current)
            }
        }

        val lower = current.lowercase()
        val needsRedirect = lower.contains("fb.watch") ||
            lower.contains("/share/") ||
            lower.contains("vm.tiktok.com") ||
            lower.contains("vt.tiktok.com") ||
            lower.contains("bit.ly/") ||
            lower.contains("t.co/")

        if (needsRedirect) {
            runCatching {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                }
                conn.responseCode
                val resolved = conn.url?.toString()
                conn.disconnect()
                if (!resolved.isNullOrBlank() && resolved.startsWith("http")) {
                    current = resolved
                }
            }
        }

        return runCatching {
            val uri = URI(current)
            val query = uri.rawQuery ?: return@runCatching current
            val blocked = setOf("igsh", "igshid", "fbclid", "mibextid", "utm_source", "utm_medium", "utm_campaign", "ref")
            val filtered = query.split("&")
                .filter { it.substringBefore("=").lowercase() !in blocked }
                .joinToString("&")
            URI(uri.scheme, uri.authority, uri.path, filtered.ifEmpty { null }, null).toString()
        }.getOrDefault(current)
    }

    fun resolveMetaDirectVideoFallback(context: Context, pageUrl: String): String? {
        val lower = pageUrl.lowercase()
        if ("instagram.com" !in lower && "facebook.com" !in lower && "fb.watch" !in lower) {
            return null
        }

        if ("instagram.com" in lower) {
            val shortcodeMatch = Regex("""instagram\.com/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""").find(pageUrl)
            if (shortcodeMatch != null) {
                val shortcode = shortcodeMatch.groupValues[1]

                // 1. Endpoint GraphQL pubblico di Instagram (usato dai web downloader senza login)
                val graphqlVideo = fetchInstagramGraphQlVideo(shortcode)
                if (!graphqlVideo.isNullOrBlank()) return graphqlVideo

                // 2. Endpoint /embed/captioned/
                val embedUrl = "https://www.instagram.com/p/$shortcode/embed/captioned/"
                val directFromEmbed = extractVideoUrlFromHtml(embedUrl)
                if (!directFromEmbed.isNullOrBlank()) return directFromEmbed
            }
        }

        // 3. Parsing HTML diretto con header browser desktop
        val directFromHtml = extractVideoUrlFromHtml(pageUrl)
        if (!directFromHtml.isNullOrBlank()) return directFromHtml

        // 4. Sniffer WebView invisibile in background
        return sniffStreamHeadless(context, pageUrl)
    }

    private fun fetchInstagramGraphQlVideo(shortcode: String): String? {
        return runCatching {
            val variables = """{"shortcode":"$shortcode","fetch_comment_count":0,"fetch_related_profile_media_count":0,"parent_comment_count":0,"child_comment_count":0,"fetch_like_count":0,"fetch_tagged_user_count":0,"fetch_preview_comment_count":0,"has_threaded_comments":true,"hoisted_comment_id":null,"hoisted_reply_id":null}"""
            val bodyParams = "av=0&__d=www&__user=0&__a=1&__req=3&dpr=1&__ccg=UNKNOWN&fb_api_caller_class=RelayModern&fb_api_req_friendly_name=PolarisPostActionLoadPostQueryQuery&variables=${URLEncoder.encode(variables, "UTF-8")}&server_timestamps=true&doc_id=10015901848480474"

            val conn = (URL("https://www.instagram.com/api/graphql").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("X-IG-App-ID", "936619743392459")
                setRequestProperty("X-FB-Friendly-Name", "PolarisPostActionLoadPostQueryQuery")
                setRequestProperty("X-ASBD-ID", "129477")
                setRequestProperty("Sec-Fetch-Site", "same-origin")
                setRequestProperty("Origin", "https://www.instagram.com")
                setRequestProperty("Referer", "https://www.instagram.com/p/$shortcode/")
            }
            conn.outputStream.use { it.write(bodyParams.toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val clean = raw.replace("\\/", "/").replace("\\u0026", "&")
                val rx = Regex(""""video_url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)"""")
                val match = rx.find(clean)?.groupValues?.getOrNull(1)
                if (!match.isNullOrBlank() && match.startsWith("http")) {
                    return@runCatching match
                }
            } else {
                conn.disconnect()
            }
            null
        }.getOrNull()
    }

    private fun extractVideoUrlFromHtml(targetUrl: String): String? {
        return runCatching {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")
                setRequestProperty("Sec-Fetch-Mode", "navigate")
            }
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val clean = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
            val patterns = listOf(
                Regex(""""video_url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)""""),
                Regex(""""browser_native_hd_url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)""""),
                Regex(""""browser_native_sd_url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)""""),
                Regex(""""playable_url_quality_hd"\s*:\s*"(https?://[^"]+\.mp4[^"]*)""""),
                Regex(""""playable_url"\s*:\s*"(https?://[^"]+\.mp4[^"]*)""""),
                Regex("""<meta\s+property=["']og:video(?::secure_url)?["']\s+content=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
            )
            for (rx in patterns) {
                val found = rx.find(clean)?.groupValues?.getOrNull(1)
                if (!found.isNullOrBlank() && found.startsWith("http")) {
                    return@runCatching found
                }
            }
            null
        }.getOrNull()
    }

    private fun sniffStreamHeadless(context: Context, pageUrl: String): String? {
        var capturedUrl: String? = null
        val latch = CountDownLatch(1)
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null

        mainHandler.post {
            runCatching {
                webView = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.userAgentString = MOBILE_USER_AGENT
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val u = request?.url?.toString().orEmpty()
                            return !u.startsWith("http://") && !u.startsWith("https://")
                        }

                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                            val u = request?.url?.toString().orEmpty()
                            val l = u.lowercase()
                            if (capturedUrl == null &&
                                (l.contains(".mp4") || l.contains(".m3u8")) &&
                                ("scontent" in l || "fbcdn" in l || "cdninstagram" in l || l.contains(".m3u8")) &&
                                "bytestart" !in l
                            ) {
                                capturedUrl = u
                                latch.countDown()
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                    loadUrl(pageUrl)
                }
            }.onFailure { latch.countDown() }
        }

        latch.await(9, TimeUnit.SECONDS)

        mainHandler.post {
            runCatching {
                webView?.stopLoading()
                webView?.destroy()
            }
        }
        return capturedUrl
    }

    fun buildCookieFileFromWebView(targetUrl: String, workDir: File): File? {
        val manualFile = File(workDir.parentFile, "manual_cookies.txt")
        if (manualFile.exists() && manualFile.length() > 20L) {
            return File(workDir, "fgm_cookies.txt").apply {
                writeText(manualFile.readText())
            }
        }

        return runCatching {
            val cm = CookieManager.getInstance()
            cm.flush()

            val hosts = LinkedHashSet<String>().apply {
                add("https://www.instagram.com/")
                add("https://instagram.com/")
                add("https://www.facebook.com/")
                add("https://m.facebook.com/")
                add("https://facebook.com/")
                runCatching {
                    val uri = URI(targetUrl)
                    val host = uri.host
                    if (!host.isNullOrBlank()) {
                        add("${uri.scheme ?: "https"}://$host/")
                    }
                }
            }

            val entries = mutableListOf<String>()
            val seen = LinkedHashSet<String>()

            for (probe in hosts) {
                val rawHeader = cm.getCookie(probe).orEmpty()
                if (rawHeader.isBlank()) continue
                val domain = runCatching { URI(probe).host.orEmpty() }
                    .getOrDefault("")
                    .removePrefix("www.")
                    .removePrefix("m.")
                if (domain.isBlank()) continue
                val dotDomain = if (domain.startsWith(".")) domain else ".$domain"

                rawHeader.split(";").forEach { part ->
                    val trimmed = part.trim()
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val name = trimmed.substring(0, eqIdx).trim()
                        val value = trimmed.substring(eqIdx + 1).trim()
                        if (name.isNotEmpty() && seen.add("$dotDomain|$name")) {
                            entries.add("$dotDomain\tTRUE\t/\tTRUE\t1893456000\t$name\t$value")
                        }
                    }
                }
            }

            if (entries.isEmpty()) return@runCatching null
            File(workDir, "fgm_cookies.txt").apply {
                writeText("# Netscape HTTP Cookie File\n" + entries.joinToString("\n"))
            }
        }.getOrNull()
    }

    fun getCookieHeaderForUrl(targetUrl: String): String {
        return runCatching {
            val cm = CookieManager.getInstance()
            cm.flush()
            val parts = LinkedHashSet<String>()
            listOf(targetUrl, "https://www.instagram.com/", "https://www.facebook.com/", "https://m.facebook.com/")
                .forEach { probe ->
                    cm.getCookie(probe)?.split(";")?.forEach { c ->
                        val t = c.trim()
                        if (t.isNotEmpty()) parts.add(t)
                    }
                }
            parts.joinToString("; ")
        }.getOrDefault("")
    }

    data class PostMedia(val url: String, val preview: String, val isVideo: Boolean)

    // Read only media belonging to the requested Instagram post.
    fun extractInstagramMedia(pageUrl: String, html: String): List<PostMedia> {
        val code = Regex("""/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
            .find(URI(pageUrl).path.orEmpty())?.groupValues?.get(1) ?: return emptyList()
        fun best(array: org.json.JSONArray?): String {
            if (array == null) return ""
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                .maxByOrNull { it.optLong("width") * it.optLong("height") }
                ?.let { it.optString("url").ifBlank { it.optString("src") } }.orEmpty()
        }
        fun media(node: JSONObject): PostMedia? {
            val preview = best(node.optJSONObject("image_versions2")?.optJSONArray("candidates"))
                .ifBlank { best(node.optJSONArray("display_resources")) }
                .ifBlank { node.optString("display_url") }
            val video = best(node.optJSONArray("video_versions")).ifBlank { node.optString("video_url") }
            val isVideo = node.optBoolean("is_video") || node.optInt("media_type") == 2 || video.isNotBlank()
            val url = if (isVideo) video else preview
            if (!url.startsWith("https://")) return null
            return PostMedia(url, preview, isVideo)
        }
        fun visit(value: Any?, depth: Int): List<PostMedia> {
            if (depth > 60) return emptyList()
            if (value is JSONObject) {
                if (value.optString("shortcode") == code || value.optString("code") == code) {
                    val carousel = value.optJSONArray("carousel_media")
                    val edges = value.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
                    val children = carousel ?: edges
                    if (children != null) {
                        val found = (0 until children.length()).mapNotNull { i ->
                            children.optJSONObject(i)?.let { media(it.optJSONObject("node") ?: it) }
                        }
                        if (found.isNotEmpty()) return found.distinctBy { it.url }
                    } else {
                        media(value)?.let { return listOf(it) }
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val found = visit(value.opt(keys.next()), depth + 1)
                    if (found.isNotEmpty()) return found
                }
            } else if (value is org.json.JSONArray) {
                for (i in 0 until value.length()) {
                    val found = visit(value.opt(i), depth + 1)
                    if (found.isNotEmpty()) return found
                }
            }
            return emptyList()
        }
        val scripts = Regex("""<script\b[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
        for (match in scripts.findAll(html)) {
            val json = match.groupValues[1].trim()
            if (!json.startsWith("{") && !json.startsWith("[")) continue
            val parsed = runCatching { org.json.JSONTokener(json).nextValue() }.getOrNull()
            val found = visit(parsed, 0)
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    fun analyzePostMedia(pageUrl: String): List<PostMedia> {
        val host = URI(pageUrl).host.orEmpty().lowercase()
        if (host == "instagram.com" || host.endsWith(".instagram.com")) {
            val conn = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                CookieManager.getInstance().getCookie(pageUrl)?.let { setRequestProperty("Cookie", it) }
            }
            val html = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
            val items = extractInstagramMedia(pageUrl, html)
            if (items.isNotEmpty()) return items
        }
        return extractImageUrlsFromPage(pageUrl, "").map { PostMedia(it, it, false) }
    }

    fun downloadPostVideo(url: String, workDir: File, index: Int, page: String): File? {
        val file = File(workDir, "fgm_" + System.currentTimeMillis() + "_" + index + ".mp4")
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Referer", page)
            }
            try {
                if (conn.responseCode !in 200..299 || !conn.contentType.orEmpty().startsWith("video/mp4")) return null
                conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                if (file.length() > 0) file else null
            } finally { conn.disconnect() }
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    fun extractImageUrlsFromPage(pageUrl: String, cookieHeader: String): List<String> {
        val conn = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", MOBILE_USER_AGENT)
            val scopedCookie = CookieManager.getInstance().getCookie(pageUrl)
            if (!scopedCookie.isNullOrBlank()) setRequestProperty("Cookie", scopedCookie)
        }
        val finalUrl = pageUrl
        val rawText = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
        val host = URI(pageUrl).host.orEmpty().lowercase()
        if (host == "instagram.com" || host.endsWith(".instagram.com")) {
            val found = extractInstagramMedia(pageUrl, rawText).filter { !it.isVideo }.map { it.url }
            if (found.isNotEmpty()) return found
            // Only use the post's Open Graph image when structured media is unavailable.
            return Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(rawText)
                .mapNotNull { match ->
                    val attrs = Regex("""([\w:-]+)\s*=\s*["']([^"']*)["']""").findAll(match.value)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    if (attrs["property"] == "og:image") attrs["content"]?.replace("&amp;", "&") else null
                }.filter { it.startsWith("https://") }.distinct().take(1).toList()
        }

        val unescaped = rawText.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        val baseUri = URI(finalUrl)
        val candidates = LinkedHashSet<String>()

        fun addCandidate(raw: String) {
            val cleaned = raw.trim().trim('"', '\'', '\\', ')', ']', '}')
            if (cleaned.isEmpty() || cleaned.startsWith("data:image")) return
            runCatching {
                val resolved = baseUri.resolve(cleaned).toString()
                if (!resolved.startsWith("http")) return
                val l = resolved.lowercase()
                if ("rsrc.php" in l || "emoji" in l || "sprite" in l || "1x1" in l ||
                    "s150x150" in l || "s320x320" in l || "p50x50" in l || "favicon" in l || ".svg" in l
                ) return
                candidates.add(resolved)
            }
        }

        Regex("""(?:src|data-src|data-lazy-src|content)\s*=\s*["']([^"']+\.(?:jpg|jpeg|png|webp)(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
            .findAll(unescaped).forEach { addCandidate(it.groupValues[1]) }

        Regex(""""(?:display_url|image_url|uri|url)"\s*:\s*"(https?://[^"]+\.(?:jpg|jpeg|png|webp)[^"]*)"""", RegexOption.IGNORE_CASE)
            .findAll(unescaped).forEach { addCandidate(it.groupValues[1]) }

        Regex("""srcset\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(unescaped).forEach { match ->
                val best = match.groupValues[1].split(",").lastOrNull()?.trim()?.substringBefore(" ")
                if (!best.isNullOrBlank()) addCandidate(best)
            }

        val metaCdn = candidates.filter { url ->
            val l = url.lowercase()
            "scontent" in l || "fbcdn.net" in l || "cdninstagram.com" in l
        }
        return (if (metaCdn.isNotEmpty()) metaCdn else candidates.toList()).take(40)
    }

    fun downloadSingleImage(imageUrl: String, workDir: File, index: Int, refererUrl: String, cookieHeader: String): File? {
        return runCatching {
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("User-Agent", MOBILE_USER_AGENT)
                setRequestProperty("Referer", refererUrl)
                CookieManager.getInstance().getCookie(imageUrl)?.let { setRequestProperty("Cookie", it) }
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            val contentType = conn.contentType?.lowercase().orEmpty()
            if (contentType.isNotEmpty() && !contentType.startsWith("image/")) {
                conn.disconnect()
                return@runCatching null
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (bytes.isEmpty()) return@runCatching null

            val ext = when {
                "png" in contentType || imageUrl.contains(".png", true) -> "png"
                "webp" in contentType || imageUrl.contains(".webp", true) -> "webp"
                else -> "jpg"
            }
            val padded = index.toString().padStart(2, '0')
            File(workDir, "fgm_${System.currentTimeMillis()}_$padded.$ext").apply { writeBytes(bytes) }
        }.getOrNull()
    }

    fun parseAvailableLanguages(output: String): List<String> {
        val langs = LinkedHashSet<String>()
        val lineRegex = Regex("""^([a-zA-Z]{2,3}(?:-[a-zA-Z0-9]+)?)\s+""")
        output.lines().forEach { line ->
            val match = lineRegex.find(line.trim())
            if (match != null) {
                val code = match.groupValues[1]
                if (code.lowercase() !in setOf("language", "info", "debug", "warning", "error")) {
                    langs.add(code)
                }
            }
        }
        return langs.toList()
    }

    fun exportToPublicDownloads(context: Context, workDir: File): List<String> {
        val saved = mutableListOf<String>()
        val files = workDir.listFiles()?.filter {
            it.isFile && !it.name.equals("fgm_cookies.txt", true) && it.length() > 0L
        }.orEmpty().sortedBy { it.name }

        for (file in files) {
            val mime = when (file.extension.lowercase()) {
                "mp4" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "srt" -> "application/x-subrip"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "application/octet-stream"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FGMDownloader")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                    saved.add(file.name)
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FGMDownloader").apply { mkdirs() }
                val dest = File(dir, file.name)
                file.copyTo(dest, overwrite = true)
                MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mime), null)
                saved.add(file.name)
            }
        }
        return saved
    }

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "FGMDownloader", NotificationManager.IMPORTANCE_LOW)
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    fun buildNotification(context: Context, text: String, progress: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("FGMDownloader")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)
            .build()
    }

    fun updateNotification(context: Context, text: String, progress: Int, indeterminate: Boolean) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, buildNotification(context, text, progress, indeterminate))
    }
}
