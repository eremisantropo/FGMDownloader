package com.fgm.downloader

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun cleanUrl(raw: String): String {
    val trimmed = raw.trim()
    val extracted = Regex("""https?://\S+""").find(trimmed)?.value ?: trimmed
    return extracted.trimEnd('.', ',', ';', ')', ']')
}

class MainActivity : ComponentActivity() {

    private var sharedUrlState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractSharedUrl(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    FGMDownloaderScreen(initialUrl = sharedUrlState.value)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractSharedUrl(intent)
    }

    private fun extractSharedUrl(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            sharedUrlState.value = cleanUrl(sharedText)
        }
    }
}

private fun triggerYtDlpUpdate(
    scope: CoroutineScope,
    context: Context,
    isRunning: Boolean,
    isUpdatingEngine: Boolean,
    setUpdating: (Boolean) -> Unit
) {
    if (isUpdatingEngine || isRunning) return
    scope.launch {
        setUpdating(true)
        DownloadForegroundService.appendLog("[UPDATE] Aggiornamento yt-dlp in corso...")
        withContext(Dispatchers.IO) {
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(
                    context,
                    YoutubeDL.UpdateChannel._NIGHTLY
                )
                DownloadForegroundService.appendLog("[UPDATE] Risultato: $status")
            } catch (e: Exception) {
                DownloadForegroundService.appendLog("[UPDATE ERRORE] ${e.message}")
            }
        }
        setUpdating(false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FGMDownloaderScreen(initialUrl: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by DownloadForegroundService.uiState.collectAsState()

    var urlText by remember(initialUrl) { mutableStateOf(initialUrl) }
    var selectedSubLang by remember { mutableStateOf("it") }
    var embedSubs by remember { mutableStateOf(true) }
    var subMenuExpanded by remember { mutableStateOf(false) }
    var showSnifferDialog by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showAccounts by remember { mutableStateOf(false) }
    var isUpdatingEngine by remember { mutableStateOf(false) }

    var previewPage by remember { mutableStateOf<String?>(null) }
    previewPage?.let { page ->
        PhotoSelectionDialog(page, onDismiss = { previewPage = null })
    }
    val logListState = rememberLazyListState()

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (!FGMApp.isEngineReady) {
            DownloadForegroundService.appendLog("[ERRORE MOTORE] ${FGMApp.initError}")
        } else {
            DownloadForegroundService.appendLog("FGMDownloader v15 Android pronto. Destinazione: Download/FGMDownloader")
            triggerYtDlpUpdate(
                scope = scope,
                context = context,
                isRunning = uiState.isRunning,
                isUpdatingEngine = isUpdatingEngine,
                setUpdating = { isUpdatingEngine = it }
            )
        }
    }

    LaunchedEffect(uiState.logs.size) {
        if (uiState.logs.isNotEmpty()) {
            logListState.animateScrollToItem(uiState.logs.lastIndex)
        }
    }

    if (showSnifferDialog && urlText.isNotBlank()) {
        StreamSnifferDialog(
            pageUrl = cleanUrl(urlText),
            onStreamSelected = { interceptedUrl ->
                urlText = interceptedUrl
                showSnifferDialog = false
                DownloadForegroundService.appendLog("[SNIFFER] Selezionato stream: $interceptedUrl")
            },
            onDismiss = { showSnifferDialog = false }
        )
    }

    if (showAccounts) {
        AlertDialog(
            onDismissRequest = { showAccounts = false },
            title = { Text("Accesso account") },
            text = {
                Column {
                    listOf("Instagram" to "https://www.instagram.com/accounts/login/", "X" to "https://x.com/i/flow/login", "Facebook" to "https://www.facebook.com/login/", "Threads" to "https://www.threads.net/login").forEach { (name, url) ->
                        TextButton(onClick = {
                            showAccounts = false
                            context.startActivity(LoginActivity.newIntent(context, url))
                        }) { Text(name) }
                    }
                    Text("L'accesso dipende dal supporto del sito al browser integrato.")
                }
            },
            confirmButton = { TextButton(onClick = { showAccounts = false }) { Text("Chiudi") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("FGMDownloader v15") },
                actions = {
                    IconButton(
                        enabled = !isUpdatingEngine && !uiState.isRunning,
                        onClick = {
                            triggerYtDlpUpdate(
                                scope = scope,
                                context = context,
                                isRunning = uiState.isRunning,
                                isUpdatingEngine = isUpdatingEngine,
                                setUpdating = { isUpdatingEngine = it }
                            )
                        }
                    ) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = "Aggiorna yt-dlp")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .padding(14.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = urlText,
                onValueChange = { urlText = it },
                label = { Text("Link video, carosello o pagina") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    Row {
                        if (urlText.isNotEmpty()) {
                            IconButton(onClick = { urlText = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Pulisci")
                            }
                        }
                        IconButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!clipText.isNullOrBlank()) {
                                urlText = cleanUrl(clipText)
                            }
                        }) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Incolla")
                        }
                    }
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showAccounts = true }) { Text("Account") }
                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Text(if (showAdvanced) "Nascondi avanzate" else "Avanzate")
                }
            }
            if (showAdvanced) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = urlText.isNotBlank() && !uiState.isRunning,
                    onClick = {
                        val cleaned = cleanUrl(urlText)
                        urlText = cleaned
                        val intent = Intent(context, DownloadForegroundService::class.java).apply {
                            action = DownloadForegroundService.ACTION_SCAN_SUBS
                            putExtra(DownloadForegroundService.EXTRA_URL, cleaned)
                        }
                        ContextCompat.startForegroundService(context, intent)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Rileva Sottotitoli")
                }

                ExposedDropdownMenuBox(
                    expanded = subMenuExpanded,
                    onExpandedChange = { subMenuExpanded = !subMenuExpanded },
                    modifier = Modifier.width(135.dp)
                ) {
                    OutlinedTextField(
                        value = selectedSubLang,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Lingua") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = subMenuExpanded) },
                        modifier = Modifier.menuAnchor()
                    )
                    ExposedDropdownMenu(
                        expanded = subMenuExpanded,
                        onDismissRequest = { subMenuExpanded = false }
                    ) {
                        uiState.detectedSubs.forEach { lang ->
                            DropdownMenuItem(
                                text = { Text(lang) },
                                onClick = {
                                    selectedSubLang = lang
                                    subMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = embedSubs,
                        onCheckedChange = { embedSubs = it },
                        enabled = selectedSubLang != "NESSUNO"
                    )
                    Text("Incorpora .srt nel video", style = MaterialTheme.typography.bodySmall)
                }

                TextButton(
                    enabled = urlText.isNotBlank() && !uiState.isRunning,
                    onClick = {
                        urlText = cleanUrl(urlText)
                        showSnifferDialog = true
                    }
                ) {
                    Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sniffer")
                }
            }

            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = urlText.isNotBlank() && !uiState.isRunning,
                    onClick = {
                        val cleaned = cleanUrl(urlText)
                        urlText = cleaned
                        val intent = Intent(context, DownloadForegroundService::class.java).apply {
                            action = DownloadForegroundService.ACTION_START_DOWNLOAD
                            putExtra(DownloadForegroundService.EXTRA_URL, cleaned)
                            putExtra(DownloadForegroundService.EXTRA_SUB_LANG, selectedSubLang)
                            putExtra(DownloadForegroundService.EXTRA_EMBED_SUBS, embedSubs)
                        }
                        ContextCompat.startForegroundService(context, intent)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Scarica Video")
                }

                OutlinedButton(
                    enabled = urlText.isNotBlank() && !uiState.isRunning,
                    onClick = {
                        val cleaned = cleanUrl(urlText)
                        urlText = cleaned
                        previewPage = cleaned
                    }
                ) {
                    Icon(Icons.Default.Collections, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Analizza contenuto")
                }

                if (uiState.isRunning) {
                    FilledTonalButton(
                        onClick = {
                            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                                action = DownloadForegroundService.ACTION_CANCEL
                            }
                            context.startService(intent)
                        }
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Stop")
                    }
                }
            }

            Text(
                text = uiState.statusText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            if (uiState.isRunning && uiState.progress <= 0f) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { uiState.progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Log esecuzione:", style = MaterialTheme.typography.labelMedium)
                Row {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val allLogs = uiState.logs.joinToString("\n")
                        clipboard.setPrimaryClip(ClipData.newPlainText("FGMDownloader Logs", allLogs))
                    }) {
                        Text("Copia Log", fontSize = 12.sp)
                    }
                    TextButton(onClick = { DownloadForegroundService.clearLogs() }) {
                        Text("Pulisci", fontSize = 12.sp)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF101214), shape = MaterialTheme.shapes.small)
                    .padding(8.dp)
            ) {
                LazyColumn(state = logListState, modifier = Modifier.fillMaxSize()) {
                    items(uiState.logs) { logLine ->
                        Text(
                            text = logLine,
                            color = Color(0xFFD0D7DE),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun PhotoSelectionDialog(page: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var urls by remember(page) { mutableStateOf<List<DownloadServiceHelpers.PostMedia>>(emptyList()) }
    var selected by remember(page) { mutableStateOf<Set<DownloadServiceHelpers.PostMedia>>(emptySet()) }
    var loading by remember(page) { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(page) {
        try {
            urls = withContext(Dispatchers.IO) {
                DownloadServiceHelpers.analyzePostMedia(page)
            }
            selected = urls.toSet()
            if (urls.isEmpty()) message = "Nessun contenuto rilevato nel post."
        } catch (e: Exception) {
            message = "Analisi non riuscita: " + (e.message ?: "errore")
        } finally { loading = false }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Contenuti del post") },
        text = {
            Column {
                if (loading || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message)
                if (urls.isNotEmpty()) {
                    TextButton(onClick = { selected = if (selected.size == urls.size) emptySet() else urls.toSet() }, enabled = !saving) {
                        Text(if (selected.size == urls.size) "Deseleziona tutte" else "Seleziona tutte")
                    }
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(urls) { url ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = url in selected, enabled = !saving, onCheckedChange = {
                                    selected = if (it) selected + url else selected - url
                                })
                                PhotoThumbnail(url.preview, page)
                                Text((if (url.isVideo) "Video " else "Foto ") + (urls.indexOf(url) + 1), Modifier.padding(8.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !loading && !saving && selected.isNotEmpty(), onClick = {
                val chosen = urls.filter { it in selected }
                saving = true
                scope.launch {
                    try {
                        val count = withContext(Dispatchers.IO) {
                            val dir = java.io.File(context.cacheDir, "fgm_selected_" + System.nanoTime()).apply { mkdirs() }
                            try {
                                chosen.forEachIndexed { index, url ->
                                    if (url.isVideo) DownloadServiceHelpers.downloadPostVideo(url.url, dir, index + 1, page)
                                    else DownloadServiceHelpers.downloadSingleImage(url.url, dir, index + 1, page, "")
                                }
                                DownloadServiceHelpers.exportToPublicDownloads(context, dir).size
                            } finally { dir.deleteRecursively() }
                        }
                        message = "Salvate $count di ${chosen.size} file in Download/FGMDownloader"
                        DownloadForegroundService.appendLog(message)
                    } catch (e: Exception) {
                        message = "Errore salvataggio: " + (e.message ?: "errore")
                    } finally { saving = false }
                }
            }) { Text("Scarica (${selected.size})") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Chiudi") } }
    )
}

@Composable
private fun PhotoThumbnail(url: String, page: String) {
    var bitmap by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 10000
                    conn.readTimeout = 10000
                    conn.setRequestProperty("User-Agent", DownloadServiceHelpers.MOBILE_USER_AGENT)
                    conn.setRequestProperty("Referer", page)
                    conn.inputStream.use {
                        android.graphics.BitmapFactory.decodeStream(it, null,
                            android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })
                    }
                } finally { conn.disconnect() }
            }.getOrNull()
        }
    }
    val image = bitmap
    if (image != null) {
        androidx.compose.foundation.Image(bitmap = image.asImageBitmap(), contentDescription = "Anteprima foto",
            modifier = Modifier.size(88.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    } else {
        Icon(Icons.Default.Collections, contentDescription = "Anteprima non disponibile", modifier = Modifier.size(88.dp))
    }
}
