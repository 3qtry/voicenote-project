package com.example.voicenote.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.gson.Gson
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale

private const val VIRTUAL_HOST = "voicenote.local"
private const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
private const val INDEX_URL = "$VIRTUAL_ORIGIN/assets/markdown_preview/index.html"

private data class PhotoPreviewPayload(
    val url: String,
    val fileName: String,
    val label: String
)

private data class MarkdownRenderPayload(
    val noteId: String,
    val markdown: String,
    val photos: List<PhotoPreviewPayload>,
    val isStreaming: Boolean,
    val placeholderText: String
)

private class WebViewBridgeState {
    var isPageReady: Boolean = false
    var lastNoteId: String? = null
    var lastDispatched: MarkdownRenderPayload? = null
    var pendingPayload: MarkdownRenderPayload? = null
}

/**
 * Офлайн-превью Markdown-конспекта в WebView с поддержкой KaTeX (LaTeX-формулы),
 * таблиц, блоков кода, изображений/прикреплённых фото и умной автопрокрутки при стриминге.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SummaryMarkdownWebView(
    noteId: String,
    markdown: String,
    attachedPhotoPaths: List<String>,
    isStreaming: Boolean,
    placeholderText: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val gson = remember { Gson() }
    val bridge = remember { WebViewBridgeState() }

    val photoPayloads = remember(appContext, attachedPhotoPaths) {
        buildPhotoPayloads(appContext, attachedPhotoPaths)
    }

    val payload = remember(noteId, markdown, photoPayloads, isStreaming, placeholderText) {
        MarkdownRenderPayload(
            noteId = noteId,
            markdown = markdown,
            photos = photoPayloads,
            isStreaming = isStreaming,
            placeholderText = placeholderText
        )
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (isStreaming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.45f),
        modifier = modifier
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewCtx ->
                WebView(viewCtx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(AndroidColor.TRANSPARENT)
                    overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
                    isVerticalScrollBarEnabled = true
                    isHorizontalScrollBarEnabled = false

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        builtInZoomControls = false
                        displayZoomControls = false
                        setSupportZoom(false)
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        textZoom = 100
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val uri = request?.url ?: return blockedResponse()
                            return interceptOfflineRequest(appContext, uri)
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val uri = request?.url ?: return true
                            if (uri.host == VIRTUAL_HOST) return false
                            val scheme = uri.scheme?.lowercase(Locale.ROOT)
                            if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    viewCtx.startActivity(intent)
                                }
                            }
                            return true
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (url?.startsWith(INDEX_URL) == true && view != null) {
                                bridge.isPageReady = true
                                val pending = bridge.pendingPayload
                                if (pending != null) {
                                    bridge.pendingPayload = null
                                    dispatchToWebView(view, bridge, gson, pending)
                                }
                            }
                        }
                    }

                    loadUrl(INDEX_URL)
                }
            },
            update = { webView ->
                if (bridge.isPageReady) {
                    dispatchToWebView(webView, bridge, gson, payload)
                } else {
                    bridge.pendingPayload = payload
                }
            },
            onRelease = { webView ->
                bridge.isPageReady = false
                bridge.lastDispatched = null
                bridge.pendingPayload = null
                bridge.lastNoteId = null
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.removeAllViews()
                    webView.destroy()
                }
            }
        )
    }
}

private fun dispatchToWebView(
    webView: WebView,
    bridge: WebViewBridgeState,
    gson: Gson,
    payload: MarkdownRenderPayload
) {
    if (bridge.lastDispatched == payload) return
    val resetScroll = bridge.lastNoteId != payload.noteId
    bridge.lastDispatched = payload
    bridge.lastNoteId = payload.noteId

    val mdJson = safeJsJson(gson.toJson(payload.markdown))
    val photosJson = safeJsJson(gson.toJson(payload.photos))
    val placeholderJson = safeJsJson(gson.toJson(payload.placeholderText))

    val js = "window.updateSummary && window.updateSummary($mdJson, $photosJson, ${payload.isStreaming}, $placeholderJson, $resetScroll);"
    webView.evaluateJavascript(js, null)
}

private fun safeJsJson(rawJson: String): String {
    return rawJson
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")
}

private fun buildPhotoPayloads(
    appContext: Context,
    photoPaths: List<String>
): List<PhotoPreviewPayload> {
    if (photoPaths.isEmpty()) return emptyList()
    val photosRoot = runCatching { File(appContext.filesDir, "photos").canonicalFile }.getOrNull()
        ?: return emptyList()
    val rootPrefix = photosRoot.path + File.separator

    return photoPaths.mapIndexedNotNull { index, rawPath ->
        val file = runCatching { File(rawPath).canonicalFile }.getOrNull() ?: return@mapIndexedNotNull null
        if (!file.exists() || !file.isFile) return@mapIndexedNotNull null
        if (!file.path.startsWith(rootPrefix)) return@mapIndexedNotNull null

        val relPath = file.path.removePrefix(rootPrefix)
            .split(File.separatorChar)
            .joinToString("/") { Uri.encode(it) }

        PhotoPreviewPayload(
            url = "$VIRTUAL_ORIGIN/photos/$relPath",
            fileName = file.name,
            label = "Фото ${index + 1}"
        )
    }
}

private fun interceptOfflineRequest(appContext: Context, uri: Uri): WebResourceResponse {
    if (uri.scheme != "https" || uri.host != VIRTUAL_HOST) {
        return blockedResponse()
    }
    val rawPath = uri.path ?: return notFoundResponse()
    if (rawPath.contains("..") || rawPath.contains('\\')) {
        return blockedResponse()
    }

    return when {
        rawPath.startsWith("/assets/") -> {
            val assetRelPath = rawPath.removePrefix("/assets/")
            if (assetRelPath.isBlank()) return notFoundResponse()
            runCatching {
                val stream = appContext.assets.open(assetRelPath)
                val (mime, encoding) = mimeAndEncodingFor(assetRelPath)
                WebResourceResponse(
                    mime,
                    encoding,
                    200,
                    "OK",
                    mapOf("Access-Control-Allow-Origin" to VIRTUAL_ORIGIN),
                    stream
                )
            }.getOrElse { notFoundResponse() }
        }

        rawPath.startsWith("/photos/") -> {
            val relPath = rawPath.removePrefix("/photos/")
            if (relPath.isBlank()) return notFoundResponse()
            runCatching {
                val photosRoot = File(appContext.filesDir, "photos").canonicalFile
                val targetFile = File(photosRoot, relPath).canonicalFile
                val rootPrefix = photosRoot.path + File.separator
                if (!targetFile.path.startsWith(rootPrefix) || !targetFile.isFile) {
                    return blockedResponse()
                }
                val (mime, encoding) = mimeAndEncodingFor(targetFile.name)
                WebResourceResponse(
                    mime,
                    encoding,
                    200,
                    "OK",
                    mapOf("Access-Control-Allow-Origin" to VIRTUAL_ORIGIN),
                    FileInputStream(targetFile)
                )
            }.getOrElse { notFoundResponse() }
        }

        else -> notFoundResponse()
    }
}

private fun mimeAndEncodingFor(path: String): Pair<String, String?> {
    return when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "html", "htm" -> "text/html" to "UTF-8"
        "js" -> "application/javascript" to "UTF-8"
        "css" -> "text/css" to "UTF-8"
        "woff2" -> "font/woff2" to null
        "woff" -> "font/woff" to null
        "ttf" -> "font/ttf" to null
        "svg" -> "image/svg+xml" to "UTF-8"
        "png" -> "image/png" to null
        "jpg", "jpeg" -> "image/jpeg" to null
        "webp" -> "image/webp" to null
        else -> "application/octet-stream" to null
    }
}

private fun notFoundResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    404,
    "Not Found",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0))
)

private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Forbidden",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0))
)
