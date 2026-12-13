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
                        buildNotification("Download in corso
