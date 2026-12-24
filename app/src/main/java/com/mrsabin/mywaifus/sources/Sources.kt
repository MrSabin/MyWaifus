package com.mrsabin.mywaifus.sources

/**
 * Описание сайта-источника. Новые сайты добавляются сюда:
 * URL ленты + JS-экстрактор, который исполняется в WebView
 * на уже отрисованной странице и возвращает JSON.
 */
enum class SourceApi { BETTERWAIFU, AIBOORU, EHENTAI, CIVITAI }

data class Source(
    val id: String,
    val name: String,
    val exploreUrl: String,
    /** Префикс URL поста: postUrlPrefix + slug. */
    val postUrlPrefix: String,
    val api: SourceApi = SourceApi.BETTERWAIFU,
    /** JS со страницы ленты: карточки постов (id, img, url, title, author). */
    val exploreJs: String,
    /** JS со страницы поста: {images: [...], ageMin: n|null} — возраст поста в минутах. */
    val postJs: String,
)

private const val BW_EXPLORE_JS = """
(function(){
  // форсируем ленивую загрузку
  document.querySelectorAll('img[loading="lazy"]').forEach(function(i){ i.loading='eager'; });
  var posts={};
  function reg(id,url,img){
    if(!posts[id]) posts[id]={id:id,img:'',url:url,title:'',author:'',ageMin:null};
    if(img && !posts[id].img) posts[id].img=img;
  }
  // 1) картинки карточек: поднимаемся от img до ближайшего контейнера с post-ссылкой
  document.querySelectorAll('img').forEach(function(im){
    var src=im.currentSrc||im.src||'';
    if (src.indexOf('image.betterwaifu.com')<0) return;
    if (src.indexOf('/app/')>=0) return;
    var p=im;
    for (var k=0;k<7 && p;k++,p=p.parentElement){
      var pa=p.querySelectorAll ? p.querySelectorAll('a[href*="/post/"]') : [];
      if (pa.length){
        var m=(pa[0].getAttribute('href')||'').match(/post\/([A-Za-z0-9_-]+)/);
        if (m) {
          reg(m[1], pa[0].href.split('?')[0], src);
          if (posts[m[1]].ageMin==null) posts[m[1]].ageMin=ageOfContainer(p);
        }
        break;
      }
    }
  });
  // 2) заголовки: текстовые post-ссылки (без img внутри)
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a){
    if (a.querySelector('img')) return;
    var m=(a.getAttribute('href')||'').match(/post\/([A-Za-z0-9_-]+)/); if(!m) return;
    var t=(a.textContent||'').trim().replace(/\s+/g,' ');
    if (t && t.length>1 && posts[m[1]] && !posts[m[1]].title) posts[m[1]].title=t.split(' · ')[0];
  });
  // 2.5) пост-ссылки без картинок: создаем карточку с пустым img
  document.querySelectorAll('a[href*="/post/"]').forEach(function(a){
    if (a.querySelector('img')) return;
    var m=(a.getAttribute('href')||'').match(/post\/([A-Za-z0-9_-]+)/); if(!m) return;
    if (!posts[m[1]]) posts[m[1]]={id:m[1],img:'',url:a.href.split('?')[0],title:'',author:''};
  });
  // 3) авторы: от user-ссылки до ближайшего контейнера с post-ссылкой
  document.querySelectorAll('a[href*="/user/"]').forEach(function(a){
    var um=(a.getAttribute('href')||'').match(/user\/([^\/?#]+)/); if(!um) return;
    var name=decodeURIComponent(um[1]);
    var p=a;
    for (var k=0;k<7 && p;k++,p=p.parentElement){
      var pa=p.querySelectorAll ? p.querySelectorAll('a[href*="/post/"]') : [];
      if (pa.length){
        var m2=(pa[0].getAttribute('href')||'').match(/post\/([A-Za-z0-9_-]+)/);
        if (m2 && posts[m2[1]] && !posts[m2[1]].author) posts[m2[1]].author=name;
        break;
      }
    }
  });
  // 2.6) дата поста: time[datetime] или "N m/h/d ago" внутри контейнера карточки
  function cardContainer(el){
    var p=el;
    for (var k=0;k<8 && p;k++,p=p.parentElement){
      if (p.querySelectorAll && p.querySelectorAll('a[href*="/post/"]').length) return p;
    }
    return null;
  }
  function ageOfContainer(c){
    if (!c) return null;
    var t=c.querySelector('time[datetime]');
    if (t){
      var d=Date.parse(t.getAttribute('datetime'));
      if (!isNaN(d)) return Math.max(0, Math.round((Date.now()-d)/60000));
    }
    var m=(c.innerText||'').match(/(\d+)\s*(s|sec|m|min|h|hr|d|day|w|week|mo|month)s?\s+ago/i);
    if (m){
      var v=parseInt(m[1],10), u=m[2].toLowerCase().charAt(0);
      var k=u==='s'?0: u==='m'?1: u==='h'?60: u==='d'?1440: u==='w'?10080: 43200;
      return v*k;
    }
    return null;
  }
  var out=[];
  for (var id in posts){
    var c=posts[id];
    if (!c.img) continue;
    if (c.img.indexOf('/app/')>=0) continue;
    out.push({id:id,img:c.img,url:c.url,title:c.title,author:c.author,ageMin:c.ageMin});
  }
  var stats={postLinks:document.querySelectorAll('a[href*="/post/"]').length};
  return JSON.stringify({cards:out, postLinks:stats.postLinks});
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

private const val AIBOORU_EXPLORE_JS = """
(function(){
  var out=[];
  document.querySelectorAll('article[data-id]').forEach(function(a){
    var id=a.getAttribute('data-id');
    var im=a.querySelector('img');
    var link=a.querySelector('a[href*="/posts/"]');
    if (!id || !im) return;
    var src=im.currentSrc||im.src||'';
    if (!src) return;
    out.push({id:id,img:src,url:link?link.href:'',title:'',author:'',ageMin:null});
  });
  return JSON.stringify({cards:out, postLinks:out.length});
})()
"""

private const val AIBOORU_POST_JS = """
(function(){
  var imgs=[];
  var im=document.querySelector('img[src*="cdn.aibooru"]');
  var orig=document.querySelector('a[href*="cdn.aibooru"]');
  var src=orig ? orig.href : (im ? (im.currentSrc||im.src||'') : '');
  if (src) imgs.push(src);
  return JSON.stringify({images:imgs, ageMin:null});
})()
"""

private const val CIVITAI_EXPLORE_JS = """
(function(){
  // накапливаем карточки между опросами: лента виртуализирована и старые карточки
  // могут выпадать из DOM при прокрутке
  if(!window.__mwCivSeen) window.__mwCivSeen={};
  document.querySelectorAll('a[href*="/images/"]').forEach(function(a){
    var m=(a.getAttribute('href')||'').match(/\/images\/(\d+)/); if(!m) return;
    var id=m[1];
    var im=a.querySelector('img');
    var src=im ? (im.currentSrc||im.src||'') : '';
    if(!src){
      var bg=a.querySelector('[style*="image.civitai.com"]');
      if(bg){
        var bm=(bg.getAttribute('style')||'').match(/url\(["']?([^"')]+)["']?\)/);
        if(bm) src=bm[1];
      }
    }
    if(!src || src.indexOf('image.civitai.com')<0) return;
    src=src.replace(/\/width=\d+[^\/]*\//,'/original=true/');
    var card=window.__mwCivSeen[id];
    if(!card){
      card={id:id,img:src,url:a.href.split('?')[0],title:'Civitai #'+id,author:'',ageMin:null};
      window.__mwCivSeen[id]=card;
    } else if(src.indexOf('original=true')>=0 && card.img.indexOf('original=true')<0){
      card.img=src;
    }
  });
  var out=[];
  for(var k in window.__mwCivSeen) out.push(window.__mwCivSeen[k]);
  return JSON.stringify({cards:out, postLinks:out.length});
})()
"""

private const val CIVITAI_POST_JS = """
(function(){
  var imgs=[]; var seen={};
  document.querySelectorAll('img').forEach(function(im){
    var s=im.currentSrc||im.src||'';
    if(s.indexOf('image.civitai.com')<0) return;
    s=s.replace(/\/width=\d+[^\/]*\//,'/original=true/');
    if(!seen[s]){seen[s]=1;imgs.push(s);}
  });
  return JSON.stringify({images:imgs, ageMin:null});
})()
"""

val SOURCES = listOf(
    Source(
        id = "betterwaifu",
        name = "BetterWaifu",
        exploreUrl = "https://betterwaifu.com/explore?media=img&sort=newest",
        postUrlPrefix = "https://betterwaifu.com/post/",
        api = SourceApi.BETTERWAIFU,
        exploreJs = BW_EXPLORE_JS.trimIndent(),
        postJs = BW_POST_JS.trimIndent(),
    ),
    Source(
        id = "aibooru",
        name = "AIBooru",
        exploreUrl = "https://aibooru.download/posts",
        postUrlPrefix = "https://aibooru.download/posts/",
        api = SourceApi.AIBOORU,
        exploreJs = AIBOORU_EXPLORE_JS.trimIndent(),
        postJs = AIBOORU_POST_JS.trimIndent(),
    ),
    Source(
        id = "ehentai",
        name = "E-Hentai",
        exploreUrl = "https://e-hentai.org/tag/ai+generated",
        postUrlPrefix = "https://e-hentai.org/g/",
        api = SourceApi.EHENTAI,
        // E-Hentai разбирается напрямую (HTML/API), JS из WebView не нужен.
        exploreJs = "",
        postJs = "",
    ),
    Source(
        id = "civitai",
        name = "Civitai",
        exploreUrl = "https://civitai.com/images",
        postUrlPrefix = "https://civitai.com/images/",
        api = SourceApi.CIVITAI,
        exploreJs = CIVITAI_EXPLORE_JS.trimIndent(),
        postJs = CIVITAI_POST_JS.trimIndent(),
    ),
)
