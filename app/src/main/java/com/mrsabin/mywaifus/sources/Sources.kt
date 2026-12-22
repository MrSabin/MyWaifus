package com.mrsabin.mywaifus.sources

/**
 * Описание сайта-источника. Новые сайты добавляются сюда:
 * URL ленты + JS-экстрактор, который исполняется в WebView
 * на уже отрисованной странице и возвращает JSON-массив карточек.
 */
data class Source(
    val id: String,
    val name: String,
    val exploreUrl: String,
    /** JS со страницы ленты: карточки постов (id, img, url, title, author). */
    val exploreJs: String,
    /** JS со страницы поста-«папки»: все картинки поста. */
    val postJs: String,
)

private const val BW_EXPLORE_JS = """
(function() {
  var titles = {};
  var authors = {};
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a) {
    var m = a.getAttribute('href').match(/post\/([A-Za-z0-9_-]+)/);
    if (!m) return;
    var t = (a.textContent || '').trim();
    if (t && t.length > 1 && !titles[m[1]]) titles[m[1]] = t.split('\n')[0];
    var av = a.querySelector('img[src*="clerk"]');
    if (av && !authors[m[1]]) {
      var u = a.getAttribute('href').match(/user\/([A-Za-z0-9_%.-]+)/);
      if (u) authors[m[1]] = decodeURIComponent(u[1]);
    }
  });
  var out = [], seen = {};
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a) {
    var href = a.href.split('?')[0];
    var m = href.match(/post\/([A-Za-z0-9_-]+)/);
    if (!m || seen[m[1]]) return;
    var img = a.querySelector('img');
    if (!img || !img.src || img.src.indexOf('image.betterwaifu.com') < 0) return;
    seen[m[1]] = 1;
    out.push({id: m[1], img: img.src, url: href, title: titles[m[1]] || '', author: authors[m[1]] || ''});
  });
  return JSON.stringify(out);
})()
"""

private const val BW_POST_JS = """
(function() {
  var out = [];
  document.querySelectorAll('img').forEach(function(i) {
    if (i.src && i.src.indexOf('image.betterwaifu.com') >= 0 && out.indexOf(i.src) < 0) out.push(i.src);
  });
  return JSON.stringify(out);
})()
"""

val SOURCES = listOf(
    Source(
        id = "betterwaifu",
        name = "BetterWaifu",
        exploreUrl = "https://betterwaifu.com/explore?media=img&sort=newest",
        exploreJs = BW_EXPLORE_JS.trimIndent(),
        postJs = BW_POST_JS.trimIndent(),
    )
)
