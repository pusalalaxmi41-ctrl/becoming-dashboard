package com.becoming.dashboard.ui.legacy

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.becoming.dashboard.data.migration.RawLegacySnapshot
import com.becoming.dashboard.platform.AppRuntimeGraph
import com.becoming.dashboard.platform.LegacySnapshotCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

/**
 * Isolated, read-only transitional viewer for the bundled Becoming web archive.
 * - Uses in-process WebResourceResponse asset interception instead of a mutable socket server.
 * - Blocks all general write bridges so dual-writes to WebView and Room cannot happen.
 * - Opens any external links outside the bridged WebView.
 */
class LegacyBecomingActivity : Activity() {

    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = AppRuntimeGraph.get(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FAF7F2"))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 24, 32, 24)
            setBackgroundColor(Color.parseColor("#F3EFE6"))
        }

        val title = TextView(this).apply {
            text = "Becoming Archive (Read-Only Parity View)"
            setTextColor(Color.parseColor("#1F2421"))
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(title)

        val closeBtn = Button(this).apply {
            text = "Close"
            isAllCaps = false
            setOnClickListener { finish() }
        }
        header.addView(closeBtn)
        root.addView(header)

        val wv = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
        }
        webView = wv

        // Strictly typed read-only migration bridge (saveJourney is intentionally omitted to prevent dual writes)
        val rawSnapshots = LegacySnapshotCollector.collectNativeLegacySnapshots(this)
        val primaryJson = rawSnapshots.firstOrNull()?.rawJson ?: ""

        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun getJourney(): String = primaryJson

            @JavascriptInterface
            fun reportPortSnapshot(originLabel: String?, json: String?) {
                if (!json.isNullOrBlank() && json.length > 10) {
                    graph.appScope.launch(Dispatchers.IO) {
                        graph.repository.importLegacySnapshotsIdempotent(
                            snapshots = listOf(
                                RawLegacySnapshot(
                                    sourceOrigin = "webview_recovery:${originLabel ?: "unknown"}",
                                    rawJson = json
                                )
                            ),
                            fallbackTodayKey = graph.dayTracker.todayKey.value
                        )
                    }
                }
            }
        }, "AllianceShield")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host?.lowercase().orEmpty()
                if (host != "127.0.0.1" && host != "localhost" && host != "becoming.local") {
                    // Open external links outside the bridged WebView
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (uri.host != "becoming.local") return null
                val rawPath = uri.path?.trimStart('/').orEmpty().ifEmpty { "index.html" }
                val assetPath = "becoming/$rawPath"
                return try {
                    val bytes = assets.open(assetPath).use { it.readBytes() }
                    WebResourceResponse(
                        mimeTypeFor(assetPath),
                        "UTF-8",
                        ByteArrayInputStream(bytes)
                    )
                } catch (_: Exception) {
                    try {
                        val fallback = assets.open("becoming/index.html").use { it.readBytes() }
                        WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(fallback))
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }

        wv.loadUrl("https://becoming.local/index.html")
        root.addView(wv)
        setContentView(root)
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    private fun mimeTypeFor(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".html") -> "text/html"
            lower.endsWith(".js") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".ttf") -> "font/ttf"
            lower.endsWith(".ico") -> "image/x-icon"
            else -> "application/octet-stream"
        }
    }
}
