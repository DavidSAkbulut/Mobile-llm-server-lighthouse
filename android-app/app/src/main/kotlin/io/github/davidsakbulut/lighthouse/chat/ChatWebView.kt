package io.github.davidsakbulut.lighthouse.chat

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.graphics.Bitmap
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * The WebGUI chat, shown inside the app. It talks to this phone's own server over 127.0.0.1.
 * Kept by the activity so a conversation survives switching tabs.
 */
@SuppressLint("SetJavaScriptEnabled")
class ChatWebView(
    context: Context,
    background: Int,
    private val apiKey: () -> String?,
    private val storage: ChatStorage,
    private val pickFiles: (WebChromeClient.FileChooserParams, ValueCallback<Array<Uri>>) -> Boolean,
) {
    val view: WebView = WebView(context).apply {
        // Without this the page is laid out at its content height (0), so 100%-high layouts collapse.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(background)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true // chats are kept in localStorage
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // The page reads the key from here, so the in-app chat never asks for it.
        addJavascriptInterface(Bridge(), "LighthouseApp")
        webViewClient = LocalOnlyClient()
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean = pickFiles(params, callback)
        }
    }

    private var loadedUrl: String? = null

    /** Tries left to load the page while the server is (re)opening its port. */
    private var retriesLeft = 0

    /** Origin of the server's page ("http://127.0.0.1:8080"); the only one trusted with the key. */
    @Volatile private var allowedOrigin: String? = null

    /** Origin of the page currently in the main frame, as last reported by the WebView. */
    @Volatile private var pageOrigin: String? = null

    /** Loads [url] unless it is already showing (a new port means a new address). */
    fun show(url: String) {
        if (url != loadedUrl) {
            loadedUrl = url
            allowedOrigin = originOf(Uri.parse(url))
            retriesLeft = MAX_RETRIES
            view.loadUrl(url)
        }
    }

    private fun trusted(): Boolean {
        val allowed = allowedOrigin
        return allowed != null && pageOrigin == allowed
    }

    /** Frees the WebView; call once when the activity is finishing. */
    fun destroy() {
        view.destroy()
    }

    /** Steps back inside the chat; false when there is nothing to go back to. */
    fun goBack(): Boolean = view.canGoBack().also { if (it) view.goBack() }

    private inner class Bridge {
        /** The key, but only for this app's own server page (not another port or origin). */
        @JavascriptInterface
        fun apiKey(): String = if (trusted()) this@ChatWebView.apiKey().orEmpty() else ""

        /** Saved chat data that survives a port change (see [ChatStorage]); null when absent. */
        @JavascriptInterface
        fun storageGet(key: String): String? = if (trusted()) storage.get(key) else null

        @JavascriptInterface
        fun storageSet(key: String, value: String): Boolean = trusted() && storage.set(key, value)

        @JavascriptInterface
        fun storageRemove(key: String) {
            if (trusted()) storage.remove(key)
        }
    }

    /** Only the phone's own server page opens inside; everything else opens in the browser. */
    private inner class LocalOnlyClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (originOf(uri) == allowedOrigin) return false
            try {
                view.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                // No app for this link, or a scheme Android refuses to hand out: ignore the tap.
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            pageOrigin = url?.let { originOf(Uri.parse(it)) }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val url = loadedUrl
            if (url != null && retriesLeft > 0) {
                // The server may still be opening the new port: try again shortly.
                retriesLeft--
                view.postDelayed({ if (loadedUrl == url) view.loadUrl(url) }, RETRY_DELAY_MS)
            } else {
                // Give up for now; load again the next time the chat is shown.
                loadedUrl = null
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            // Back must not lead to the page of a port that is closed now.
            if (url != null && originOf(Uri.parse(url)) == allowedOrigin) view.clearHistory()
        }
    }

    companion object {
        const val LOCAL_HOST = "127.0.0.1"
        fun urlFor(port: Int) = "http://$LOCAL_HOST:$port/"

        private const val MAX_RETRIES = 10
        private const val RETRY_DELAY_MS = 1_000L

        private fun originOf(uri: Uri): String? =
            if (uri.scheme == null || uri.host == null) null else "${uri.scheme}://${uri.host}:${uri.port}"
    }
}
