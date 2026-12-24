package com.mrsabin.mywaifus.harvest

import android.annotation.SuppressLint
import android.content.Context
import android.text.Html
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.mrsabin.mywaifus.sources.Source
import com.mrsabin.mywaifus.sources.SourceApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.time.Instant
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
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
    /** Полный URL поста, если он не выводится из postUrlPrefix + slug (E-Hentai). */
    val postUrl: String = "",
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
        civitaiTagIds: List<Long> = emptyList(),
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult {
        if (source.api == SourceApi.AIBOORU) {
            return harvestExploreAibooru(source, knownPostKeys, maxPosts, onProgress, log)
        }
        if (source.api == SourceApi.EHENTAI) {
            return harvestExploreEhentai(source, knownPostKeys, maxPosts, true, onProgress, log)
        }
        if (source.api == SourceApi.CIVITAI) {
            return harvestExploreCivitai(source, knownPostKeys, maxPosts, civitaiTagIds, onProgress, log)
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

    // ── Четвёртый источник: Civitai ─────────────────────────────────────────
    // Публичный API v1 без ключа: GET /api/v1/images?limit=100&nsfw=X&sort=Newest
    // → {items:[{id,url,postId,username,baseModel,createdAt,type,nsfwLevel}], metadata.nextCursor}.
    // В ленте каждый элемент — отдельное изображение (папка из одного); видео пропускаем.
    // URL картинки original=true отдаёт 301 на CDN blobs-b2.civitai.com (редирект следуют
    // и Coil, и DownloadManager). Парсер — DOM-лента civitai.com/images через WebView.

    private const val CIVITAI_FEED_URL =
        "https://civitai.com/api/v1/images?limit=100&nsfw=X&sort=Newest"

    /** Частые теги изображений Civitai (ID проверены через tag.getAll) — без запроса в сеть. */
    private val CIVITAI_TAG_FALLBACK = mapOf(
        "anime" to 4L,
        "woman" to 5133L,
        "solo" to 5262L,
        "girls" to 5212L,
        "waifu" to 2526L,
        "hentai" to 5218L,
        "realistic" to 5248L,
        "photorealistic" to 172L,
        "3d" to 46L,
        "illustration" to 5145L,
        "2d" to 5158L,
        "cartoon" to 5186L,
        "comics" to 2397L,
        "chibi" to 5191L,
        "landscape" to 8363L,
        "cat" to 5132L,
        "nude" to 304L,
        "nudity" to 2013L,
        "long hair" to 5228L,
        "outdoors" to 111763L,
        "looking at viewer" to 115513L,
    )

    fun civitaiTagFallback(name: String): Long? =
        CIVITAI_TAG_FALLBACK[name.trim().lowercase()]

    /**
     * Поиск ID тега изображений Civitai по имени. Официальный /api/v1/tags отдаёт
     * только теги моделей без ID, поэтому используем tRPC сайта tag.getAll —
     * без логина, но с браузерными Referer/Origin.
     */
    suspend fun lookupCivitaiTagId(name: String): Long? {
        val input = JSONObject()
            .put(
                "json",
                JSONObject()
                    .put("limit", 10)
                    .put("entityType", JSONArray().put("Image"))
                    .put("query", name)
                    .put("include", JSONArray().put("nsfwLevel")),
            )
            .toString()
        val url = "https://civitai.com/api/trpc/tag.getAll?input=" +
            URLEncoder.encode(input, "UTF-8")
        val body = httpGet(
            url,
            mapOf(
                "Referer" to "https://civitai.com/images",
                "Origin" to "https://civitai.com",
                "Accept" to "application/json",
            ),
        ) ?: return null
        return runCatching {
            val root = JSONTokener(body).nextValue() as? JSONObject ?: return@runCatching null
            val items = root.optJSONObject("result")?.optJSONObject("data")
                ?.optJSONObject("json")?.optJSONArray("items") ?: return@runCatching null
            var found: Long? = null
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                if (o.optString("name").equals(name, ignoreCase = true)) {
                    val id = o.optLong("id")
                    if (id > 0) {
                        found = id
                        break
                    }
                }
            }
            found
        }.getOrNull()
    }

    private fun parseCivitaiPage(body: String): Pair<List<ApiPost>, String?>? = runCatching {
        val root = JSONTokener(body).nextValue() as? JSONObject ?: return null
        val arr = root.optJSONArray("items") ?: return null
        val out = mutableListOf<ApiPost>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("type", "image") != "image") continue
            val url = o.optString("url")
            val id = o.optString("id")
            if (url.isEmpty() || id.isEmpty() || id == "null") continue
            val baseModel = o.optString("baseModel")
            out.add(
                ApiPost(
                    id = id,
                    slug = id,
                    title = baseModel.ifEmpty { "Civitai #$id" },
                    createdAtMs = runCatching { Instant.parse(o.optString("createdAt")).toEpochMilli() }
                        .getOrDefault(0L),
                    author = o.optString("username"),
                    images = listOf(url),
                    imageCount = 1,
                    postUrl = "https://civitai.com/images/$id",
                )
            )
        }
        val next = root.optJSONObject("metadata")?.optString("nextCursor")
            ?.takeIf { it.isNotEmpty() }
        out to next
    }.getOrNull()

    private suspend fun harvestExploreCivitai(
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        tagIds: List<Long>,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit,
    ): ApiResult {
        // tags — серверный фильтр Civitai: числовые ID через запятую, логика «все теги».
        val feedUrl = buildString {
            append(CIVITAI_FEED_URL)
            if (tagIds.isNotEmpty()) append("&tags=").append(tagIds.joinToString(","))
        }
        val posts = mutableListOf<ApiPost>()
        val seen = hashSetOf<String>()
        var url = feedUrl
        var pages = 0
        var stoppedBy = "cursor_end"
        var error: String? = null
        val deadline = System.currentTimeMillis() + MAX_EXPLORE_MS
        if (tagIds.isNotEmpty()) log("civitai filter tags=${tagIds.joinToString(",")}")

        while (System.currentTimeMillis() < deadline && posts.size < maxPosts) {
            val body = httpGet(url)
            pages++
            if (body == null) {
                stoppedBy = "error"
                error = "API-страница Civitai не ответила (page=$pages)"
                break
            }
            val parsed = parseCivitaiPage(body)
            if (parsed == null) {
                stoppedBy = "error"
                error = "Не удалось разобрать ответ API Civitai"
                break
            }
            val fresh = parsed.first.filter { seen.add(it.slug) }
            val hit = fresh.indexOfFirst {
                "${source.id}:${it.slug}" in knownPostKeys || "${source.id}:${it.id}" in knownPostKeys
            }
            if (hit >= 0) {
                posts.addAll(fresh.take(hit))
                stoppedBy = "boundary"
                onProgress(posts.size)
                log("civitai page=$pages got=${fresh.size} hit=$hit total=${posts.size}")
                break
            }
            posts.addAll(fresh)
            onProgress(posts.size)
            log("civitai page=$pages got=${fresh.size} total=${posts.size}")
            val next = parsed.second
            if (next.isNullOrEmpty()) { stoppedBy = "cursor_end"; break }
            url = "$feedUrl&cursor=${URLEncoder.encode(next, "UTF-8")}"
        }
        android.util.Log.i(
            "MyWaifus",
            "civitai api: posts=${posts.size} pages=$pages stopped=$stoppedBy tags=${tagIds.joinToString(",")}",
        )
        return ApiResult(posts, pages, stoppedBy, error)
    }

    private suspend fun httpGet(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder().url(url)
                .header("Accept", "text/html,application/json,application/xhtml+xml,*/*;q=0.8")
                .header("User-Agent", UA)
            headers.forEach { (k, v) -> builder.header(k, v) }
            val req = builder.build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        }.getOrNull()
    }

    private suspend fun httpPostJson(url: String, json: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("User-Agent", UA)
                .post(body)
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

    // ── Третий источник: E-Hentai ──────────────────────────────────────────
    // Ленты-API у e-hentai нет: список галерей — HTML; официальный api.php
    // (gdata) даёт метаданные (название, автор, дата, число страниц, обложка).
    // API-режим = HTML ленты + gdata; парсер = HTML ленты без gdata.

    private const val EH_API_URL = "https://api.e-hentai.org/api.php"

    private val EH_ROW_RE = Regex("<tr[^>]*>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL)
    private val EH_GALLERY_LINK_RE = Regex("/g/(\\d+)/([0-9a-f]+)/?")
    private val EH_GLINK_RE = Regex("<div class=\"glink\">(.*?)</div>", RegexOption.DOT_MATCHES_ALL)
    private val EH_DATA_SRC_RE = Regex("data-src=\"([^\"]+)\"")
    private val EH_IMG_SRC_RE = Regex("<img[^>]+src=\"(https?://[^\"]+)\"")
    private val EH_UPLOADER_RE = Regex("/uploader/[^\"]+\">([^<]+)</a>")
    private val EH_PAGES_RE = Regex(">(\\d+)\\s*pages<")

    private data class EhentaiEntry(
        val gid: String,
        val token: String,
        val title: String,
        val author: String,
        val cover: String,
        val pageCount: Int,
        val postedMs: Long,
    )

    private fun ehDecode(s: String): String = runCatching {
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString()
    }.getOrDefault(s).replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

    private fun parseEhentaiDate(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return 0L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        return runCatching { fmt.parse(s)?.time ?: 0L }.getOrDefault(0L)
    }

    private fun parseEhentaiGalleryUrl(url: String): Pair<String, String>? {
        val m = EH_GALLERY_LINK_RE.find(url) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    private fun parseEhentaiListing(html: String): List<EhentaiEntry> {
        val out = LinkedHashMap<String, EhentaiEntry>()
        for (m in EH_ROW_RE.findAll(html)) {
            val block = m.groupValues[1]
            if ("/g/" !in block) continue
            val gm = EH_GALLERY_LINK_RE.find(block) ?: continue
            val gid = gm.groupValues[1]
            val token = gm.groupValues[2]
            if (out.containsKey(gid)) continue
            val title = EH_GLINK_RE.find(block)?.groupValues?.get(1)?.let(::ehDecode).orEmpty()
            val cover = (EH_DATA_SRC_RE.find(block)?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
                ?: EH_IMG_SRC_RE.find(block)?.groupValues?.get(1)?.takeIf { it.startsWith("http") })
                .orEmpty()
            val author = EH_UPLOADER_RE.find(block)?.groupValues?.get(1)?.let(::ehDecode).orEmpty()
            val pages = EH_PAGES_RE.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val postedRaw = Regex("id=\"posted_${Regex.escape(gid)}\">([^<]+)<")
                .find(block)?.groupValues?.get(1)
            out[gid] = EhentaiEntry(
                gid = gid, token = token, title = title, author = author,
                cover = cover, pageCount = pages, postedMs = parseEhentaiDate(postedRaw),
            )
        }
        return out.values.toList()
    }

    private fun parseEhentaiNextHref(html: String): String? {
        val tag = Regex("<a[^>]*>").findAll(html).map { it.value }
            .firstOrNull { "id=\"dnext\"" in it } ?: return null
        return Regex("href=\"([^\"]+)\"").find(tag)?.groupValues?.get(1)
            ?.replace("&amp;", "&")
    }

    private suspend fun fetchEhentaiGdata(pairs: List<Pair<String, String>>): Map<String, JSONObject>? {
        if (pairs.isEmpty()) return emptyMap()
        val gidlist = JSONArray()
        pairs.forEach { (gid, token) ->
            val item = JSONArray()
            val num = gid.toLongOrNull()
            if (num != null) item.put(num) else item.put(gid)
            item.put(token)
            gidlist.put(item)
        }
        val payload = JSONObject()
            .put("method", "gdata")
            .put("gidlist", gidlist)
            .put("namespace", 1)
            .toString()
        val body = httpPostJson(EH_API_URL, payload) ?: return null
        return runCatching {
            val root = JSONTokener(body).nextValue() as? JSONObject ?: return null
            if (root.has("error")) return null
            val arr = root.optJSONArray("gmetadata") ?: return null
            val map = linkedMapOf<String, JSONObject>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.has("error")) continue
                val gid = o.optString("gid").ifEmpty { pairs.getOrNull(i)?.first ?: "" }
                if (gid.isNotEmpty()) map[gid] = o
            }
            map
        }.getOrNull()
    }

    private fun ehentaiApiPost(entry: EhentaiEntry, meta: JSONObject?): ApiPost {
        val gid = entry.gid
        val token = meta?.optString("token")?.ifEmpty { entry.token } ?: entry.token
        val title = meta?.optString("title")?.ifEmpty { entry.title } ?: entry.title
        val author = meta?.optString("uploader")?.ifEmpty { entry.author } ?: entry.author
        val cover = meta?.optString("thumb")?.ifEmpty { entry.cover } ?: entry.cover
        val count = meta?.optString("filecount")?.toIntOrNull()?.takeIf { it > 0 } ?: entry.pageCount
        val posted = meta?.optString("posted")?.toLongOrNull()?.times(1000L)?.takeIf { it > 0 }
            ?: entry.postedMs
        val images = if (cover.isNotEmpty()) listOf(cover) else emptyList()
        return ApiPost(
            id = gid,
            slug = gid,
            title = title.ifEmpty { "Без названия" },
            createdAtMs = posted,
            author = author,
            images = images,
            imageCount = maxOf(count, images.size),
            postUrl = "https://e-hentai.org/g/$gid/$token/",
        )
    }

    private suspend fun harvestExploreEhentai(
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        useApi: Boolean,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit,
    ): ApiResult {
        val posts = mutableListOf<ApiPost>()
        var url = source.exploreUrl
        var pages = 0
        var stoppedBy = "cursor_end"
        var error: String? = null
        val deadline = System.currentTimeMillis() + MAX_EXPLORE_MS
        val visited = hashSetOf<String>()
        val mode = if (useApi) "api" else "parser"

        while (System.currentTimeMillis() < deadline && posts.size < maxPosts) {
            if (!visited.add(url)) break
            pages++
            val html = httpGet(url)
            if (html == null) {
                stoppedBy = "error"
                error = "Страница ленты e-hentai не ответила (page=$pages)"
                break
            }
            val entries = parseEhentaiListing(html)
            if (entries.isEmpty()) {
                if (pages == 1) {
                    stoppedBy = "error"
                    error = "Не удалось разобрать ленту e-hentai"
                }
                break
            }
            val pagePosts: List<ApiPost> = if (useApi) {
                val meta = fetchEhentaiGdata(entries.map { it.gid to it.token })
                if (meta == null || meta.isEmpty()) {
                    stoppedBy = "error"
                    error = "API e-hentai (gdata) не ответил (page=$pages)"
                    break
                }
                entries.mapNotNull { e -> meta[e.gid]?.let { ehentaiApiPost(e, it) } }
            } else {
                entries.map { e -> ehentaiApiPost(e, null) }
            }
            val fresh = pagePosts.filter { p ->
                p.images.isNotEmpty() && posts.none { it.slug == p.slug }
            }
            val hit = fresh.indexOfFirst {
                "${source.id}:${it.slug}" in knownPostKeys || "${source.id}:${it.id}" in knownPostKeys
            }
            if (hit >= 0) {
                posts.addAll(fresh.take(hit))
                stoppedBy = "boundary"
                onProgress(posts.size)
                log("ehentai page=$pages got=${fresh.size} hit=$hit mode=$mode")
                break
            }
            posts.addAll(fresh)
            onProgress(posts.size)
            log("ehentai page=$pages got=${fresh.size} total=${posts.size} mode=$mode")
            val next = parseEhentaiNextHref(html)
            if (next.isNullOrEmpty()) {
                stoppedBy = "cursor_end"
                break
            }
            url = next
        }
        android.util.Log.i("MyWaifus", "ehentai $mode: posts=${posts.size} pages=$pages stopped=$stoppedBy")
        return ApiResult(posts, pages, stoppedBy, error)
    }

    private suspend fun harvestPostEhentaiApi(
        postUrl: String,
        onProgress: (Int, Int) -> Unit,
    ): ApiPost? {
        val ident = parseEhentaiGalleryUrl(postUrl) ?: return null
        val gid = ident.first
        val token = ident.second
        val meta = fetchEhentaiGdata(listOf(gid to token))?.get(gid) ?: return null
        val expected = meta.optString("filecount").toIntOrNull()?.takeIf { it > 0 }
        val images = fetchEhentaiGalleryImages(gid, postUrl, expected, onProgress) ?: return null
        if (images.isEmpty()) return null
        val title = meta.optString("title").ifEmpty { "Без названия" }
        val author = meta.optString("uploader")
        val posted = meta.optString("posted").toLongOrNull()?.times(1000L) ?: 0L
        return ApiPost(
            id = gid,
            slug = gid,
            title = title,
            createdAtMs = posted,
            author = author,
            images = images,
            imageCount = maxOf(expected ?: 0, images.size),
            postUrl = postUrl,
        )
    }

    /** Полный состав галереи E-Hentai: страницы /s/... → <img id="img" src=...>. */
    private suspend fun fetchEhentaiGalleryImages(
        gid: String,
        galleryUrl: String,
        expectedCount: Int?,
        onProgress: (Int, Int) -> Unit,
    ): List<String>? {
        val base = galleryUrl.substringBefore("?").trimEnd('/') + "/"
        val sLinkRe = Regex("href=\"((?:https?://e-hentai\\.org)?/s/[^\"]+/${Regex.escape(gid)}-\\d+)\"")
        val links = mutableListOf<String>()
        var total = expectedCount ?: 0
        var page = 0

        while (page < 2000) {
            val url = if (page == 0) base else "$base?p=$page"
            val html = httpGet(url)
            if (html == null) {
                if (page == 0) return null
                break
            }
            if (page == 0) {
                Regex("of\\s+(\\d+)\\s+images").find(html)?.groupValues?.get(1)
                    ?.toIntOrNull()?.let { total = it }
            }
            val found = sLinkRe.findAll(html).map { m ->
                val href = m.groupValues[1].replace("&amp;", "&")
                if (href.startsWith("http")) href else "https://e-hentai.org$href"
            }.filter { it !in links }.toList()
            links.addAll(found)
            page++
            if (total > 0 && links.size >= total) break
            if (found.isEmpty()) break
        }
        if (links.isEmpty()) return null

        val limit = if (total > 0) links.take(total) else links
        val out = mutableListOf<String>()
        var done = 0
        for (chunk in limit.chunked(4)) {
            val urls = coroutineScope {
                chunk.map { link -> async { fetchEhentaiImageUrl(link) } }.awaitAll()
            }
            urls.forEach { if (!it.isNullOrEmpty()) out.add(it) }
            done += chunk.size
            onProgress(minOf(done, limit.size), limit.size)
        }
        return out.ifEmpty { null }
    }

    private suspend fun fetchEhentaiImageUrl(pageUrl: String): String? {
        val html = httpGet(pageUrl) ?: return null
        val tag = Regex("<img[^>]*\\bid=\"img\"[^>]*>").find(html)?.value ?: return null
        return Regex("src=\"([^\"]+)\"").find(tag)?.groupValues?.get(1)?.replace("&amp;", "&")
    }

    /**
     * Быстрый сбор: только лента до границы снапшота. У постов в ответе —
     * обложка и imageCount; полный состав догружается кнопкой «Догрузить».
     */
    suspend fun harvestExplore(
        context: Context,
        source: Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        civitaiTagIds: List<Long> = emptyList(),
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult =
        harvestExploreApi(context, source, knownPostKeys, maxPosts, civitaiTagIds, onProgress, log)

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
    suspend fun harvestPostApi(
        context: Context,
        source: Source,
        slug: String,
        postUrl: String? = null,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): ApiPost? {
        if (source.api == SourceApi.AIBOORU) {
            val origin = source.exploreUrl.substringBefore("/posts")
            val body = httpGet("$origin/posts/$slug.json") ?: return null
            return runCatching {
                (JSONTokener(body).nextValue() as? JSONObject)?.let { parseAibooruPost(it) }
            }.getOrNull()?.takeIf { it.images.isNotEmpty() }
        }
        if (source.api == SourceApi.EHENTAI) {
            return harvestPostEhentaiApi(postUrl ?: (source.postUrlPrefix + slug), onProgress)
        }
        if (source.api == SourceApi.CIVITAI) {
            // Каждый элемент ленты Civitai — самостоятельное изображение (папка из одного),
            // поэтому догрузка состава для него не нужна.
            return null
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
        civitaiTagIds: List<Long> = emptyList(),
        onProgress: (Int) -> Unit = {},
        log: (String) -> Unit = {},
    ): ApiResult {
        if (source.api == SourceApi.EHENTAI) {
            return harvestExploreEhentai(source, knownPostKeys, maxPosts, false, onProgress, log)
        }
        val exploreUrl = if (source.api == SourceApi.CIVITAI && civitaiTagIds.isNotEmpty())
            source.exploreUrl + "?tags=" + civitaiTagIds.joinToString(",")
        else source.exploreUrl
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
            wv.loadUrl(exploreUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))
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
                    postUrl = c.url.takeIf { it.startsWith("http") } ?: "",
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

    suspend fun harvestPost(
        context: Context,
        source: Source,
        postUrl: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): PostContent {
        if (source.api == SourceApi.EHENTAI) {
            val ident = parseEhentaiGalleryUrl(postUrl)
                ?: return PostContent(emptyList(), null)
            val images = fetchEhentaiGalleryImages(ident.first, postUrl, null, onProgress)
                ?: emptyList()
            return PostContent(images, null)
        }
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
