package com.mrsabin.mywaifus.sources

/**
 * Описание сайта-источника. Новые сайты добавляются сюда:
 * URL ленты + JS-экстрактор, который исполняется в WebView
 * на уже отрисованной странице и возвращает JSON.
 */
data class Source(
    val id: String,
    val name: String,
    val exploreUrl: String,
    /** JS со страницы ленты: карточки постов (id, img, url, title, author). */
    val exploreJs: String,
    /** JS со страницы поста: {images: [...], ageMin: n|null} — возраст поста в минутах. */
    val postJs: String,
)

private const val BW_EXPLORE_JS = """
(function(){
  document.querySelectorAll('img[loading="lazy"]').forEach(function(i){ i.loading='eager'; });
  var titles={}, authors={};
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a){
    if (a.querySelector('img')) return;
    var m=(a.getAttribute('href')||'').match(/post\/([A-Za-z0-9_-]+)/); if(!m) return;
    var t=(a.textContent||'').trim().replace(/\s+/g,' ');
    if (t && t.length>1 && !titles[m[1]]) titles[m[1]]=t.split(' · ')[0];
    var p=a.closest('h3')||a.parentElement;
    for (var k=0;k<3 && p;k++,p=p.parentElement){
      var u=p.querySelector ? p.querySelector('a[href*="/user/"]') : null;
      if (u){ var um=(u.getAttribute('href')||'').match(/user\/([^\/?#]+)/);
        if(um){ authors[m[1]]=decodeURIComponent(um[1]); break; } }
    }
  });
  var out=[], seen={};
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a){
    var href=(a.href||'').split('?')[0];
    var m=href.match(/post\/([A-Za-z0-9_-]+)/); if(!m||seen[m[1]])return;
    var img=a.querySelector('img'); var src=img?(img.currentSrc||img.src||''):'';
    if (src.indexOf('image.betterwaifu.com')<0) return;
    if (src.indexOf('/app/')>=0) return;
    seen[m[1]]=1;
    out.push({id:m[1], img:src, url:href, title:titles[m[1]]||'', author:authors[m[1]]||''});
  });
  return JSON.stringify(out);
})()
"""

private const val BW_POST_JS = """
(function(){
  var imgs=[]; var stopped=false;
  var els=document.querySelectorAll('h1,h2,h3,img');
  var STOP=/^(More by|Similar posts|Similar AI|Comments)/i;
  for (var i=0;i<els.length;i++){
    var el=els[i];
    if (el.tagName!=='IMG'){
      if (stopped) continue;
      var t=(el.textContent||'').trim();
      if (imgs.length>0 && STOP.test(t)) stopped=true;
      continue;
    }
    if (stopped) continue;
    var src=el.currentSrc||el.src||'';
    if (src.indexOf('image.betterwaifu.com')<0) continue;
    if (src.indexOf('/app/')>=0 || src.indexOf('/video/')>=0) continue;
    if (imgs.indexOf(src)<0) imgs.push(src);
  }
  var ageMin=null;
  var m=(document.body.innerText||'').match(/(\d+)\s*(m|min|minutes|h|hr|hours|d|day|days|w|week|weeks)\s+ago/i);
  if (m){ var v=parseInt(m[1],10); var u=m[2].toLowerCase();
    if (u.charAt(0)==='m') ageMin=v; else if (u.charAt(0)==='h') ageMin=v*60;
    else if (u.charAt(0)==='d') ageMin=v*1440; else if (u.charAt(0)==='w') ageMin=v*10080; }
  return JSON.stringify({images:imgs, ageMin:ageMin});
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
