package com.mrsabin.mywaifus.harvest

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import com.mrsabin.mywaifus.sources.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import kotlin.coroutines.resume

/** Одна карточка, извлечённая со страницы. */
data class Card(
    val id: String,
    val img: String,
    val url: String,
    val title: String,
    val author: String,
)

/**
 * «Жнец»: грузит страницы сайта во WebView (челленджи защиты проходятся
 * честно, как в браузере), затем исполняет JS-экстрактор источника.
 * Все вызовы WebView — с главного потока; ожидание через suspend.
 */
object Harvester {

    private const val MAX_TIME_MS = 90_000L
    private const val POLL_MS = 400L
    private const val SETTLE_POLLS = 4   // столько опросов подряд результат не менялся = готово

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
        wv.settings.loadsImagesAutomatically = true
        return wv
    }

    /** Загрузить URL и исполнить JS, вернув строку-результат. */
    suspend fun loadAndExtract(
        context: Context,
        url: String,
        js: String,
        keepAlive: WebView? = null,
    ): String {
        val wv = keepAlive ?: newWebView(context)
        return suspendCancellableCoroutine { cont ->
            var done = false
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, finishedUrl: String) {
                    if (done) return
                    done = true
                    view.evaluateJavascript(js) { r ->
                        if (cont.isActive) cont.resume(r ?: "")
                    }
                }
            }
            wv.loadUrl(url, mapOf("Accept-Language" to "en-US,en;q=0.9"))
            cont.invokeOnCancellation { if (keepAlive == null) wv.destroy() }
        }
    }

    /**
     * Сбор ленты: после первой отрисовки ждём, пока экстрактор перестанет
     * находить новые карточки (SPA дорисовывает сетку). Максимум MAX_TIME_MS.
     */
    suspend fun harvestExplore(
        context: Context,
        source: Source,
        onCardsFound: (Int) -> Unit = {},
    ): List<Card> {
        val wv = newWebView(context)
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, finishedUrl: String) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                wv.loadUrl(source.exploreUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))
                cont.invokeOnCancellation { }
            }

            var lastJson = "[]"
            var stable = 0
            val deadline = System.currentTimeMillis() + MAX_TIME_MS
            while (System.currentTimeMillis() < deadline) {
                val json = suspendCancellableCoroutine { cont ->
                    wv.evaluateJavascript(source.exploreJs) { cont.resume(it ?: "[]") }
                }
                val count = runCatching { JSONArray(unquote(json)).length() }.getOrDefault(0)
                if (count > 0) onCardsFound(count)
                if (json == lastJson && count > 0) {
                    stable++
                    if (stable >= SETTLE_POLLS) { lastJson = json; break }
                } else {
                    stable = 0
                }
                lastJson = json
                delay(POLL_MS)
            }
            return parseCards(lastJson)
        } finally {
            wv.destroy()
        }
    }

    /** Открыть страницу поста и извлечь все его картинки. */
    suspend fun harvestPost(
        context: Context,
        source: Source,
        postUrl: String,
    ): List<String> {
        val wv = newWebView(context)
        return try {
            val raw = loadAndExtract(context, postUrl, source.postJs, keepAlive = wv)
            val arr = runCatching { JSONArray(unquote(raw)) }.getOrNull() ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                runCatching { arr.getString(i) }.getOrNull()
            }
        } finally {
            wv.destroy()
        }
    }

    private fun unquote(s: String): String =
        if (s.length >= 2 && s.first() == '"' && s.last() == '"') s.substring(1, s.length - 1) else s

    fun parseCards(json: String): List<Card> = runCatching {
        val arr = JSONArray(unquote(json))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val img = o.optString("img")
            if (id.isEmpty() || img.isEmpty()) return@mapNotNull null
            Card(id, img, o.optString("url"), o.optString("title"), o.optString("author"))
        }
    }.getOrDefault(emptyList())
}
