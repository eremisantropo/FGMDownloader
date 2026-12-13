package com.fgm.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

class LoginActivity : ComponentActivity() {

    companion object {
        const val EXTRA_INITIAL_URL = "extra_initial_url"
        const val EXTRA_RESULT_URL = "extra_result_url"

        fun newIntent(context: Context, initialUrl: String): Intent {
            return Intent(context, LoginActivity::class.java).apply {
                putExtra(EXTRA_INITIAL_URL, initialUrl)
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startUrl = intent.getStringExtra(EXTRA_INITIAL_URL).orEmpty().ifBlank {
            "https://x.com/login"
        }

        setContent {
            MaterialTheme {
                val context = LocalContext.current
                var currentUrl by remember { mutableStateOf(startUrl) }

                fun saveCookiesAndFinish(targetUrl: String) {
                    exportCookieManagerToNetscapeFile(context, targetUrl)
                    setResult(
                        Activity.RESULT_OK,
                        Intent().putExtra(EXTRA_RESULT_URL, currentUrl)
                    )
                    finish()
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    text = "Accesso / Browser",
                                    maxLines = 1
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = { saveCookiesAndFinish(currentUrl) }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Chiudi e salva"
                                    )
                                }
                            },
                            actions = {
                                Button(
                                    onClick = { saveCookiesAndFinish(currentUrl) },
                                    modifier = Modifier.padding(end = 8.dp)
                                ) {
                                    Text("Usa Sessione")
                                }
                            }
                        )
                    }
                ) { innerPadding ->
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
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
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.userAgentString =
                                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val next = request?.url?.toString().orEmpty()
                                        if (next.startsWith("http://") || next.startsWith("https://")) {
                                            currentUrl = next
                                            return false
                                        }
                                        return true
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        if (!url.isNullOrBlank()) {
                                            currentUrl = url
                                        }
                                        CookieManager.getInstance().flush()
                                    }
                                }
                                loadUrl(startUrl)
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        super.onDestroy()
    }
}

fun exportCookieManagerToNetscapeFile(context: Context, activeUrl: String): File {
    val cm = CookieManager.getInstance()
    cm.flush()

    val domains = listOf(
        "https://x.com",
        "https://twitter.com",
        "https://www.instagram.com",
        "https://instagram.com",
        "https://www.threads.net",
        "https://threads.net",
        "https://www.facebook.com",
        "https://m.facebook.com"
    )

    val targets = (domains + activeUrl).filter { it.startsWith("http") }.distinct()
    val sb = StringBuilder()
    sb.append("# Netscape HTTP Cookie File\n")

    targets.forEach { page ->
        val host = runCatching { Uri.parse(page).host }.getOrNull().orEmpty()
        val cookieDomain = if (host.isNotBlank()) {
            if (host.startsWith(".")) host else ".$host"
        } else {
            ".x.com"
        }
        val rawHeader = cm.getCookie(page).orEmpty()
        rawHeader.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
            val idx = pair.indexOf("=")
            val name = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (name.isNotEmpty()) {
                sb.append("$cookieDomain\tTRUE\t/\tTRUE\t1893456000\t$name\t$value\n")
            }
        }
    }

    val outFile = File(context.filesDir, "session_cookies.txt")
    outFile.writeText(sb.toString())
    return outFile
}
