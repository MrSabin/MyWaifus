package com.mrsabin.mywaifus.harvest

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.mrsabin.mywaifus.sources.Source
import com.mrsabin.mywaifus.sources.SourceApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.Instant
import kotlin.coroutines.resume

/** Один пост из API ленты: все картинки, дата, название, автор. */
data class ApiPost(
    val id: String,            // uuid
    val slug: String,          // короткий id поста (в URL /post/<slug>)
    val title: String,
    val createdAtMs: Long,
    val author: String,
    val images: List<String>,  // полноразмерные URL (cdn.betterwaifu.com)
    val imageCount: Int,
) {
    val complete: Boolean get() = images.size >= imageCount && imageCount > 0
}

/** Результат сбора ленты через API. */
data class ApiResult(
    val posts: List<ApiPost>,
    val pagesFetched: Int,
    val stoppedBy: String,     // "boundary" | "cursor_end" | "limit" | "deadline" | "error"
    val error: String? = null,
    val usedFallback: Boolean = false,
)

/** Одна DOM-карточка (запасной путь). */
data class Card(
    val id: String,
    val img: String,
    val url: String,
    val title: String,
    val author: String,
    val ageMin: Int? = null,
)

/** Результат разбора страницы поста (запасной путь). */
data class PostContent(
    val images: List<String>,
    val ageMin: Int?,
)

/**
 * Сборщик. Основной путь — JSON-API сайта из контекста WebView
 * (сессия уже прошла Vercel-челлендж, cookies на месте).
 * Запасной путь — скрейпинг DOM.
 */
object Harvester {

    private const val PAGE_TIMEOUT_MS = 45_000L
    private const val MAX_EXPLORE_MS = 240_000L
    private const val API_PAGE_MS = 15_000L
    private const val POLL_MS = 300L
    private const val AIBOORU_LIMIT = 20
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/126.0.0.0 Mobile Safari/537.36"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.layout(0, 0, 1080, 1920)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.loadsImagesAutomatically = false   // DOM не нужен, экономим трафик
        wv.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
        wv.webChromeClient = WebChromeClient()
        return wv
    }

    private suspend fun evalJs(wv: WebView, js: String): String =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(js) { r -> cont.resume(r ?: "null") }
        }

    /** Разворачивание JSON-строки, которую вернул evaluateJavascript ("…\"…\"…"). */
    private fun unquote(s: String): String = runCatching {
        if (s.length >= 2 && s.first() == '"' && s.last() == '"')
            JSONTokener(s).nextValue() as? String ?: s
        else s
    }.getOrDefault(s)

    /** Публичная обёртка распаковки для отчёта. */
    fun unquoteForDebug(s: String): String = unquote(s)

    private val gateJs = """
        (function(){
          var els=[...document.querySelectorAll('a,button')];
          for (var i=0;i<els.length;i++){
            if ((els[i].textContent||'').trim().toLowerCase()==='yes'){ els[i].click(); return 'clicked'; }
          }
          return 'none';
        })()
    """.trimIndent()

    /** Инжект при старте страницы: возрастной гейт + API-функция. */
    private val injectJs = """
        (function(){
          window.__bwApiFetch = function(cursor){
            var base = 'https://betterwaifu.com/api/posts/explore?sortBy=newest&timePeriod=all&take=20&mediaType=img';
            var url = cursor ? base + '&cursor=' + encodeURIComponent(cursor) : base;
            return fetch(url, {headers: {'Accept': 'application/json'}})
              .then(function(r){ return r.text().then(function(t){ return {ok: r.status === 200, status: r.status, body: t}; }); })
              .then(function(x){ window.__bwApiResult = x; })
              .catch(function(e){ window.__bwApiResult = {ok: false, err: String(e && e.message || e)}; });
          };
          window.__bwPostFetch = function(slug){
            var url = 'https://betterwaifu.com/api/posts/' + encodeURIComponent(slug);
            return fetch(url, {headers: {'Accept': 'application/json'}})
              .then(function(r){ return r.text().then(function(t){ return {ok: r.status === 200, status: r.status, body: t}; }); })
              .then(function(x){ window.__bwApiResult = x; })
              .catch(function(e){ window.__bwApiResult = {ok: false, err: String(e && e.message || e)}; });
          };
        })()
    """.trimIndent()

    // ── Основной путь: API ────────────────────────────────────────────────

    suspend fun harvestExploreApi(
        context: Context,
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult {
        if (source.api == SourceApi.AIBOORU) {
            return harvestExploreAibooru(source, knownPostKeys, maxPosts, onProgress, log)
        }
        val wv = openSession(context, source.exploreUrl)
        return try {
            // постранично читаем API до границы снапшота
            val posts = mutableListOf<ApiPost>()
            var cursor: String? = null
            var pages = 0
            var stoppedBy = "cursor_end"
            var error: String? = null
            val deadline = System.currentTimeMillis() + MAX_EXPLORE_MS

            while (System.currentTimeMillis() < deadline && posts.size < maxPosts) {
                pages++
                val body = fetchApiPage(wv, cursor)
                if (body == null) {
                    stoppedBy = "error"
                    error = "API-страница не ответила"
                    break
                }
                val parsed = parseApiPage(body, source)
                if (parsed == null) {
                    stoppedBy = "error"
                    error = "Не удалось разобрать ответ API"
                    break
                }
                posts.addAll(parsed.posts.filter { p -> posts.none { it.slug == p.slug } })
                onProgress(posts.size)
                log("page=$pages got=${parsed.posts.size} total=${posts.size} cursor=${parsed.nextCursor != null}")

                // граница снапшота: известный пост — старьё дальше не трогаем
                val hit = parsed.posts.indexOfFirst {
                    "${source.id}:${it.slug}" in knownPostKeys || "${source.id}:${it.id}" in knownPostKeys
                }
                if (hit >= 0) {
                    val keep = posts.size - parsed.posts.size + hit // всё новее известного
                    while (posts.size > keep) posts.removeAt(posts.size - 1)
                    stoppedBy = "boundary"
                    break
                }
                cursor = parsed.nextCursor
                if (cursor == null) { stoppedBy = "cursor_end"; break }
            }
            android.util.Log.i("MyWaifus", "api: posts=${posts.size} pages=$pages stopped=$stoppedBy")
            return ApiResult(posts, pages, stoppedBy, error)
        } finally {
            wv.destroy()
        }
    }

    /** AIBooru (Danbooru-API): /posts.json?limit=20&page=N, напрямую через OkHttp. */
    private suspend fun harvestExploreAibooru(
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit,
    ): ApiResult {
        val origin = source.exploreUrl.substringBefore("/posts")
        val posts = mutableListOf<ApiPost>()
        var page = 1
        var pages = 0
        var stoppedBy = "cursor_end"
        var error: String? = null
        val deadline = System.currentTimeMillis() + MAX_EXPLORE_MS

        while (System.currentTimeMillis() < deadline && posts.size < maxPosts) {
            val url = "$origin/posts.json?limit=$AIBOORU_LIMIT&page=$page"
            val body = httpGet(url)
            pages++
            if (body == null) {
                stoppedBy = "error"
                error = "API-страница не ответила (page=$page)"
                break
            }
            val parsed = parseAibooruPage(body)
            if (parsed == null) {
                stoppedBy = "error"
                error = "Не удалось разобрать ответ API"
                break
            }
            val fresh = parsed.filter { p -> posts.none { it.slug == p.slug } }
            val hit = fresh.indexOfFirst { "${source.id}:${it.slug}" in knownPostKeys }
            if (hit >= 0) {
                posts.addAll(fresh.take(hit))
                stoppedBy = "boundary"
                onProgress(posts.size)
                log("page=$pages got=${fresh.size} total=${posts.size} boundary")
                break
            }
            posts.addAll(fresh)
            onProgress(posts.size)
            log("page=$pages got=${fresh.size} total=${posts.size}")
            if (parsed.size < AIBOORU_LIMIT) { stoppedBy = "cursor_end"; break }
            page++
        }
        android.util.Log.i("MyWaifus", "aibooru api: posts=${posts.size} pages=$pages stopped=$stoppedBy")
        return ApiResult(posts, pages, stoppedBy, error)
    }

    private suspend fun httpGet(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("User-Agent", UA)
                .build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        }.getOrNull()
    }

    private fun prettyTags(s: String?, max: Int): String =
        (s ?: "").split(' ').filter { it.isNotBlank() }.take(max)
            .joinToString(", ") { it.replace('_', ' ') }

    private fun parseAibooruPost(o: JSONObject): ApiPost {
        val id = o.opt("id")?.toString() ?: ""
        val url = o.optString("file_url").ifEmpty { o.optString("large_file_url") }
        val artist = prettyTags(o.optString("tag_string_artist"), 2)
        val chars = prettyTags(o.optString("tag_string_character"), 2)
        val title = chars.ifEmpty { artist }
            .ifEmpty { prettyTags(o.optString("tag_string_general"), 3) }
            .ifEmpty { "Без названия" }
        val imgs = if (url.isNotEmpty()) listOf(url) else emptyList()
        return ApiPost(
            id = id,
            slug = id,
            title = title,
            createdAtMs = runCatching { Instant.parse(o.optString("created_at")).toEpochMilli() }
                .getOrDefault(0L),
            author = artist,
            images = imgs,
            imageCount = imgs.size,
        )
    }

    private fun parseAibooruPage(body: String): List<ApiPost>? = runCatching {
        val root = JSONTokener(body).nextValue() as? JSONArray ?: return null
        (0 until root.length()).mapNotNull { i ->
            val o = root.optJSONObject(i) ?: return@mapNotNull null
            parseAibooruPost(o).takeIf { it.id.isNotEmpty() && it.images.isNotEmpty() }
        }
    }.getOrNull()

    /**
     * Быстрый сбор: только лента до границы снапшота. У постов в ответе —
     * обложка и imageCount; полный состав догружается кнопкой «Догрузить».
     */
    suspend fun harvestExplore(
        context: Context,
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult = harvestExploreApi(context, source, knownPostKeys, maxPosts, onProgress, log)

    /** Открыть сайт в WebView: челлендж + возрастной гейт, готовый сеанс. */
    private suspend fun openSession(context: Context, url: String): WebView {
        val wv = newWebView(context)
        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                view.evaluateJavascript(injectJs, null)
            }
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(gateJs, null)
                view.evaluateJavascript(injectJs, null)
            }
        }
        wv.loadUrl(url, mapOf("Accept-Language" to "en-US,en;q=0.9"))
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < PAGE_TIMEOUT_MS) {
            delay(500)
            if (unquote(evalJs(wv, "document.readyState")) == "complete") break
        }
        delay(1200)
        evalJs(wv, gateJs)
        return wv
    }

    /** Полный состав одного поста: отдельный сеанс, один запрос к API. */
    suspend fun harvestPostApi(context: Context, source: Source, slug: String): ApiPost? {
        if (source.api == SourceApi.AIBOORU) {
            val origin = source.exploreUrl.substringBefore("/posts")
            val body = httpGet("$origin/posts/$slug.json") ?: return null
            return runCatching {
                (JSONTokener(body).nextValue() as? JSONObject)?.let { parseAibooruPost(it) }
            }.getOrNull()?.takeIf { it.images.isNotEmpty() }
        }
        val wv = openSession(context, "https://betterwaifu.com/explore")
        return try {
            fetchPostDetails(wv, slug)
        } finally {
            wv.destroy()
        }
    }

    /** Один запрос к API из контекста страницы. Вернуть body или null. */
    private suspend fun fetchApiPage(wv: WebView, cursor: String?): String? =
        apiCall(wv, "__bwApiFetch(${if (cursor != null) "'$cursor'" else "null"})")

    /** Полный состав поста по slug (GET /api/posts/<slug>). */
    suspend fun fetchPostDetails(wv: WebView, slug: String): ApiPost? {
        val body = apiCall(wv, "__bwPostFetch('$slug')") ?: return null
        return runCatching {
            (JSONTokener(body).nextValue() as? JSONObject)?.let { parsePostDetail(it) }
        }.getOrNull()?.takeIf { it.images.isNotEmpty() }
    }

    /** Общая труба: JS-вызов + ожидание ответа в __bwApiResult. */
    private suspend fun apiCall(wv: WebView, call: String): String? {
        evalJs(wv, "__bwApiResult = null; $call")
        val deadline = System.currentTimeMillis() + API_PAGE_MS
        while (System.currentTimeMillis() < deadline) {
            delay(250)
            val raw = evalJs(wv, "window.__bwApiResult ? JSON.stringify(window.__bwApiResult) : null")
            if (unquote(raw) != "null") {
                evalJs(wv, "__bwApiResult = null")
                return runCatching {
                    val o = JSONObject(unquote(raw))
                    if (o.optBoolean("ok")) o.optString("body") else null
                }.getOrNull()
            }
        }
        return null
    }

    /** Пост из ответа /api/posts/<slug> — полный состав. */
    private fun parsePostDetail(o: JSONObject): ApiPost {
        val ia = o.optJSONArray("images") ?: JSONArray()
        val imgs = (0 until ia.length()).mapNotNull { j ->
            ia.optJSONObject(j)?.optJSONObject("image")?.optString("imageUrl")?.takeIf { u -> u.isNotEmpty() }
        }
        return ApiPost(
            id = o.optString("id"),
            slug = o.optString("slug").ifEmpty { o.optString("id") },
            title = o.optString("title").ifEmpty { "Без названия" },
            createdAtMs = runCatching { Instant.parse(o.optString("createdAt")).toEpochMilli() }.getOrDefault(0L),
            author = o.optJSONObject("user")?.optString("username") ?: "",
            images = imgs,
            imageCount = o.optInt("imageCount", imgs.size),
        )
    }

    class ApiPage(val posts: List<ApiPost>, val nextCursor: String?)

    private fun parseApiPage(body: String, source: Source): ApiPage? = runCatching {
        val root = JSONTokener(body).nextValue() as? JSONObject ?: return null
        val arr = root.optJSONArray("posts") ?: return null
        val out = mutableListOf<ApiPost>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val id = p.optString("id")
            val slug = p.optString("slug").ifEmpty { id }
            val createdAt = runCatching { Instant.parse(p.optString("createdAt")).toEpochMilli() }
                .getOrDefault(0L)
            val author = p.optJSONObject("user")?.optString("username") ?: ""
            val imgs = mutableListOf<String>()
            p.optJSONArray("images")?.let { ia ->
                for (j in 0 until ia.length()) {
                    val u = ia.optJSONObject(j)?.optJSONObject("image")?.optString("imageUrl")
                    if (!u.isNullOrEmpty()) imgs.add(u)
                }
            }
            out.add(
                ApiPost(
                    id = id, slug = slug,
                    title = p.optString("title").ifEmpty { "Без названия" },
                    createdAtMs = createdAt,
                    author = author,
                    images = imgs,
                    imageCount = p.optInt("imageCount", imgs.size),
                )
            )
        }
        ApiPage(out, root.optString("nextCursor").takeIf { it.isNotEmpty() })
    }.getOrNull()

    // ── Запасной путь: DOM-скрейпинг (как раньше) ─────────────────────────

    suspend fun harvestExploreDom(
        context: Context,
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult {
        val wv = newWebView(context)
        return try {
            wv.settings.loadsImagesAutomatically = true
            wv.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    view.evaluateJavascript(gateJs, null)
                }
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(gateJs, null)
                }
            }
            wv.loadUrl(source.exploreUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))
            val start = System.currentTimeMillis()
            var maxSeen = 0
            var stable = 0
            val deadline = start + MAX_EXPLORE_MS
            var lastJson = "[]"
            while (System.currentTimeMillis() < deadline) {
                delay(POLL_MS)
                evalJs(wv, gateJs)
                evalJs(wv, "window.scrollTo(0, document.body.scrollHeight)", )
                val json = evalJs(wv, source.exploreJs)
                val n = runCatching { parseCards(json).size }.getOrDefault(0)
                if (n > maxSeen) { maxSeen = n; onProgress(n); stable = 0 } else stable++
                log("dom: cards=$n stable=$stable")
                if (stable >= 25 && maxSeen > 0) { lastJson = json; break }
                if (maxSeen >= maxPosts) { lastJson = json; break }
                lastJson = json
            }
            val debug = if (maxSeen == 0) evalJs(wv, DEBUG_INFO_JS) else null
            val domPosts = parseCards(lastJson).map { c ->
                ApiPost(
                    id = c.id, slug = c.id,
                    title = c.title.ifEmpty { "Без названия" },
                    createdAtMs = c.ageMin?.let { System.currentTimeMillis() - it * 60_000L } ?: 0L,
                    author = c.author,
                    images = listOf(c.img),
                    imageCount = 1,
                )
            }
            ApiResult(
                domPosts, 0, if (domPosts.isNotEmpty()) "limit" else "error",
                if (domPosts.isEmpty()) debug ?: "DOM пуст" else null, usedFallback = true,
            )
        } finally {
            wv.destroy()
        }
    }

    private val DEBUG_INFO_JS = """
        (function(){
          function clip(s,n){ s=s||''; return s.length>n? s.slice(0,n)+'…' : s; }
          return JSON.stringify({
            url: location.href, title: document.title, readyState: document.readyState,
            links: document.links.length,
            postLinks: document.querySelectorAll('a[href*="/post/"]').length,
            images: document.images.length,
            bodyText: clip(document.body ? document.body.innerText : '', 500)
          });
        })()
    """.trimIndent()

    // ── Страница поста (для «Догрузить папку» и запасного пути) ───────────

    suspend fun harvestPost(context: Context, source: Source, postUrl: String): PostContent {
        val wv = newWebView(context)
        return try {
            wv.settings.loadsImagesAutomatically = true
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(gateJs, null)
                }
            }
            wv.loadUrl(postUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))
            val deadline = System.currentTimeMillis() + PAGE_TIMEOUT_MS
            var raw = "null"
            while (System.currentTimeMillis() < deadline) {
                delay(500)
                raw = evalJs(wv, source.postJs)
                val n = runCatching { parsePost(raw).images.size }.getOrDefault(0)
                if (n >= 1) break
            }
            parsePost(raw)
        } finally {
            wv.destroy()
        }
    }

    fun parseCards(json: String): List<Card> = runCatching {
        val root = JSONTokener(unquote(json)).nextValue()
        val arr = when (root) {
            is JSONObject -> root.optJSONArray("cards") ?: JSONArray()
            is JSONArray -> root
            else -> JSONArray()
        }
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val img = o.optString("img")
            if (id.isEmpty() || img.isEmpty()) return@mapNotNull null
            Card(
                id, img, o.optString("url"), o.optString("title"), o.optString("author"),
                if (o.isNull("ageMin")) null else o.optInt("ageMin"),
            )
        }
    }.getOrDefault(emptyList())

    fun parsePost(raw: String): PostContent = runCatching {
        val o = JSONObject(unquote(raw))
        val arr = o.optJSONArray("images") ?: JSONArray()
        val imgs = (0 until arr.length()).mapNotNull { runCatching { arr.getString(it) }.getOrNull() }
        PostContent(imgs, if (o.isNull("ageMin")) null else o.optInt("ageMin"))
    }.getOrDefault(PostContent(emptyList(), null))
}
