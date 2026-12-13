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
import java.net.URLDecoder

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

        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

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
            val targetUrl = normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl")

            val workDir = File(cacheDir, "fgm_subs_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                val cookieFile = buildCookieFileFromWebView(targetUrl, workDir)
                if (cookieFile != null) {
                    appendLog("[SESSIONE] Cookie caricati automaticamente da WebView.")
                }

                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--list-subs")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--user-agent", MOBILE_USER_AGENT)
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
            val targetUrl = normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl | Sub: $subLang \vert{} Incorpora:$embedSubs")

            val workDir = File(cacheDir, "fgm_work_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                val cookieFile = buildCookieFileFromWebView(targetUrl, workDir)
                if (cookieFile != null) {
                    appendLog("[SESSIONE] Cookie caricati automaticamente da WebView.")
                } else {
                    appendLog("[SESSIONE] Nessun cookie salvato (se fallisce su FB/IG, apri il link in 'Cattura .m3u8/.mp4' ed effettua il login).")
                }

                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("-o", workDir.absolutePath + "/%(title).80s.%(ext)s")
                    addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/best")
                    addOption("--merge-output-format", "mp4")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--newline")
                    addOption("--user-agent", MOBILE_USER_AGENT)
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
            appendLog("=== ESTRAZIONE IMMAGINI / CAROSELLO ===")
            val targetUrl = normalizeAndResolveUrl(rawUrl)
            appendLog("URL: $targetUrl")

            val workDir = File(cacheDir, "fgm_img_" + System.currentTimeMillis()).apply { mkdirs() }

            try {
                val cookieHeader = getCookieHeaderForUrl(targetUrl)
                if (cookieHeader.isNotBlank()) {
                    appendLog("[SESSIONE] Header Cookie applicato alla richiesta immagini.")
                }

                val imageUrls = extractImageUrlsFromPage(targetUrl, cookieHeader)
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

                    val downloaded = downloadSingleImage(imgUrl, workDir, savedCount + 1, targetUrl, cookieHeader)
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
                        "[AVVISO] Nessuna immagine scaricabile trovata. Se il post richiede login, aprilo prima con 'Cattura .m3u8/.mp4' per salvare la sessione."
                    )
                }
            } catch (e: Exception) {
                appendLog
