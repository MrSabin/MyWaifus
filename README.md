# My waifus

Галерея свежих изображений с сайтов с ИИ-артами. Источники: [betterwaifu.com/explore](https://betterwaifu.com/explore?media=img&sort=newest), [aibooru.download](https://aibooru.download/), [e-hentai.org/tag/ai+generated](https://e-hentai.org/tag/ai+generated), [civitai.com/images](https://civitai.com/images).

## Как пользоваться

1. Открываете приложение → жмёте **«Обновить»**.
2. Приложение собирает обновления с момента последнего снапшота и показывает их галереей.
   Виден прогресс: «Читаю ленту…», «Папка 3/15: …», полоса прогресса.
3. Тап по карточке — просмотр (у постов с несколькими картинками — листание).
   Всё, что открыли, теряет тег **new**.
4. **Скачать** — картинка или вся папка сохраняются в `Downloads/MyWaifus`.
5. Неинтересное: долгий тап — режим выбора → один или несколько → **Удалить**.
6. Кнопка-«швабра» в шапке — убрать из базы всё, что **не** помечено «new».
   Шестерёнка рядом — настройки сервиса: для любого источника можно выбрать API/парсер и число попыток API.
7. При следующем входе всё оставшееся «new» становится **«не оценено»**.

## Сборка APK

APK собирается GitHub Actions автоматически:

- Артефакт — во вкладке **Actions → Build APK**.
- Готовый файл — в разделе **Releases → Latest build → MyWaifus.apk**.

Локально: `./gradlew assembleDebug`.

## Добавление новых сайтов

Каждый сайт — объект `Source` в `app/src/main/java/com/mrsabin/mywaifus/sources/Sources.kt`:
адрес ленты + JS-экстрактор, исполняемый во встроенном WebView (обход Vercel-челленджа
и прочих JS-защит — страница грузится как в обычном браузере).

## Технологии

Kotlin, Jetpack Compose, Room, Coil, DownloadManager. minSdk 29 (Android 10+).
