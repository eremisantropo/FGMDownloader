package com.fgm.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class DownloadUiState(
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "Pronto",
    val logs: List<String> = emptyList(),
    val detectedSubs: List<String> = listOf("NESSUNO", "it", "en", "es", "fr", "de", "ar")
)

class DownloadForegroundService : Service() {

    companion object {
        const val ACTION_START_DOWNLOAD = "com.fgm.downloader.START_DOWNLOAD"
        const val ACTION_DOWNLOAD_IMAGES = "com.fgm.downloader.DOWNLOAD_IMAGES"
        const val ACTION_SCAN_SUBS = "com.fgm.downloader.SCAN_SUBS"
        const val ACTION_CANCEL = "com.fgm.downloader.CANCEL"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_SUB_LANG = "extra_sub_lang"
        const val EXTRA_EMBED_SUBS = "extra_embed_subs"

        private const val CHANNEL_ID = "fgm_downloader_channel"
        private const val NOTIF_ID = 1301
        private const val PROCESS_ID = "fgm_worker_v14"

        private val _uiState = MutableStateFlow(DownloadUiState())
        val uiState = _uiState.asStateFlow()

        fun appendLog(line: String) {
            val current = _uiState.value.logs
            val updated = (current + line).takeLast(300)
            _uiState.value = _uiState.value.copy(logs = updated)
        }

        fun clearLogs() {
            _uiState.value = _uiState.value.copy(
                logs = emptyList(),
                progress = 0f,
                statusText = "Pronto"
            )
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                YoutubeDL.getInstance().destroyProcessById(PROCESS_ID)
                currentJob?.cancel()
                _uiState.value = _uiState.value.copy(isRunning = false, statusText = "Annullato")
                appendLog("[STOP] Operazione annullata dall'utente.")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_SCAN_SUBS -> {
                val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
                if (url.isNotEmpty()) {
                    startForeground(
                        NOTIF_ID,
                        buildNotification("Rilevamento sottotitoli...", 0, indeterminate = true)
                    )
                    runScanSubs(url)
                }
            }

            ACTION_START_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
                val subLang = intent.getStringExtra(EXTRA_SUB_LANG) ?: "NESSUNO"
                val embedSubs = intent.getBooleanExtra(EXTRA_EMBED_SUBS, true)
                if (url.isNotEmpty()) {
                    startForeground(
                        NOTIF_ID,
                        buildNotification("Download in corso...", 0, indeterminate = true)
                    )
                    runDownload(url, subLang, embedSubs)
                }
            }

            ACTION_DOWNLOAD_IMAGES -> {
                val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
                if (url.isNotEmpty()) {
                    startForeground(
                        NOTIF_ID,
                        buildNotification("Estrazione immagini...", 0, indeterminate = true)
                    )
                    runDownloadImages(url)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun runScanSubs(rawUrl: String) {
        currentJob?.cancel()
        currentJob = serviceScope.launch {
            _uiState.value = _uiState.value.copy(
                isRunning = true,
                progress = 0f,
                statusText = "Scansione sottotitoli..."
            )
            appendLog("=== RILEVA SOTTOTITOLI ===")
            appendLog("URL: $rawUrl")

            val workDir = File(cacheDir, "fgm_subs_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                val cookieFile = buildCookieFileFromWebView(rawUrl, workDir)
                if (cookieFile != null) {
                    appendLog("[SESSIONE] Cookie caricati automaticamente da WebView.")
                } else {
                    appendLog("[SESSIONE] Nessun cookie salvato per questo dominio.")
                }

                val request = YoutubeDLRequest(rawUrl).apply {
                    addOption("--list-subs")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    if (cookieFile != null && cookieFile.exists()) {
                        addOption("--cookies", cookieFile.absolutePath)
                    }
                }

                val response = YoutubeDL.getInstance().execute(request, PROCESS_ID) { _, _, line ->
                    if (line.isNotBlank()) appendLog(line)
                }

                val output = (response.out ?: "") + "\n" + (response.err ?: "")
                val foundLangs = parseAvailableLanguages(output)
                val finalOptions = (listOf("NESSUNO") + foundLangs).distinct()

                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = if (foundLangs.isEmpty()) {
                        "Nessun sottotitolo rilevato"
                    } else {
                        "Trovate ${foundLangs.size} lingue"
                    },
                    detectedSubs = finalOptions
                )
                appendLog(
                    "[OK] Lingue disponibili: ${foundLangs.joinToString(", ").ifEmpty { "nessuna" }}"
                )
            } catch (e: Exception) {
                appendLog("[ERRORE] ${e.message}")
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = "Errore scansione"
                )
            } finally {
                workDir.deleteRecursively()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun runDownload(rawUrl: String, subLang: String, embedSubs: Boolean) {
        currentJob?.cancel()
        currentJob = serviceScope.launch {
            _uiState.value = _uiState.value.copy(
                isRunning = true,
                progress = 0f,
                statusText = "Avvio download..."
            )
            appendLog("=== AVVIO DOWNLOAD v14 ===")
            appendLog("URL: $rawUrl | Sub: $subLang \vert{} Incorpora:$embedSubs")

            val workDir = File(cacheDir, "fgm_work_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                val cookieFile = buildCookieFileFromWebView(rawUrl, workDir)
                if (cookieFile != null) {
                    appendLog("[SESSIONE] Cookie caricati automaticamente da WebView.")
                } else {
                    appendLog("[SESSIONE] Nessun cookie salvato per questo dominio.")
                }

                val request = YoutubeDLRequest(rawUrl).apply {
                    addOption("-o", workDir.absolutePath + "/%(title).80s.%(ext)s")
                    addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/best")
                    addOption("--merge-output-format", "mp4")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--newline")
                    if (cookieFile != null && cookieFile.exists()) {
                        addOption("--cookies", cookieFile.absolutePath)
                    }

                    if (subLang != "NESSUNO") {
                        addOption("--write-subs")
                        addOption("--write-auto-subs")
                        addOption("--sub-langs", "$subLang.*,$subLang")
                        addOption("--sub-format", "srt")
                        addOption("--convert-subs", "srt")
                        if (embedSubs) {
                            addOption("--embed-subs")
                        }
                    }
                }

                YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, etaInSeconds, line ->
                    if (progress >= 0f) {
                        val pct = progress.toInt().coerceIn(0, 100)
                        val normalized = pct / 100f
                        val status = "Scaricamento: $pct\% (ETA:${etaInSeconds}s)"
                        _uiState.value = _uiState.value.copy(
                            progress = normalized,
                            statusText = status
                        )
                        updateNotification(status, pct, indeterminate = false)
                    }
                    if (line.isNotBlank()) {
                        appendLog(line)
                    }
                }

                val exportedFiles = exportToPublicDownloads(workDir)
                if (exportedFiles.isNotEmpty()) {
                    exportedFiles.forEach { name ->
                        appendLog("[SALVATO] Download/FGMDownloader/$name")
                    }
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        progress = 1f,
                        statusText = "Completato (${exportedFiles.size} file)"
                    )
                } else {
                    appendLog("[AVVISO] Nessun file finale trovato nella cartella di lavoro.")
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        statusText = "Nessun file salvato"
                    )
                }
            } catch (e: Exception) {
                appendLog("[ERRORE] ${e.message}")
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = "Errore download"
                )
            } finally {
                workDir.deleteRecursively()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun runDownloadImages(rawUrl: String) {
        currentJob?.cancel()
        currentJob = serviceScope.launch {
            _uiState.value = _uiState.value.copy(
                isRunning = true,
                progress = 0f,
                statusText = "Ricerca immagini..."
            )
            appendLog("=== ESTRAZIONE IMMAGINI (SOLO INSTAGRAM) ===")
            appendLog("URL: $rawUrl")

            val workDir = File(cacheDir, "fgm_img_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                if (!isInstagramUrl(rawUrl)) {
                    appendLog("[AVVISO] Estrazione foto abilitata solo per link Instagram.")
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        progress = 0f,
                        statusText = "Solo Instagram per foto"
                    )
                    return@launch
                }

                val cookieHeader = getCookieHeaderForUrl(rawUrl)
                if (cookieHeader.isNotBlank()) {
                    appendLog("[SESSIONE] Header Cookie applicato alla richiesta immagini.")
                }

                val imageUrls = extractImageUrlsFromPage(rawUrl, cookieHeader)
                appendLog("[IMMAGINI] Trovati ${imageUrls.size} URL candidati.")

                var savedCount = 0
                imageUrls.forEachIndexed { index, imgUrl ->
                    val total = imageUrls.size.coerceAtLeast(1)
                    val pct = (((index + 1).toFloat() / total) * 100f).toInt()
                    _uiState.value = _uiState.value.copy(
                        progress = pct / 100f,
                        statusText = "Salvataggio immagine ${index + 1}/${imageUrls.size}"
                    )
                    updateNotification(
                        "Immagine ${index + 1}/${imageUrls.size}",
                        pct,
                        indeterminate = false
                    )

                    val downloaded = downloadSingleImage(imgUrl, workDir, index + 1, rawUrl, cookieHeader)
                    if (downloaded != null) {
                        savedCount++
                    }
                }

                val exported = exportToPublicDownloads(workDir)
                exported.forEach { name ->
                    appendLog("[SALVATO] Download/FGMDownloader/$name")
                }

                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    progress = if (exported.isNotEmpty()) 1f else 0f,
                    statusText = if (exported.isNotEmpty()) {
                        "Salvati ${exported.size} file"
                    } else {
                        "Nessuna immagine salvata"
                    }
                )
                if (savedCount == 0) {
                    appendLog(
                        "[AVVISO] Nessuna immagine scaricabile trovata (su Instagram il server può bloccare l'accesso senza sessione o caricare i media via JS)."
                    )
                }
            } catch (e: Exception) {
                appendLog("[ERRORE IMMAGINI] ${e.message}")
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = "Errore immagini"
                )
            } finally {
                workDir.deleteRecursively()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun isInstagramUrl(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl).host.orEmpty().lowercase() }.getOrDefault("")
        return host == "instagram.com" ||
            host.endsWith(".instagram.com") ||
            host == "instagr.am" ||
            host.endsWith(".instagr.am")
    }

    private fun buildCookieFileFromWebView(targetUrl: String, workDir: File): File? {
        return runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.flush()

            val hosts = LinkedHashSet<String>().apply {
                add("https://www.instagram.com/")
                add("https://instagram.com/")
                add("https://www.facebook.com/")
                add("https://m.facebook.com/")
                add("https://facebook.com/")
                runCatching {
                    val uri = URI(targetUrl)
                    val scheme = uri.scheme ?: "https"
                    val host = uri.host
                    if (!host.isNullOrBlank()) {
                        add("$scheme://$host/")
                    }
                }
            }

            val entries = mutableListOf<String>()
            val seenPairs = LinkedHashSet<String>()

            for (probeUrl in hosts) {
                val rawCookieHeader = cookieManager.getCookie(probeUrl).orEmpty()
                if (rawCookieHeader.isBlank()) continue

                val domain = runCatching { URI(probeUrl).host.orEmpty() }
                    .getOrDefault("")
                    .removePrefix("www.")
                    .removePrefix("m.")
                if (domain.isBlank()) continue

                val dotDomain = if (domain.startsWith(".")) domain else ".$domain"

                rawCookieHeader.split(";").forEach { part ->
                    val trimmed = part.trim()
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val name = trimmed.substring(0, eqIdx).trim()
                        val value = trimmed.substring(eqIdx + 1).trim()
                        val dedupKey = "$dotDomain\vert{}$name"
                        if (name.isNotEmpty() && seenPairs.add(dedupKey)) {
                            entries.add("$dotDomain\tTRUE\t/\tTRUE\t1893456000\t$name\t$value")
                        }
                    }
                }
            }

            if (entries.isEmpty()) return@runCatching null

            val cookieFile = File(workDir, "fgm_cookies.txt")
            val content = buildString {
                appendLine("# Netscape HTTP Cookie File")
                entries.forEach { appendLine(it) }
            }
            cookieFile.writeText(content)
            cookieFile
        }.getOrNull()
    }

    private fun getCookieHeaderForUrl(targetUrl: String): String {
        return runCatching {
            val cm = CookieManager.getInstance()
            cm.flush()
            val parts = LinkedHashSet<String>()
            listOf(
                targetUrl,
                "https://www.instagram.com/",
                "https://www.facebook.com/"
            ).forEach { probe ->
                cm.getCookie(probe)?.split(";")?.forEach { cookie ->
                    val trimmed = cookie.trim()
                    if (trimmed.isNotEmpty()) parts.add(trimmed)
                }
            }
            parts.joinToString("; ")
        }.getOrDefault("")
    }

    private fun extractImageUrlsFromPage(pageUrl: String, cookieHeader: String): List<String> {
        val conn = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
            )
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7")
            if (cookieHeader.isNotBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }

        val finalUrl = conn.url?.toString() ?: pageUrl
        val rawText = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()

        val unescaped = rawText
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")

        val baseUri = URI(finalUrl)
        val candidates = LinkedHashSet<String>()

        fun addCandidate(rawCandidate: String) {
            val cleaned = rawCandidate
                .trim()
                .trim('"', '\'', '\\', ')', ']', '}')
            if (cleaned.isEmpty() || cleaned.startsWith("data:image")) return

            runCatching {
                val resolved = baseUri.resolve(cleaned).toString()
                if (!resolved.startsWith("http://") && !resolved.startsWith("https://")) return
                val lower = resolved.lowercase()
                if ("rsrc.php" in lower || "emoji" in lower || "sprite" in lower || "1x1" in lower) {
                    return
                }
                candidates.add(resolved)
            }
        }

        val attrRegex = Regex(
            """(?:src|data-src|data-lazy-src|href|content)\s*=\s*["']([^"']+\.(?:jpg|jpeg|png|webp)(?:\?[^"']*)?)["']""",
            RegexOption.IGNORE_CASE
        )
        attrRegex.findAll(unescaped).forEach { match ->
            addCandidate(match.groupValues[1])
        }

        val jsonUrlRegex = Regex(
            """https?://[^\s"'<>\\]+?\.(?:jpg|jpeg|png|webp)(?:\?[^\s"'<>\\]*)?""",
            RegexOption.IGNORE_CASE
        )
        jsonUrlRegex.findAll(unescaped).forEach { match ->
            addCandidate(match.value)
        }

        val fieldUrlRegex = Regex(
            """["'](?:display_url|src|url)["']\s*:\s*["'](https?://[^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        fieldUrlRegex.findAll(unescaped).forEach { match ->
            val candidate = match.groupValues[1]
            val lower = candidate.lowercase()
            if (".jpg" in lower || ".jpeg" in lower || ".png" in lower || ".webp" in lower || "fbcdn" in lower || "cdninstagram" in lower) {
                addCandidate(candidate)
            }
        }

        return candidates.take(40)
    }

    private fun downloadSingleImage(
        imgUrl: String,
        outDir: File,
        idx: Int,
        refererUrl: String,
        cookieHeader: String
    ): File? {
        return runCatching {
            val conn = (URL(imgUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
                )
                setRequestProperty("Referer", refererUrl)
                setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                if (cookieHeader.isNotBlank()) {
                    setRequestProperty("Cookie", cookieHeader)
                }
            }

            val contentType = conn.contentType.orEmpty().lowercase()
            if ("text/html" in contentType) {
                conn.disconnect()
                return@runCatching null
            }

            val ext = when {
                "png" in contentType || imgUrl.lowercase().contains(".png") -> "png"
                "webp" in contentType || imgUrl.lowercase().contains(".webp") -> "webp"
                else -> "jpg"
            }

            val target = File(outDir, "fgm_img_" + System.currentTimeMillis() + "_" + idx + "." + ext)
            conn.inputStream.use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            }
            conn.disconnect()

            if (target.length() < 2048L) {
                target.delete()
                null
            } else {
                target
            }
        }.getOrNull()
    }

    private fun parseAvailable
