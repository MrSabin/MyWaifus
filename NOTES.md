# MyWaifus — заметки по проекту (для будущих сессий)

Android-приложение: сбор свежих AI-картинок с betterwaifu.com, галерея папок-постов,
пометки new/не оценено, скачивание, удаление с «могильниками». APK собирает GitHub Actions.

## Как работает сбор (важно!)

1. **Единственный путь — JSON-API сайта из WebView.** Прямые запросы снаружи блокирует
   Vercel-челлендж (429 challenge). Схема: открыть explore-страницу в WebView (челлендж
   проходит сам, возрастной гейт — клик «Yes» через `gateJs`), затем `fetch()` из контекста
   страницы через `window.__bwApiFetch/__bwPostFetch` + `__bwApiResult` (Harvester.kt).
2. **Лента:** `GET /api/posts/explore?sortBy=newest&timePeriod=all&take=20&mediaType=img&cursor=…`
   → `{posts:[…], nextCursor}`. В посте: `id` (uuid), `slug` (короткий, в URL /post/<slug>),
   `title`, `createdAt` (ISO — настоящая дата поста!), `imageCount`, `user.username`,
   `images[]` — **только обложка**, даже при imageCount=21!
3. **Полный состав:** `GET /api/posts/<slug>` → `images[].image.imageUrl` (прямой CDN
   cdn.betterwaifu.com, без подписи). Вызывается только по кнопке «Догрузить» в папке.
4. **Граница снапшота:** страницы ленты читаются до первого поста, чей ключ
   `site:slug` есть в БД или чёрном списке (dismissed). Удалённое никогда не возвращается.
5. DOM-скрейпинг — запасной путь (harvestExploreDom), включается если API пуст.

## Второй источник: AIBooru (aibooru.download)

- Danbooru-совместимый JSON-API: `GET /posts.json?limit=20&page=N` (newest, без челленджа).
  Пост = одна картинка; `file_url` — оригинал (cdn.aibooru.download), `large_file_url` —
  fallback; `created_at` ISO; названия нет — берём character/artist/общие теги, автор —
  `tag_string_artist`. Одиночный пост: `GET /posts/<id>.json`. Читаем напрямую OkHttp
  (`SourceApi.AIBOORU`), DOM-скрейпинг — только запасной путь.
- Вкладки сервисов в шапке (вместо заголовка My waifus); галерея, счётчики и «Обновить»
  работают только для выбранного сервиса (`selectedSite` во ViewModel).
- **БД не мигрировали**: Room остаётся v4, `site` уже различает сервисы — существующая база
  сохраняется. `PostUrl` строится из `Source.postUrlPrefix`. prefs `last_refresh_<site>`.

## Третий источник: E-Hentai (e-hentai.org/tag/ai+generated)

- Ленты-API нет: список галерей — HTML, 25 галерей на страницу, пагинация по `#dnext`
  (`?next=<gid>`). В строке галереи: `gid/token`, `.glink` (название), `data-src`/`src`
  (обложка), `/uploader/` (автор), `N pages`, `#posted_<gid>` (UTC `yyyy-MM-dd HH:mm`).
- Официальный API: `POST https://api.e-hentai.org/api.php`
  `{"method":"gdata","gidlist":[[gid,"token"],...],"namespace":1}` → title/uploader/posted/
  filecount/thumb/tags (до 25 за запрос). `gtoken` не нужен — token есть в ленте.
- API-режим: HTML ленты для `gid/token` + метаданные из `gdata`; парсер: только HTML.
  Полный состав: `/g/<gid>/<token>/?p=N` (по 20 ссылок `/s/.../<gid>-<page>`), затем
  каждая `/s/...` → `<img id="img" src="...">` (полный CDN, до 4 запросов параллельно).
  Ссылки CDN `hath.network` работают без Referer, но `keystamp` временный — качать лучше
  сразу после «Догрузить».
- `ApiPost.postUrl` хранит полный URL галереи (в БД `postUrl`), `postId` = gid.

## Четвёртый источник: Civitai (civitai.com/images)

- Публичный API v1 без ключа: `GET https://civitai.com/api/v1/images?limit=100&nsfw=X&sort=Newest`
  → `{items:[{id,url,postId,username,baseModel,createdAt,type,nsfwLevel}], metadata.nextCursor}`;
  следующая страница — `&cursor=<nextCursor>`. `nsfw=X` отдаёт все уровни (None/Soft/Mature/X).
- Каждый элемент ленты — отдельное изображение (папка из одного, `slug` = id картинки);
  `type != "image"` (видео) пропускаем. Название — `baseModel` или `Civitai #<id>`,
  автор — `username`, URL поста — `https://civitai.com/images/<id>`.
- `url` (`image.civitai.com/.../original=true/...`) отдаёт 301 на `blobs-b2.civitai.com`;
  Coil и DownloadManager редирект следуют, Referer не нужен. `imageId` API не ищет —
  догрузка состава для Civitai не используется (всегда 1 картинка на папку).
- API-режим — OkHttp `SourceApi.CIVITAI`. Парсер — WebView `civitai.com/images`:
  `CIVITAI_EXPLORE_JS` накапливает карточки `a[href*="/images/<id>"]` в `window.__mwCivSeen`
  (лента виртуализирована), `CIVITAI_POST_JS` — запасной разбор страницы изображения.
- Фильтр тегов: `GET /api/v1/images?...&tags=<id1>,<id2>` — числовые ID тегов, логика «все
  указанные» (AND). В DOM-режиме — `https://civitai.com/images?tags=<id1>,<id2>`. Пустое
  поле настроек — без фильтра, по умолчанию `anime, woman` (ID 4 и 5133) — аниме-девушки,
  NSFW+SFW вперемешку. В настройках можно указать имена или готовые ID через запятую.
- Имена → ID: официальный `/api/v1/tags` даёт только теги моделей без ID, поэтому
  используется tRPC сайта `GET /api/trpc/tag.getAll?input={"json":{"limit":10,"entityType":
  ["Image"],"query":"<name>","include":["nsfwLevel"]}}` с `Referer: https://civitai.com/images`,
  `Origin: https://civitai.com` (без логина). Ответ — `result.data.json.items[{id,name}]`.
  Найденные ID кэшируются в prefs (`civitai_tag_id_<name>`), частые теги есть в
  `CIVITAI_TAG_FALLBACK`. Теги есть практически у всех изображений (проверено 396/396).

## Настройки (шестерёнка рядом с «метлой»)

- Для каждого сервиса (BetterWaifu, AIBooru, E-Hentai, Civitai): переключатели «Использовать API» /
  «Использовать парсер» и число попыток API (1–10, по умолчанию 3). Хранятся в prefs
  (`use_api_<site>`, `use_parser_<site>`, `api_attempts_<site>`). По умолчанию API вкл., парсер выкл.
- Для Civitai дополнительно поле «Теги Civitai» (`civitai_tags_civitai`, по умолчанию
  `anime, woman`): имена или ID через запятую, у изображения должны быть все теги;
  пустое поле — без фильтра.
- Если API недоступен после N попыток: при включённом парсере — переход на парсер; иначе
  сообщение об ошибке и остановка. Автопереход без включённого парсера запрещён.
- Настройки применяются и к «Обновить», и к «Догрузить».

## Ключевые решения

- **Быстрый сбор без автодогрузки** (решено 22.12): обновление = только лента; у папки
  с imageCount>1 значок «+N» на плитке; состав — кнопка «Догрузить» в просмотрщике.
  Автодогрузку всех постов юзер отверг («долго и не нужно»).
- Ключи картинок: одна картинка → `site:slug`, несколько → `site:slug:idx`. Обложка = 1-я.
- БД Room v4, `fallbackToDestructiveMigration` — смена версии СТИРАЕТ базу (сообщать юзеру).
  Поле `totalImages` = imageCount из API, признак «есть ещё».
- `Date.parse` ненадёжен для ISO в WebView — даты парсим в Kotlin (`Instant.parse`).
- `evaluateJavascript` возвращает JSON-строку — разворачивать `JSONTokener` (unquote).
- `break` нельзя внутри `?: run {}` / inline-lambda (Kotlin < 2.2). `ApiResult`/`ApiPost` —
  top-level в Harvester.kt, не `Harvester.ApiResult`.
- Каверы: оригинальные подписанные URL CDN не мутировать (ресайз-параметры ломают подпись).
- signConfig объявлять ДО buildTypes в build.gradle.kts; keystore: app/mywaifus.keystore,
  пароли mywaifus123, alias mywaifus — чтобы обновления ставились поверх.

## Цикл доставки APK

```
cd /root/Projects/MyWaifus && git add -A && git commit -m "…" && git push
gh run list --limit 1                        # запомнить run id
gh run watch <id> --exit-status …            # в фоне
# ПРОВЕРИТЬ status=success ДО скачивания (однажды скачали APK от failed-сборки)!
cd /tmp/opencode && gh release download latest --repo MrSabin/MyWaifus --pattern "MyWaifus.apk" --clobber
cp -f MyWaifus.apk /sdcard/Download/MyWaifus.apk
```

Типовые ошибки CI: одна ошибка компиляции Kotlin → `gh run view <id> --log-failed | grep -E "e: "`.

## Диагностика

- После КАЖДОГО обновления пишется `Download/mywaifus_debug.txt` (путь api/dom,
  страницы, стоп-причина, счётчики, первый пост). Файл, созданный приложением, из proot
  НЕ ЧИТАЕТСЯ (FUSE) — просить юзера скопировать в /root/Downloads или вставить текст.
- r.jina.ai как прокси к сайту: работает через раз (Vercel checkpoint / 429). Пробовать
  несколько раз, ответ начинается с "Title:" → отрезать до первого `{`.
- Логи также в Logcat: `adb logcat -s MyWaifus`.

## Что дальше (идеи)

- Новые сайты: добавить объект в Sources.kt (exploreUrl + при необходимости свой API-путь).
- Настройка «быстрый/полный сбор», если юзер передумает.
- Демо-режим «Догрузить» может иногда не ответить — кнопка повторная, это норм.
