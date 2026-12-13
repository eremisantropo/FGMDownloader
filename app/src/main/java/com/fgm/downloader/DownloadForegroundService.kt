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
        const val ACTION_SCAN_SUBS = "com.fgm.downloader.SCAN_SUBS"
        const val ACTION_CANCEL = "com.fgm.downloader.CANCEL"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_SUB_LANG = "extra_sub_lang"
        const val EXTRA_EMBED_SUBS = "extra_embed_subs"

        private const val CHANNEL_ID = "fgm_downloader_channel"
        private const val NOTIF_ID = 1301
        private const val PROCESS_ID = "fgm_worker_v13"

        private val _uiState = MutableStateFlow(DownloadUiState())
        val uiState = _uiState.asStateFlow()

        fun appendLog(line: String) {
            val current = _uiState.value.logs
            val updated = (current + line).takeLast(300)
            _uiState.value = _uiState.value.copy(logs = updated)
        }

        fun clearLogs() {
            _uiState.value = _uiState.value.copy(logs = emptyList(), progress = 0f, statusText = "Pronto")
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
                    startForeground(NOTIF_ID, buildNotification("Rilevamento sottotitoli...", 0, indeterminate = true))
                    runScanSubs(url)
                }
            }

            ACTION_START_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
                val subLang = intent.getStringExtra(EXTRA_SUB_LANG) ?: "NESSUNO"
                val embedSubs = intent.getBooleanExtra(EXTRA_EMBED_SUBS, true)
                if (url.isNotEmpty()) {
                    startForeground(NOTIF_ID, buildNotification("Download in corso...", 0, indeterminate = true))
                    runDownload(url, subLang, embedSubs)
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

            try {
                val request = YoutubeDLRequest(rawUrl).apply {
                    addOption("--list-subs")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                }

                val response = YoutubeDL.getInstance().execute(request, PROCESS_ID) { _, _, line ->
                    if (line.isNotBlank()) appendLog(line)
                }

                val output = (response.out ?: "") + "\n" + (response.err ?: "")
                val foundLangs = parseAvailableLanguages(output)
                val finalOptions = (listOf("NESSUNO") + foundLangs).distinct()

                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = if (foundLangs.isEmpty()) "Nessun sottotitolo rilevato" else "Trovate ${foundLangs.size} lingue",
                    detectedSubs = finalOptions
                )
                appendLog("[OK] Lingue disponibili: ${foundLangs.joinToString(", ").ifEmpty { "nessuna" }}")
            } catch (e: Exception) {
                appendLog("[ERRORE] ${e.message}")
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = "Errore scansione"
                )
            } finally {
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
            appendLog("=== AVVIO DOWNLOAD v13 ===")
            appendLog("URL: $rawUrl | Sub: $subLang | Incorpora: $embedSubs")

            val workDir = File(cacheDir, "fgm_work_${System.currentTimeMillis()}").apply { mkdirs() }

            try {
                val request = YoutubeDLRequest(rawUrl).apply {
                    addOption("-o", "${workDir.absolutePath}/%(title).80s.%(ext)s")
                    addOption("-f", "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/best")
                    addOption("--merge-output-format", "mp4")
                    addOption("--no-playlist")
                    addOption("--no-check-certificates")
                    addOption("--newline")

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
                        val status = "Scaricamento: $pct% (ETA: ${etaInSeconds}s)"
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

    private fun parseAvailableLanguages(output: String): List<String> {
        val defaultPriority = listOf("it", "en", "es", "fr", "de", "ar")
        val found = mutableSetOf<String>()
        val regex = Regex("""^([a-zA-Z]{2,3}(?:-[a-zA-Z0-9]+)?)\s+""")
        output.lines().forEach { line ->
            val trimmed = line.trim()
            val match = regex.find(trimmed)
            if (match != null) {
                val code = match.groupValues[1].lowercase()
                if (code !in listOf("language", "info", "warning", "error")) {
                    found.add(code.substringBefore("-"))
                }
            }
        }
        val ordered = defaultPriority.filter { it in found } + found.filter { it !in defaultPriority }.sorted()
        return ordered.ifEmpty { defaultPriority }
    }

    private fun exportToPublicDownloads(sourceDir: File): List<String> {
        val savedNames = mutableListOf<String>()
        val files = sourceDir.listFiles()?.filter { it.isFile } ?: return emptyList()

        for (file in files) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/FGMDownloader")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = applicationContext.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { input -> input.copyTo(out) }
                        }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        savedNames.add(file.name)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val targetDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "FGMDownloader"
                    ).apply { mkdirs() }
                    val targetFile = File(targetDir, file.name)
                    file.copyTo(targetFile, overwrite = true)
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        arrayOf(targetFile.absolutePath),
                        null,
                        null
                    )
                    savedNames.add(file.name)
                }
            } catch (e: Exception) {
                appendLog("[ERRORE SALVATAGGIO ${file.name}] ${e.message}")
            }
        }
        return savedNames
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FGMDownloader",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Stato dei download e rilevamento sottotitoli"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progress: Int = 0, indeterminate: Boolean = false): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FGMDownloader")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .build()
    }

    private fun updateNotification(text: String, progress: Int, indeterminate: Boolean = false) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIF_ID, buildNotification(text, progress, indeterminate))
    }
}
