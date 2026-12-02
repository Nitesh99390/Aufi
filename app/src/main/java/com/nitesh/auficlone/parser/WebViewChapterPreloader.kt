package com.nitesh.auficlone.parser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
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
 * Headless hidden WebView chapter preloader (same technique as Aufi).
 * Shares CookieManager / Cloudflare clearance with the in-app browser and waits for
 * Next.js / React / WTR-LAB dynamic content to render before running ContentExtractor.EXTRACT_SCRIPT.
 */
object WebViewChapterPreloader {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchRenderedChapter(
        context: Context,
        url: String,
        chapterNum: Int,
        timeoutMs: Long = 16_000L
    ): ExtractedChapter? {
        val first = fetchOnce(context, url, chapterNum, timeoutMs)
        if (first != null && first.sentences.size >= 3) return first
        return fetchOnce(context, url, chapterNum, timeoutMs)
    }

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

                fun complete(result: ExtractedChapter?) {
                    if (finished) return
                    finished = true
                    handler.removeCallbacksAndMessages(null)
                    try {
                        webView?.stopLoading()
                        webView?.destroy()
                    } catch (_: Throwable) {}
                    webView = null
                    if (cont.isActive) cont.resume(result)
                }

                try {
                    val wv = WebView(context.applicationContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    }
                    webView = wv

                    var pollCount = 0
                    val maxPolls = 18 // 18 * 450ms ≈ 8s after page finish for SPA hydration

                    fun pollExtract(loadedUrl: String) {
                        if (finished) return
                        wv.evaluateJavascript(ContentExtractor.EXTRACT_SCRIPT) { raw ->
                            if (finished) return@evaluateJavascript
                            val parsed = ContentExtractor.parseJsResult(raw, loadedUrl, chapterNum)
                            val totalChars = parsed?.sentences?.sumOf { it.length } ?: 0
                            if (parsed != null && parsed.sentences.size >= 3 && totalChars >= 180) {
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
                            handler.postDelayed({ pollExtract(finalUrl) }, 900L)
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
