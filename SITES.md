# Сайты с похожим контентом (AI/аниме-галереи и booru)

Найдено 24.12.2026. Почти все — 18+, контент смешанный (AI + ручной), проверяй теги.

## Лучше всего подходят для приложения (есть API/теги)

- **Serika Booru** — https://serika.art/ · API: https://serika.art/api-docs
  Danbooru-подобный, ~4.4 млн постов, фильтр AI-контента, публичный REST API
  (нужен ключ, 60 запросов/мин).
- **Civitai Images** — https://civitai.com/images — *добавлен в приложение*
  Крупная AI-галерея; API `https://civitai.com/api/v1/images` отвечает,
  NSFW-фильтр учитывается.
- **Danbooru** — https://danbooru.donmai.us/posts?tags=ai-generated
  JSON API без ключа; тег `ai-generated` есть. Сайт формально запрещает
  загрузку полностью AI-работ.
- **Safebooru** — https://safebooru.org/index.php?page=post&s=list&tags=ai_generated
  JSON API без ключа; в основном SFW.
- **Gelbooru** — https://gelbooru.com/index.php?page=post&s=list&tags=ai_generated
  Тег есть; API требует `api_key` + `user_id`.
- **Rule34** — https://rule34.xxx/index.php?page=post&s=list&tags=ai_generated
  NSFW-booru; API с авторизацией/защитой (нужна регистрация на api.rule34.xxx).
- **Sankaku Complex** — https://www.sankakucomplex.com/?tags=ai-generated
  Есть API v2, нужны специальные заголовки.
- **Generated Gallery** — https://generatedgallery.com/style/anime
  Агрегатор именно AI-арта с промптами/моделями; простого публичного JSON API
  не найдено — только парсинг.

## AI-галереи/сообщества (скорее парсинг/WebView)

- **PixAI** — https://pixai.art/ — аниме-AI галерея и генератор.
- **SeaArt** — https://www.seaart.ai/ — AI-галерея и модели.
- **Chichi-pui** — https://chichi-pui.com/ — японский AI-only сайт, есть R-15/R-18.
- **Aipictors** — https://aipictors.com/ — японский AI-SNS, в т.ч. R-18.
- **Aura Moe AI** — https://auraniji.moe/ — R18 AI-иллюстрации.
- **Pornpen** — https://pornpen.art/ — взрослые AI-галереи/архив, публичного API нет.
- **Promptchan** — https://promptchan.com/ — взрослая AI-галерея.

## Бонус: аниме-API (не обязательно AI)

- **Waifu.im** — https://waifu.im/ · документация: https://docs.waifu.im/ — NSFW-фильтр.
- **Nekosia** — https://nekosia.cat/booru — API с safe/suggestive контентом.

## Вывод

Самые перспективные для следующего источника: **Serika**, **Civitai** и
**Safebooru/Danbooru** — у них уже готовые JSON-API и теги.
