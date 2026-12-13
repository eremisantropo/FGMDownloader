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
                appendLog("[OK] Lingue disponibili: ${foundLangs.joinToString
