package com.fgm.downloader

import android.app.Service
import android.content.Intent
import android.os.IBinder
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

        private const val PROCESS_ID = "fgm_worker_v14"

        private val _uiState = MutableStateFlow(DownloadUiState())
        val uiState = _uiState.asStateFlow()

        fun appendLog(line: String) {
            val updated = (_uiState.value.logs + line).takeLast(300)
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
        DownloadServiceHelpers.createNotificationChannel(this)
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
                        DownloadServiceHelpers.NOTIF_ID,
                        DownloadServiceHelpers.buildNotification(this, "Rilevamento sottotitoli...", 0, true)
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
                        DownloadServiceHelpers.NOTIF_ID,
                        DownloadServiceHelpers.buildNotification(this, "Download in corso...", 0, true)
                    )
                    runDownload(url, subLang, embedSubs)
                }
            }

            ACTION_DOWNLOAD_IMAGES -> {
                val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
                if (url.isNotEmpty()) {
                    startForeground(
                        DownloadServiceHelpers.NOTIF_ID,
                        DownloadServiceHelpers.buildNotification(this, "Estrazione immagini...", 0, true)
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
            _uiState.value = _uiState.value.copy(isRunning = true, progress = 0f, statusText = "Scansione sottotitoli...")
            appendLog("=== RILEVA SOTTOTITOLI ===")
            val targetUrl = DownloadServiceHelpers.normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl")

            val workDir = File(cacheDir, "fgm_subs_" + System.currentTimeMillis()).apply { mkdirs() }
            try {
                val cookieFile = DownloadServiceHelpers.buildCookieFileFromWebView(targetUrl, workDir)
                if (cookieFile != null) appendLog("[SESSIONE] Cookie caricati.")

                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--list-subs")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--user-agent", DownloadServiceHelpers.MOBILE_USER_AGENT)
                    if (cookieFile != null && cookieFile.exists()) {
                        addOption("--cookies", cookieFile.absolutePath)
                    }
                }

                val response = YoutubeDL.getInstance().execute(request, PROCESS_ID) { _, _, line ->
                    if (line.isNotBlank()) appendLog(line)
                }

                val output = (response.out ?: "") + "\n" + (response.err ?: "")
                val foundLangs = DownloadServiceHelpers.parseAvailableLanguages(output)
                val finalOptions = (listOf("NESSUNO") + foundLangs).distinct()

                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = if (foundLangs.isEmpty()) "Nessun sottotitolo rilevato" else "Trovate ${foundLangs.size} lingue",
                    detectedSubs = finalOptions
                )
                appendLog("[OK] Lingue disponibili: ${foundLangs.joinToString(", ").ifEmpty { "nessuna" }}")
            } catch (e: Exception) {
                appendLog("[ERRORE] ${e.message}")
                _uiState.value = _uiState.value.copy(isRunning = false, statusText = "Errore scansione")
            } finally {
                workDir.deleteRecursively()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun executeYtDlpDownload(
        urlToFetch: String,
        workDir: File,
        cookieFile: File?,
        subLang: String,
        embedSubs: Boolean,
        forceH264: Boolean
    ) {
        val request = YoutubeDLRequest(urlToFetch).apply {
            addOption("-o", workDir.absolutePath + "/%(title).80s.%(ext)s")
            addOption("-f", "bv*[vcodec^=avc]+ba[ext=m4a]/bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/best")
            addOption("--merge-output-format", "mp4")
            addOption("--no-playlist")
            addOption("--no-check-certificates")
            addOption("--newline")
            addOption("--user-agent", DownloadServiceHelpers.MOBILE_USER_AGENT)
            if (forceH264) {
                addOption("--recode-video", "mp4")
                addOption("--postprocessor-args", "VideoConvertor:-c:v libx264 -preset ultrafast -crf 23 -pix_fmt yuv420p -c:a aac")
            }
            if (cookieFile != null && cookieFile.exists()) {
                addOption("--cookies", cookieFile.absolutePath)
            }
            if (subLang != "NESSUNO") {
                addOption("--write-subs")
                addOption("--write-auto-subs")
                addOption("--sub-langs", "$subLang.*,$subLang")
                addOption("--sub-format", "srt")
                addOption("--convert-subs", "srt")
                if (embedSubs) addOption("--embed-subs")
            }
        }

        YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, etaInSeconds, line ->
            if (progress >= 0f) {
                val pct = progress.toInt().coerceIn(0, 100)
                val status = "Scaricamento: $pct% (ETA: ${etaInSeconds}s)"
                _uiState.value = _uiState.value.copy(progress = pct / 100f, statusText = status)
                DownloadServiceHelpers.updateNotification(this@DownloadForegroundService, status, pct, false)
            }
            if (line.isNotBlank()) appendLog(line)
        }
    }

    private fun runDownload(rawUrl: String, subLang: String, embedSubs: Boolean) {
        currentJob?.cancel()
        currentJob = serviceScope.launch {
            _uiState.value = _uiState.value.copy(isRunning = true, progress = 0f, statusText = "Avvio download...")
            appendLog("=== AVVIO DOWNLOAD v14 ===")
            val targetUrl = DownloadServiceHelpers.normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl | Sub: $subLang | Incorpora: $embedSubs")

            val workDir = File(cacheDir, "fgm_work_" + System.currentTimeMillis()).apply { mkdirs() }
            try {
                val cookieFile = DownloadServiceHelpers.buildCookieFileFromWebView(targetUrl, workDir)
                if (cookieFile != null) {
                    appendLog("[SESSIONE] Cookie caricati.")
                }

                var primaryFailed = false
                try {
                    executeYtDlpDownload(targetUrl, workDir, cookieFile, subLang, embedSubs, forceH264 = false)
                } catch (firstErr: Exception) {
                    primaryFailed = true
                    appendLog("[PARACADUTE] Avvio estrazione automatica alternativa...")
                }

                val hasFilesAfterPrimary = workDir.listFiles()?.any {
                    it.isFile && !it.name.equals("fgm_cookies.txt", true) && it.length() > 0L
                } == true

                if (primaryFailed || !hasFilesAfterPrimary) {
                    _uiState.value = _uiState.value.copy(statusText = "Paracadute automatico in corso...")
                    val fallbackStream = DownloadServiceHelpers.resolveMetaDirectVideoFallback(
                        this@DownloadForegroundService,
                        targetUrl
                    )
                    if (!fallbackStream.isNullOrBlank()) {
                        appendLog("[PARACADUTE] Flusso video trovato! Conversione H.264 compatibile...")
                        executeYtDlpDownload(
                            urlToFetch = fallbackStream,
                            workDir = workDir,
                            cookieFile = cookieFile,
                            subLang = "NESSUNO",
                            embedSubs = false,
                            forceH264 = true
                        )
                    } else {
                        appendLog("[PARACADUTE] Nessun flusso pubblico estratto. Se è un profilo privato, carica Cookies.txt in 'Cattura .m3u8/.mp4'.")
                    }
                }

                val exported = DownloadServiceHelpers.exportToPublicDownloads(this@DownloadForegroundService, workDir)
                if (exported.isNotEmpty()) {
                    exported.forEach { appendLog("[SALVATO] Download/FGMDownloader/$it") }
                    _uiState.value = _uiState.value.copy(isRunning = false, progress = 1f, statusText = "Completato (${exported.size} file)")
                } else {
                    _uiState.value = _uiState.value.copy(isRunning = false, statusText = "Nessun file salvato")
                }
            } catch (e: Exception) {
                appendLog("[ERRORE] ${e.message}")
                _uiState.value = _uiState.value.copy(isRunning = false, statusText = "Errore download")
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
            _uiState.value = _uiState.value.copy(isRunning = true, progress = 0f, statusText = "Ricerca immagini...")
            appendLog("=== ESTRAZIONE IMMAGINI / CAROSELLO ===")
            val targetUrl = DownloadServiceHelpers.normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl")

            val workDir = File(cacheDir, "fgm_img_" + System.currentTimeMillis()).apply { mkdirs() }
            try {
                val cookieHeader = DownloadServiceHelpers.getCookieHeaderForUrl(targetUrl)
                val imageUrls = DownloadServiceHelpers.extractImageUrlsFromPage(targetUrl, cookieHeader)
                appendLog("[IMMAGINI] Trovati ${imageUrls.size} URL candidati.")

                var savedCount = 0
                imageUrls.forEachIndexed { index, imgUrl ->
                    val pct = (((index + 1).toFloat() / imageUrls.size.coerceAtLeast(1)) * 100f).toInt()
                    _uiState.value = _uiState.value.copy(
                        progress = pct / 100f,
                        statusText = "Immagine ${index + 1}/${imageUrls.size}"
                    )
                    DownloadServiceHelpers.updateNotification(
                        this@DownloadForegroundService,
                        "Immagine ${index + 1}/${imageUrls.size}",
                        pct,
                        false
                    )
                    if (DownloadServiceHelpers.downloadSingleImage(imgUrl, workDir, savedCount + 1, targetUrl, cookieHeader) != null) {
                        savedCount++
                    }
                }

                val exported = DownloadServiceHelpers.exportToPublicDownloads(this@DownloadForegroundService, workDir)
                exported.forEach { appendLog("[SALVATO] Download/FGMDownloader/$it") }

                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    progress = if (exported.isNotEmpty()) 1f else 0f,
                    statusText = if (exported.isNotEmpty()) "Salvati ${exported.size} file" else "Nessuna immagine salvata"
                )
            } catch (e: Exception) {
                appendLog("[ERRORE IMMAGINI] ${e.message}")
                _uiState.value = _uiState.value.copy(isRunning = false, statusText = "Errore immagini")
            } finally {
                workDir.deleteRecursively()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }
}
