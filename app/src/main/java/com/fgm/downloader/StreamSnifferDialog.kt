package com.fgm.downloader

import android.annotation.SuppressLint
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
import java.io.File

private const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private const val LINUX_CHROME_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StreamSnifferDialog(
    pageUrl: String,
    onStreamSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val detectedStreams = remember { mutableStateListOf<String>() }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var infoBanner by remember { mutableStateOf("Usa i tasti rapidi per accedere oppure avvia il video nella pagina:") }

    val cookieFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (text.isNotBlank()) {
                    File(context.filesDir, "manual_cookies.txt").writeText(text)
                    infoBanner = "File cookies.txt importato con successo! Premi Salva e Chiudi."
                    DownloadForegroundService.appendLog("[SESSIONE] File manual_cookies.txt importato correttamente.")
                }
            }.onFailure {
                infoBanner = "Errore lettura file: ${it.message}"
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "Browser Sessione / Sniffer",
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
                    OutlinedButton(
                        onClick = {
                            webViewRef?.apply {
                                stopLoading()
                                settings.userAgentString = LINUX_CHROME_UA
                                loadUrl("https://www.instagram.com/accounts/login/?force_classic_login")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text("Login IG", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = {
                            webViewRef?.apply {
                                stopLoading()
                                settings.userAgentString = DESKTOP_CHROME_UA
                                loadUrl("https://www.facebook.com/login/")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text("Login FB", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { cookieFilePicker.launch("text/*") },
                        modifier = Modifier.weight(1.1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text("Cookies.txt", style = MaterialTheme.typography.labelSmall)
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
                            .heightIn(max = 120.dp)
                    ) {
                        items(detectedStreams) { streamUrl ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clickable { onStreamSelected(streamUrl) }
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

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = false
                            settings.loadWithOverviewMode = false
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.userAgentString = LINUX_CHROME_UA

                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val target = request?.url?.toString().orEmpty()
                                    if (!target.startsWith("http://") && !target.startsWith("https://")) {
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    // Rimuove l'overlay scuro "Apri Instagram / esperienza tablet" che blocca i campi di login
                                    val cleanupJs = """
                                        (function() {
                                            setInterval(function() {
                                                document.querySelectorAll('div[role="dialog"], div[style*="fixed"]').forEach(function(el) {
                                                    var txt = (el.innerText || '').toLowerCase();
                                                    if (txt.includes('apri instagram') || txt.includes('open instagram') || txt.includes('esperienza completa')) {
                                                        el.remove();
                                                    }
                                                });
                                                if (document.body) {
                                                    document.body.style.overflow = 'auto';
                                                    document.body.style.pointerEvents = 'auto';
                                                }
                                            }, 400);
                                        })();
                                    """.trimIndent()
                                    view?.evaluateJavascript(cleanupJs, null)
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString() ?: return null
                                    val lower = url.lowercase()
                                    if ((lower.contains(".m3u8") || lower.contains(".mp4")) &&
                                        !lower.contains("googleads") &&
                                        !lower.contains("doubleclick")
                                    ) {
                                        post {
                                            if (!detectedStreams.contains(url)) {
                                                detectedStreams.add(0, url)
                                            }
                                        }
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }
                            }
                            webViewRef = this
                            if (pageUrl.contains("instagram.com", ignoreCase = true)) {
                                loadUrl("https://www.instagram.com/accounts/login/?force_classic_login")
                            } else {
                                loadUrl(pageUrl)
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(onClick = {
                        CookieManager.getInstance().flush()
                        onDismiss()
                    }) {
                        Text("Salva e Chiudi")
                    }
                }
            }
        }
    }
}
