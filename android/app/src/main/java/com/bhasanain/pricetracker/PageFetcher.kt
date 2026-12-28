package com.bhasanain.pricetracker

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * Loads Amazon.sa pages in a hidden browser (WebView), the same engine Chrome uses,
 * keeps its cookies between runs, and reads the price out of the page text.
 */
class PageFetcher(private val ctx: Context) {
    private var web: WebView? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun create(): WebView {
        val wv = WebView(ctx.applicationContext)
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.blockNetworkImage = true // saves data; the price is text
        s.userAgentString = DESKTOP_UA
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        CookieManager.getInstance().setAcceptCookie(true)
        return wv
    }

    suspend fun fetch(url: String): FetchResult = withContext(Dispatchers.Main) {
        val wv = web ?: create().also { web = it }
        suspendCancellableCoroutine<FetchResult> { cont ->
            var done = false
            var extractTask: Runnable? = null
            var extractTries = 0

            fun finish(r: FetchResult) {
                if (done) return
                done = true
                handler.removeCallbacksAndMessages(null)
                try {
                    wv.stopLoading()
                } catch (e: Exception) {
                    // ignore
                }
                if (cont.isActive) cont.resume(r)
            }

            fun extract() {
                wv.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { raw ->
                    if (done) return@evaluateJavascript
                    val html = decode(raw)
                    if (html.isEmpty()) {
                        finish(FetchResult(null, null, "empty"))
                        return@evaluateJavascript
                    }
                    val r = Logic.extract(html)
                    if ((r.status == "no_price" || r.status == "unavailable") && extractTries < 2) {
                        // page may still be drawing the price: look again shortly
                        extractTries++
                        val again = Runnable { extract() }
                        extractTask = again
                        handler.postDelayed(again, 3500)
                    } else {
                        finish(r)
                    }
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                    extractTask?.let { handler.removeCallbacks(it) }
                }

                override fun onPageFinished(view: WebView?, u: String?) {
                    if (done || u == null || u.startsWith("about:")) return
                    extractTask?.let { handler.removeCallbacks(it) }
                    val task = Runnable { extract() }
                    extractTask = task
                    handler.postDelayed(task, 3000)
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        finish(FetchResult(null, null, "error_${error?.errorCode ?: 0}"))
                    }
                }

                override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                    if (request?.isForMainFrame == true) {
                        val code = errorResponse?.statusCode ?: 0
                        if (code == 503) return // Amazon's robot-check page; let the page text decide
                        if (code >= 400) finish(FetchResult(null, null, "http_$code"))
                    }
                }
            }

            handler.postDelayed({ finish(FetchResult(null, null, "timeout")) }, 60_000)
            cont.invokeOnCancellation {
                handler.removeCallbacksAndMessages(null)
                wv.stopLoading()
            }
            wv.loadUrl(url)
        }
    }

    suspend fun close() = withContext(Dispatchers.Main) {
        try {
            CookieManager.getInstance().flush()
            web?.destroy()
        } catch (e: Exception) {
            // ignore
        }
        web = null
    }

    private fun decode(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return try {
            JSONTokener(raw).nextValue() as? String ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
