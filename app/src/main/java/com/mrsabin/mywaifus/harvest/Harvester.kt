package com.mrsabin.mywaifus.harvest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.mrsabin.mywaifus.sources.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/** Одна карточка, извлечённая со страницы. */
data class Card(
    val id: String,
    val img: String,
    val url: String,
    val title: String,
    val author: String,
    val ageMin: Int? = null,   // возраст поста в минутах (если удалось определить)
)

/** Результат разбора страницы поста. */
data class PostContent(
    val images: List<String>,
    val ageMin: Int?,   // возраст поста в минутах, если удалось определить
)

/** Результат сбора ленты. */
data class ExploreResult(
    val cards: List<Card>,
    val debugJson: String?,
    val captured: Map<String, Captured> = emptyMap(),
    val capturedUrls: List<String> = emptyList(),
    val sampleJson: String? = null,
)

/** Пост, извлечённый из перехваченного JSON сайта. */
data class Captured(
    val dateMs: Long?,
    val img: String?,
    val url: String? = null,
    val title: String? = null,
)

/**
 * «Жнец»: грузит страницы сайта во WebView (челленджи защиты проходятся
 * честно, как в браузере), затем исполняет JS-экстрактор источника.
 * Все вызовы WebView — с главного потока; ожидание через suspend.
 */
object Harvester {

    private const val PAGE_TIMEOUT_MS = 45_000L
    private const val MAX_EXPLORE_MS = 240_000L
    private const val POLL_MS = 400L
    private const val SETTLE_POLLS = 8

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.layout(0, 0, 1080, 1920)          // «экран», чтобы ленивая загрузка работала
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.loadsImagesAutomatically = true
        wv.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
        wv.webChromeClient = WebChromeClient()
        return wv
    }

    /** Ждать появления карточек (не раньше конца челленджа/гейтов), исполнить JS. */
    private suspend fun evalJs(wv: WebView, js: String): String =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(js) { r -> cont.resume(r ?: "") }
        }
    private suspend fun waitAndExtract(wv: WebView, js: String, minItems: Int): String {
        val deadline = System.currentTimeMillis() + PAGE_TIMEOUT_MS
        var result = "null"
        while (System.currentTimeMillis() < deadline) {
            delay(500)
            result = evalJs(wv, js)
            val n = runCatching { JSONArray(unquote(result)).length() }.getOrDefault(0)
            if (n >= minItems) return result
        }
        return result
    }

    /**
     * Сбор ленты: после появления карточек ждём стабилизации (SPA дорисовывает
     * сетку). Гейт-клик «Yes» и скролл — на каждой итерации.
     * Если карточек нет — снимает диагностику страницы (debugJson).
     */
    suspend fun harvestExplore(
        context: Context,
        source: Source,
        onCardsFound: (Int) -> Unit = {},
        timeline: MutableList<String> = mutableListOf(),
        knownPostKeys: Set<String> = emptySet(),
        maxCards: Int = 1000,
    ): ExploreResult {
        val wv = newWebView(context)
        val capturedRaw = java.util.Collections.synchronizedList(mutableListOf<String>())
        try {
            wv.addJavascriptInterface(
                CaptureBridge { s -> if (s != null) capturedRaw.add(s) }, "__bwBridge"
            )
            wv.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    view.evaluateJavascript(hookJs, null)
                }
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(hookJs, null)
                }
            }
            wv.loadUrl(source.exploreUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))

            var lastJson = "[]"
            var stable = 0
            var maxSeen = 0
            var count = 0
            val start = System.currentTimeMillis()
            val deadline = start + MAX_EXPLORE_MS
            var poll = 0
            while (System.currentTimeMillis() < deadline) {
                poll++
                val title = evalJs(wv, "document.title")
                wv.evaluateJavascript(gateJs, null)
                // лента подгружается бесконечным скроллом — крутим вниз,
                // пока не дойдём до границы снапшота или лимита
                if (count < maxCards) {
                    wv.evaluateJavascript(
                        """
                        (function(){
                          window.scrollTo(0, document.body.scrollHeight);
                          var els=[...document.querySelectorAll('*')];
                          for (var i=0;i<els.length;i++){
                            var s=getComputedStyle(els[i]);
                            if ((s.overflowY==='auto'||s.overflowY==='scroll') && els[i].scrollHeight>els[i].clientHeight+50){
                              els[i].scrollTop=els[i].scrollHeight;
                            }
                          }
                        })()
                        """.trimIndent(), null
                    )
                }
                val json = evalJs(wv, source.exploreJs)
                val cardsNow = parseCards(json)
                count = cardsNow.size
                val pl = postLinks(json)
                val t = (System.currentTimeMillis() - start) / 1000
                timeline.add("t=${t}s title=${unquote(title)} cards=$count postLinks=$pl")
                if (count > maxSeen) {
                    maxSeen = count
                    onCardsFound(count)
                    stable = 0
                } else {
                    stable++
                }
                // достигли уже известного поста — граница прошлого снапшота
                if (knownPostKeys.isNotEmpty() &&
                    cardsNow.any { "${source.id}:${it.id}" in knownPostKeys }
                ) {
                    lastJson = json
                    break
                }
                if (count >= maxCards) { lastJson = json; break }
                // сливаем перехваченный JSON сайта каждые 5 опросов
                if (poll % 5 == 0) {
                    evalJs(
                        wv,
                        """
                        (function(){
                          var c=window.__bwCapture;
                          if (!c || !c.items || !c.items.length) return '0';
                          var s=JSON.stringify({items:c.items.slice(0,500),urls:(c.urls||[]).slice(0,50)});
                          c.items.length=0; c.urls.length=0;
                          window.__bwBridge.put(s);
                          return 'ok';
                        })()
                        """.trimIndent()
                    )
                }
                if (pl > 0 && count >= pl && stable >= 20) { lastJson = json; break }
                // лента перестала расти и границы снапшота нет — отдаём что есть
                if (stable >= 40 && maxSeen > 0) { lastJson = json; break }
                lastJson = json
                delay(POLL_MS)
            }
            val debug = if (maxSeen == 0) evalJs(wv, DEBUG_INFO_JS) else null
            // собрать перехваченное из моста
            val captured = HashMap<String, Captured>()
            val urls = LinkedHashSet<String>()
            var sample: String? = null
            capturedRaw.forEach { raw ->
                runCatching {
                    val o = JSONObject(raw)
                    o.optJSONArray("urls")?.let { a ->
                        for (i in 0 until a.length()) urls.add(a.optString(i))
                    }
                    val arr = o.optJSONArray("items") ?: return@runCatching
                    if (sample == null && arr.length() > 0) {
                        sample = arr.optJSONObject(0)?.toString()?.take(1200)
                    }
                    for (i in 0 until arr.length()) {
                        val it = arr.optJSONObject(i) ?: continue
                        val key = it.optString("key")
                        if (key.isEmpty() || key == "null") continue
                        val d = if (it.isNull("dateMs")) null else it.optLong("dateMs")
                        val img = if (it.isNull("img")) null else it.optString("img")
                        val cap = Captured(
                            dateMs = d,
                            img = img?.takeIf { v -> v.startsWith("http") },
                            url = it.optString("url").takeIf { v -> v.isNotEmpty() && v != "null" },
                            title = it.optString("title").takeIf { v -> v.isNotEmpty() && v != "null" },
                        )
                        val prev = captured[key]
                        when {
                            prev == null -> captured[key] = cap
                            cap.img != null && prev.img == null -> captured[key] = prev.copy(img = cap.img)
                            cap.title != null && prev.title == null -> captured[key] = prev.copy(title = cap.title)
                        }
                    }
                }
            }
            android.util.Log.i("MyWaifus", "captured posts: ${'$'}{captured.size}, urls: ${'$'}{urls.take(8)}")
            return ExploreResult(parseCards(lastJson), debug, captured, urls.toList(), sample)
        } finally {
            wv.destroy()
        }
    }

    /** Открыть страницу поста и извлечь картинки + возраст поста. */
    suspend fun harvestPost(context: Context, source: Source, postUrl: String): PostContent {
        val wv = newWebView(context)
        return try {
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(gateJs, null)
                }
            }
            wv.loadUrl(postUrl, mapOf("Accept-Language" to "en-US,en;q=0.9"))
            val raw = waitAndExtract(wv, source.postJs, minItems = 1)
            parsePost(raw)
        } finally {
            wv.destroy()
        }
    }

    private val gateJs = """
        (function(){
          var els=[...document.querySelectorAll('a,button')];
          for (var i=0;i<els.length;i++){
            if ((els[i].textContent||'').trim().toLowerCase()==='yes'){ els[i].click(); return 'clicked'; }
          }
          return 'none';
        })()
    """.trimIndent()

    /**
     * Хук: перехватываем JSON-ответы сайта (fetch + XHR), ищем в них посты
     * (id, дата, картинки) и складываем в window.__bwCapture.
     */
    private val hookJs = """
        (function(){
          if (window.__bwHook) return; window.__bwHook=1;
          window.__bwCapture={items:[],urls:[]};
          function findPosts(o, out, depth){
            if (!o || depth>6) return;
            if (Array.isArray(o)){ o.forEach(function(x){findPosts(x,out,depth+1);}); return; }
            if (typeof o!=='object') return;
            var id = o.id || o.postId || o.slug;
            var dateStr = o.createdAt||o.created_at||o.publishedAt||o.published_at||o.date||o.postedAt||o.timestamp;
            if (id && dateStr){
              var d = (typeof dateStr==='number') ? dateStr : Date.parse(dateStr);
              if (typeof d==='number' && d>0 && d<1e12) d=d*1000;
              var imgs=[o.imageUrl,o.thumbnailUrl,o.previewUrl,o.coverUrl,o.image,o.thumbnail,o.cover,o.src];
              if (o.images && o.images[0]) imgs.push(typeof o.images[0]==='string'?o.images[0]:(o.images[0].url||o.images[0].imageUrl));
              var img=null;
              for (var i=0;i<imgs.length;i++){
                if (typeof imgs[i]==='string' && /^https?:\/\//.test(imgs[i])) { img=imgs[i]; break; }
              }
              var title=o.title||o.name||o.caption||'';
              var url=o.url||o.pageUrl||o.postUrl||null;
              if (!isNaN(d)) out.push({key:String(id), dateMs:d, img:img, title:String(title||''), url:url?url:String(url)});
            }
            Object.keys(o).forEach(function(k){ findPosts(o[k], out, depth+1); });
          }
          function scan(text){
            if (!text || text.length<10) return;
            if (text.indexOf('{')<0 && text.indexOf('[')<0) return;
            try {
              var data=JSON.parse(text);
              var out=[];
              findPosts(data,out,0);
              if (out.length) window.__bwCapture.items=window.__bwCapture.items.concat(out);
            } catch(e){}
          }
          var of=window.fetch;
          window.fetch=function(){
            var url=(arguments[0]&&arguments[0].url)||String(arguments[0]||'');
            if (url) window.__bwCapture.urls.push(String(url));
            return of.apply(this,arguments).then(function(resp){
              try { resp.clone().text().then(scan); } catch(e){}
              return resp;
            });
          };
          var ox=XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open=function(m,u){
            this.addEventListener('load',function(){
              try { scan(this.responseText); } catch(e){}
            });
            return ox.apply(this,arguments);
          };
        })()
    """.trimIndent()

    /** Мост для чтения перехваченного из Kotlin. */
    private class CaptureBridge(private val onCapture: (String) -> Unit) {
        @JavascriptInterface
        fun put(json: String) {
            android.util.Log.i("MyWaifus", "capture ${json.take(400)}")
            onCapture(json)
        }
    }

    /** Диагностика страницы: почему экстрактор ничего не нашёл. */
    private val DEBUG_INFO_JS = """
        (function(){
          function clip(s,n){ s=s||''; return s.length>n? s.slice(0,n)+'…' : s; }
          var imgs=[...document.images].slice(0,12).map(function(i){
            return clip(i.currentSrc||i.src,110);
          });
          return JSON.stringify({
            url: location.href,
            title: document.title,
            readyState: document.readyState,
            cookieEnabled: navigator.cookieEnabled,
            cookies: document.cookie,
            links: document.links.length,
            postLinks: document.querySelectorAll('a[href*="/post/"]').length,
            images: document.images.length,
            bodyText: clip(document.body ? document.body.innerText : '', 700),
            firstImgs: imgs
          });
        })()
    """.trimIndent()

    /** Разворачивание JSON-строки, которую вернул evaluateJavascript ("…\"…\"…"). */
    private fun unquote(s: String): String = runCatching {
        if (s.length >= 2 && s.first() == '"' && s.last() == '"')
            org.json.JSONTokener(s).nextValue() as? String ?: s
        else s
    }.getOrDefault(s)

    fun parseCards(json: String): List<Card> = runCatching {
        val root = org.json.JSONTokener(unquote(json)).nextValue()
        // новый формат: {cards:[...], postLinks:n}; старый: [...]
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

    /** Число пост-ссылок на странице (для диагностики). */
    fun postLinks(json: String): Int = runCatching {
        val root = org.json.JSONTokener(unquote(json)).nextValue()
        if (root is JSONObject) root.optInt("postLinks") else 0
    }.getOrDefault(0)

    /** Публичная обёртка распаковки для отчёта. */
    fun unquoteForDebug(s: String): String = unquote(s)

    fun parsePost(raw: String): PostContent = runCatching {
        val o = JSONObject(unquote(raw))
        val arr = o.optJSONArray("images") ?: JSONArray()
        val imgs = (0 until arr.length()).mapNotNull { runCatching { arr.getString(it) }.getOrNull() }
        PostContent(imgs, if (o.isNull("ageMin")) null else o.optInt("ageMin"))
    }.getOrDefault(PostContent(emptyList(), null))}
