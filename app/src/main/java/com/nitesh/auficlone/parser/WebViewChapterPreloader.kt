package com.nitesh.auficlone.parser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Window-attached invisible WebView chapter preloader (exact Aufi architecture).
 * Attaching at real layout dimensions off-screen (alpha = 0f) ensures Android Chromium
 * runs full JS/React/Next.js/Cloudflare hydration AND computes full DOM layout for innerText.
 */
object WebViewChapterPreloader {

    suspend fun fetchRenderedChapter(
        context: Context,
        url: String,
        chapterNum: Int,
        timeoutMs: Long = 18_000L
    ): ExtractedChapter? {
        val first = fetchOnce(context, url, chapterNum, timeoutMs)
        if (first != null && first.sentences.size >= 2) return first
        return fetchOnce(context, url, chapterNum, timeoutMs)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchOnce(
        context: Context,
        url: String,
        chapterNum: Int,
        timeoutMs: Long
    ): ExtractedChapter? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val handler = Handler(Looper.getMainLooper())
                var finished = false
                var webView: WebView? = null
                val decor = (context as? Activity)?.window?.decorView as? ViewGroup

                fun complete(result: ExtractedChapter?) {
                    if (finished) return
                    finished = true
                    handler.removeCallbacksAndMessages(null)
                    try {
                        webView?.stopLoading()
                        (webView?.parent as? ViewGroup)?.removeView(webView)
                        webView?.destroy()
                    } catch (_: Throwable) {}
                    webView = null
                    if (cont.isActive) cont.resume(result)
                }

                try {
                    val wv = WebView(context).apply {
                        alpha = 0f
                        translationX = 20_000f
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        visibility = View.INVISIBLE
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    }
                    try {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                    } catch (_: Throwable) {}

                    // Attach to Activity window so Chromium executes JS & layout at 100% speed!
                    if (decor != null) {
                        decor.addView(wv, ViewGroup.LayoutParams(900, 1400))
                    }
                    webView = wv

                    var pollCount = 0
                    val maxPolls = 20 // 20 * 450ms ≈ 9s after page finish

                    fun pollExtract(loadedUrl: String) {
                        if (finished) return
                        wv.evaluateJavascript(ContentExtractor.EXTRACT_SCRIPT) { raw ->
                            if (finished) return@evaluateJavascript
                            val parsed = ContentExtractor.parseJsResult(raw, loadedUrl, chapterNum)
                            val totalChars = parsed?.sentences?.sumOf { it.length } ?: 0
                            if (parsed != null && parsed.sentences.size >= 2 && totalChars >= 120) {
                                complete(parsed)
                            } else if (pollCount < maxPolls) {
                                pollCount++
                                handler.postDelayed({ pollExtract(loadedUrl) }, 450L)
                            } else {
                                complete(parsed)
                            }
                        }
                    }

                    wv.webViewClient = object : WebViewClient() {
                        private var startedPolling = false

                        override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                            if (finished || startedPolling) return
                            startedPolling = true
                            val finalUrl = loadedUrl ?: url
                            handler.postDelayed({ pollExtract(finalUrl) }, 750L)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                complete(null)
                            }
                        }
                    }

                    cont.invokeOnCancellation {
                        handler.post { complete(null) }
                    }

                    wv.loadUrl(url)
                } catch (_: Throwable) {
                    complete(null)
                }
            }
        }
    }
}
