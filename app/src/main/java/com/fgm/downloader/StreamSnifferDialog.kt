
package com.fgm.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private const val IPHONE_SAFARI_UA =
    "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun StreamSnifferDialog(
    pageUrl: String,
    onStreamSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val detectedStreams = remember { mutableStateListOf<String>() }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var infoBanner by remember {
        mutableStateOf("Compila il login nella finestra o usa Avanzate / Browser:")
    }
    var showAdvancedBox by remember { mutableStateOf(false) }
    var igTokenInput by remember { mutableStateOf("") }

    val isIgUrl = pageUrl.contains("instagram.com", ignoreCase = true)

    // LOGIN A SCHERMO INTERO
    val fullScreenLoginLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        CookieManager.getInstance().flush()

        infoBanner = if (result.resultCode == Activity.RESULT_OK) {
            "Finestra chiusa. Sessione salvata: verifica l'accesso."
        } else {
            "Finestra di accesso chiusa. Verifica la sessione."
        }
    }

    fun openExternalBrowser(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            infoBanner = "Impossibile aprire il browser esterno: ${it.message}"
        }
    }

    val cookieFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()

                if (text.isNotBlank()) {
                    File(context.filesDir, "manual_cookies.txt").writeText(text)
                    infoBanner = "File cookies.txt salvato! Premi Salva e Chiudi."
                    DownloadForegroundService.appendLog(
                        "[SESSIONE] File manual_cookies.txt importato."
                    )
                }
            }.onFailure {
                infoBanner = "Errore lettura file: ${it.message}"
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.90f)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {

                Text(
                    text = "Accesso Account / Sniffer v11",
                    style = MaterialTheme.typography.titleMedium
                )

                Text(
                    text = infoBanner,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {

                    // LOGIN INSTAGRAM A SCHERMO INTERO
                    OutlinedButton(
                        onClick = {
                            showAdvancedBox = false
                            fullScreenLoginLauncher.launch(
                                LoginActivity.newIntent(
                                    context,
                                    "https://www.instagram.com/accounts/login/"
                                )
                            )
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp,
                            vertical = 4.dp
                        )
                    ) {
                        Text(
                            "Login IG",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }

                    // LOGIN X A SCHERMO INTERO
                    OutlinedButton(
                        onClick = {
                            showAdvancedBox = false
                            fullScreenLoginLauncher.launch(
                                LoginActivity.newIntent(
                                    context,
                                    "https://x.com/i/flow/login"
                                )
                            )
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp,
                            vertical = 4.dp
                        )
                    ) {
                        Text(
                            "Login X",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            showAdvancedBox = !showAdvancedBox
                        },
                        modifier = Modifier.weight(0.9f),
                        contentPadding = PaddingValues(
                            horizontal = 6.dp,
                            vertical = 4.dp
                        )
                    ) {
                        Text(
                            "Avanzate",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                if (showAdvancedBox) {
                    Spacer(modifier = Modifier.height(6.dp))

                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {

                            Text(
                                text = "Incolla sessionid o cookies.txt oppure importa il file:",
                                style = MaterialTheme.typography.bodySmall
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            OutlinedTextField(
                                value = igTokenInput,
                                onValueChange = { igTokenInput = it },
                                singleLine = false,
                                minLines = 2,
                                maxLines = 4,
                                textStyle = MaterialTheme.typography.bodySmall,
                                placeholder = {
                                    Text(
                                        "Incolla qui sessionid o contenuto cookies.txt...",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp, max = 110.dp)
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val raw = igTokenInput.trim()

                                        if (raw.isNotEmpty()) {
                                            val content =
                                                if (raw.contains(".instagram.com") ||
                                                    raw.contains("# Netscape")
                                                ) {
                                                    raw
                                                } else {
                                                    val cleanVal = raw
                                                        .removePrefix("sessionid=")
                                                        .trim()
                                                        .trim('"', ';')

                                                    "# Netscape HTTP Cookie File\n" +
                                                        ".instagram.com\tTRUE\t/\tTRUE\t1893456000\tsessionid\t$cleanVal\n"
                                                }

                                            File(
                                                context.filesDir,
                                                "manual_cookies.txt"
                                            ).writeText(content)

                                            infoBanner = "Sessione salvata! Premi Salva e Chiudi."
                                            showAdvancedBox = false
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(
                                        horizontal = 8.dp,
                                        vertical = 4.dp
                                    )
                                ) {
                                    Text(
                                        "Salva Token",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        cookieFilePicker.launch("text/*")
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(
                                        horizontal = 8.dp,
                                        vertical = 4.dp
                                    )
                                ) {
                                    Text(
                                        "File Cookies.txt",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        openExternalBrowser(
                                            "https://www.instagram.com/accounts/login/"
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(
                                        horizontal = 6.dp,
                                        vertical = 4.dp
                                    )
                                ) {
                                    Text(
                                        "Browser IG",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        openExternalBrowser(
                                            "https://x.com/i/flow/login"
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(
                                        horizontal = 6.dp,
                                        vertical = 4.dp
                                    )
                                ) {
                                    Text(
                                        "Browser X",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (detectedStreams.isNotEmpty()) {
                    Text(
                        text = "Flussi intercettati (${detectedStreams.size}) — tocca per scaricare:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 110.dp)
                    ) {
                        items(detectedStreams) { streamUrl ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clickable {
                                        onStreamSelected(streamUrl)
                                    }
                            ) {
                                Text(
                                    text = streamUrl,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(
                                    android.graphics.Color.parseColor("#121212")
                                )

                                isFocusable = true
                                isFocusableInTouchMode = true

                                setOnTouchListener { v, _ ->
                                    v.requestFocusFromTouch()
                                    false
                                }

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.mixedContentMode =
                                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.mediaPlaybackRequiresUserGesture = false

                                settings.userAgentString = if (isIgUrl) {
                                    IPHONE_SAFARI_UA
                                } else {
                                    DESKTOP_UA
                                }

                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance()
                                    .setAcceptThirdPartyCookies(this, true)

                                webChromeClient = WebChromeClient()

                                webViewClient = object : WebViewClient() {

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val target = request?.url?.toString().orEmpty()
                                        val lowerTarget = target.lowercase()

                                        if (!lowerTarget.startsWith("http://") &&
                                            !lowerTarget.startsWith("https://")
                                        ) {
                                            return true
                                        }

                                        if (lowerTarget.contains("instagram.com")) {
                                            view?.settings?.userAgentString =
                                                IPHONE_SAFARI_UA
                                        } else if (
                                            lowerTarget.contains("x.com") ||
                                            lowerTarget.contains("twitter.com")
                                        ) {
                                            view?.settings?.userAgentString =
                                                DESKTOP_UA
                                        }

                                        return false
                                    }

                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): WebResourceResponse? {
                                        val url = request?.url?.toString()
                                            ?: return null

                                        val lower = url.lowercase()

                                        if (
                                            (lower.contains(".m3u8") ||
                                                lower.contains(".mp4")) &&
                                            !lower.contains("googleads") &&
                                            !lower.contains("doubleclick")
                                        ) {
                                            post {
                                                if (!detectedStreams.contains(url)) {
                                                    detectedStreams.add(0, url)
                                                }
                                            }
                                        }

                                        return super.shouldInterceptRequest(
                                            view,
                                            request
                                        )
                                    }
                                }

                                webViewRef = this

                                if (pageUrl.isNotBlank()) {
                                    loadUrl(pageUrl)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(
                        onClick = {
                            CookieManager.getInstance().flush()
                            onDismiss()
                        }
                    ) {
                        Text("Salva e Chiudi")
                    }
                }
            }
        }
    }
}
