package com.mrsabin.mywaifus.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mrsabin.mywaifus.data.AppDatabase
import com.mrsabin.mywaifus.data.DismissedEntity
import com.mrsabin.mywaifus.data.ImageEntity
import com.mrsabin.mywaifus.data.Prefs
import com.mrsabin.mywaifus.data.Status
import com.mrsabin.mywaifus.harvest.ApiPost
import com.mrsabin.mywaifus.harvest.ApiResult
import com.mrsabin.mywaifus.harvest.Harvester
import com.mrsabin.mywaifus.sources.SOURCES
import com.mrsabin.mywaifus.sources.SourceApi
import com.mrsabin.mywaifus.util.Downloader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Папка = один пост сайта (может содержать несколько изображений). */
data class FolderUi(
    val key: String,          // "site:postId"
    val site: String,
    val postId: String,
    val title: String,
    val author: String,
    val coverUrl: String,
    val postUrl: String,
    val images: List<ImageEntity>,
    val isNew: Boolean,
    val isUnrated: Boolean,
    val incomplete: Boolean = false,
    val totalImages: Int = 0,     // imageCount из API: 0 = неизвестно
) {
    val isFolder: Boolean get() = images.size > 1
}

/** Настройки сбора для выбранного сервиса. */
data class ServiceSettings(
    val useApi: Boolean = true,
    val useParser: Boolean = false,
    val apiAttempts: Int = 3,
    val civitaiTags: String = "",
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val dao = AppDatabase.get(app).dao()
    private val prefs = Prefs(app)
    private val appContext = app
    private val sessionStart = System.currentTimeMillis()

    val items: StateFlow<List<ImageEntity>> =
        dao.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Выбранная вкладка-сервис. По умолчанию первый источник. */
    val selectedSite = MutableStateFlow(SOURCES.first().id)

    val settings = MutableStateFlow(loadSettings(selectedSite.value))

    private fun loadSettings(site: String) = ServiceSettings(
        useApi = prefs.useApiFor(site),
        useParser = prefs.useParserFor(site),
        apiAttempts = prefs.apiAttemptsFor(site),
        civitaiTags = if (site == "civitai") prefs.civitaiTagsFor(site) else "",
    )

    val folders: StateFlow<List<FolderUi>> =
        combine(items, selectedSite) { list, site ->
            group(list.filter { it.site == site })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val newCount: StateFlow<Int> =
        combine(items, selectedSite) { list, site ->
            list.count { it.site == site && it.status == Status.NEW }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val unratedCount: StateFlow<Int> =
        combine(items, selectedSite) { list, site ->
            list.count { it.site == site && it.status == Status.UNRATED }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun selectSite(siteId: String) {
        if (selectedSite.value == siteId) return
        selectedSite.value = siteId
        settings.value = loadSettings(siteId)
        selected.value = emptySet()
        if (!busy.value) {
            detail.value = "Нажмите «Обновить», чтобы собрать новое из этого сервиса"
        }
    }

    private fun activeSourceExists(): Boolean =
        SOURCES.any { it.id == selectedSite.value }

    fun setUseApi(enabled: Boolean) {
        if (!activeSourceExists()) return
        val site = selectedSite.value
        val useParser = if (!enabled && !prefs.useParserFor(site)) true else prefs.useParserFor(site)
        prefs.setUseApiFor(site, enabled)
        prefs.setUseParserFor(site, useParser)
        settings.value = loadSettings(site)
    }

    fun setUseParser(enabled: Boolean) {
        if (!activeSourceExists()) return
        val site = selectedSite.value
        val useApi = if (!enabled && !prefs.useApiFor(site)) true else prefs.useApiFor(site)
        prefs.setUseParserFor(site, enabled)
        prefs.setUseApiFor(site, useApi)
        settings.value = loadSettings(site)
    }

    fun setApiAttempts(n: Int) {
        if (!activeSourceExists()) return
        val site = selectedSite.value
        prefs.setApiAttemptsFor(site, n)
        settings.value = loadSettings(site)
    }

    fun setCivitaiTags(value: String) {
        if (!activeSourceExists()) return
        val site = selectedSite.value
        prefs.setCivitaiTagsFor(site, value)
        settings.value = loadSettings(site)
    }

    val busy = MutableStateFlow(false)
    val detail = MutableStateFlow("Нажмите «Обновить», чтобы собрать свежие изображения")
    val progress = MutableStateFlow(0f)
    val selected = MutableStateFlow<Set<String>>(emptySet())
    val viewer = MutableStateFlow<FolderUi?>(null)

    init {
        // «При следующем входе то, что я не удалил и куда не заходил, остаётся,
        //  но тег изменяется на “не оценено”»
        viewModelScope.launch { dao.demoteNew(sessionStart) }
    }

    fun refresh() {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true
            selected.value = emptySet()
            try {
                val source = SOURCES.first { it.id == selectedSite.value }
                val firstRun = prefs.lastRefreshAtFor(source.id) == 0L
                progress.value = 0f
                detail.value = "Открываю ${source.name}…"

                val logs = mutableListOf<String>()

                val knownAll = dao.allIds() + dao.allDismissed()
                val knownPostKeys = knownAll
                    .mapNotNull {
                        val parts = it.split(":")
                        if (parts.size >= 2) "${parts[0]}:${parts[1]}" else null
                    }
                    .toSet()
                val maxPosts = if (firstRun) 600 else 1000

                val apiResult = fetchExplore(source, knownPostKeys, maxPosts, logs)
                val api: ApiResult = apiResult ?: return@launch

                val posts = api.posts
                if (posts.isEmpty()) {
                    detail.value = "Лента пуста или недоступна — отчёт: Download/mywaifus_debug.txt"
                    saveDebugReport(source, logs, api, emptyList())
                    return@launch
                }

                // Граница снапшота уже применена в Harvester: известный пост — стоп.
                val fresh = posts

                detail.value = "Лента: ${posts.size} постов (страниц: ${api.pagesFetched}, стоп: ${api.stoppedBy})"
                android.util.Log.i("MyWaifus", "api result: posts=${posts.size} pages=${api.pagesFetched} stopped=${api.stoppedBy}")

                val entities = mutableListOf<ImageEntity>()
                for (post in fresh) {
                    // В ленте только обложка; полный состав — кнопкой «Догрузить».
                    post.images.forEachIndexed { idx, url ->
                        entities += ImageEntity(
                            id = if (post.images.size == 1) "${source.id}:${post.slug}"
                                 else "${source.id}:${post.slug}:$idx",
                            site = source.id, postId = post.slug,
                            postUrl = post.postUrl.ifEmpty { source.postUrlPrefix + post.slug },
                            imageUrl = url, title = post.title, author = post.author,
                            addedAt = post.createdAtMs,
                            complete = true,
                            totalImages = maxOf(post.imageCount, post.images.size),
                        )
                    }
                }
                if (entities.isEmpty()) {
                    detail.value = "Постов найдено ${posts.size}, но без картинок — отчёт сохранён"
                    saveDebugReport(source, logs, api, posts)
                    return@launch
                }
                progress.value = 1f

                dao.demoteNew(sessionStart)
                dao.insertAll(entities)
                prefs.setLastRefreshAtFor(source.id, System.currentTimeMillis())
                detail.value = "Готово: новых папок ${entities.map { it.postId }.distinct().size}, изображений ${entities.size}"
                saveDebugReport(source, logs, api, posts, always = true)
            } catch (e: Exception) {
                detail.value = "Ошибка обновления: ${e.message}"
            } finally {
                busy.value = false
            }
        }
    }

    /** Имена/ID тегов Civitai из настроек → числовые ID (с кэшем в prefs). */
    private suspend fun resolveCivitaiTagIds(raw: String, logs: MutableList<String>): List<Long> {
        val tokens = raw.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val out = LinkedHashSet<Long>()
        for (token in tokens) {
            val asId = token.toLongOrNull()
            if (asId != null && asId > 0) {
                out.add(asId)
                continue
            }
            val key = token.lowercase()
            val cached = prefs.civitaiTagId(key) ?: Harvester.civitaiTagFallback(key)
            if (cached != null) {
                if (prefs.civitaiTagId(key) == null) prefs.setCivitaiTagId(key, cached)
                out.add(cached)
                continue
            }
            val found = Harvester.lookupCivitaiTagId(key)
            if (found != null) {
                prefs.setCivitaiTagId(key, found)
                out.add(found)
            } else {
                logs.add("civitai tag not found: $token")
            }
        }
        logs.add("civitai tags: \"$raw\" -> ${out.joinToString(",")}")
        return out.toList()
    }

    /**
     * Сбор ленты с учётом настроек API/парсера.
     * Возвращает null, если API недоступен после N попыток и парсер выключен.
     */
    private suspend fun fetchExplore(
        source: com.mrsabin.mywaifus.sources.Source,
        knownPostKeys: Set<String>,
        maxPosts: Int,
        logs: MutableList<String>,
    ): ApiResult? {
        val st = loadSettings(source.id)

        var civitaiTags: List<Long> = emptyList()
        if (source.api == SourceApi.CIVITAI) {
            civitaiTags = resolveCivitaiTagIds(st.civitaiTags, logs)
            if (st.civitaiTags.isNotBlank() && civitaiTags.isEmpty()) {
                val msg = "Civitai: теги не распознаны (${st.civitaiTags})"
                detail.value = msg
                saveDebugReport(source, logs, ApiResult(emptyList(), 0, "error", msg), emptyList())
                return null
            }
        }

        var api: ApiResult? = null
        var lastError = "API недоступен"

        if (st.useApi) {
            for (attempt in 1..st.apiAttempts) {
                detail.value = if (st.apiAttempts > 1)
                    "API ${source.name}: попытка $attempt/${st.apiAttempts}…"
                else "Открываю ${source.name} (API)…"
                val res = runCatching {
                    Harvester.harvestExplore(appContext, source, knownPostKeys, maxPosts, civitaiTags, { n ->
                        detail.value = "API ${source.name}: $n постов" +
                            if (st.apiAttempts > 1) " (попытка $attempt/${st.apiAttempts})" else ""
                    }, { l -> logs.add(l) })
                }.getOrNull()
                val ok = res != null && res.error == null && (res.posts.isNotEmpty() || res.stoppedBy != "error")
                if (ok) {
                    api = res
                    break
                }
                lastError = res?.error ?: "нет ответа"
                logs.add("api attempt $attempt/${st.apiAttempts} failed: $lastError")
                if (attempt < st.apiAttempts) delay(1500)
            }
            if (api == null) {
                if (!st.useParser) {
                    detail.value = "API ${source.name} недоступен после ${st.apiAttempts} попыток. " +
                        "Парсер отключён в настройках."
                    saveDebugReport(
                        source, logs,
                        ApiResult(emptyList(), 0, "error", "API недоступен после ${st.apiAttempts} попыток: $lastError"),
                        emptyList(),
                    )
                    return null
                }
                detail.value = "API недоступен после ${st.apiAttempts} попыток, запускаю парсер…"
            }
        }

        if (api == null) {
            if (!st.useParser) {
                detail.value = "Сбор отключён: включите API или парсер в настройках"
                return null
            }
            detail.value = "Читаю ленту парсером…"
            api = runCatching {
                Harvester.harvestExploreDom(appContext, source, knownPostKeys, maxPosts, civitaiTags, { n ->
                    detail.value = "Читаю ленту: $n"
                }, { l -> logs.add(l) })
            }.getOrDefault(ApiResult(emptyList(), 0, "error", "парсер не сработал"))
        }
        return api
    }

    /** Открыть папку: тег «new» снимается у всего поста (просмотр). */
    fun openFolder(f: FolderUi) {
        viewModelScope.launch { dao.markPostViewed(f.site, f.postId, System.currentTimeMillis()) }
        viewer.value = f
    }

    /**
     * Догрузка состава папки (для папок из быстрого сбора — только обложка).
     * Открывает пост-страницу, извлекает все картинки, дописывает в базу.
     */
    fun ensureComplete(f: FolderUi) {
        viewModelScope.launch {
            detail.value = "Собираю состав папки «${f.title.ifEmpty { f.postId }}»…"
            val source = SOURCES.first { it.id == f.site }
            val st = loadSettings(source.id)

            var full: ApiPost? = null
            if (st.useApi) {
                val attempts = st.apiAttempts
                for (attempt in 1..attempts) {
                    detail.value = if (attempts > 1)
                        "Состав папки (API, попытка $attempt/$attempts)…"
                    else "Собираю состав папки «${f.title.ifEmpty { f.postId }}»…"
                    full = runCatching {
                        Harvester.harvestPostApi(appContext, source, f.postId, f.postUrl) { done, total ->
                            detail.value = "Состав папки: $done/$total"
                        }
                    }.getOrNull()
                    if (full != null && full.images.isNotEmpty()) break
                    if (attempt < attempts) delay(1200)
                }
            }

            if (full == null || full.images.isEmpty()) {
                if (st.useParser) {
                    detail.value = "API недоступен, читаю пост парсером…"
                    val dom = runCatching {
                        Harvester.harvestPost(appContext, source, f.postUrl) { done, total ->
                            detail.value = "Парсер: состав папки $done/$total"
                        }
                    }.getOrNull()
                    if (dom != null && dom.images.isNotEmpty()) {
                        val existing = dao.postItems(f.site, f.postId).firstOrNull()
                        full = ApiPost(
                            id = f.postId,
                            slug = f.postId,
                            title = f.title.ifEmpty { "Без названия" },
                            createdAtMs = existing?.addedAt ?: System.currentTimeMillis(),
                            author = f.author,
                            images = dom.images,
                            imageCount = dom.images.size,
                        )
                    }
                } else {
                    detail.value = "API ${source.name} недоступен после ${st.apiAttempts} попыток. " +
                        "Парсер отключён в настройках."
                    return@launch
                }
            }

            if (full == null || full.images.isEmpty()) {
                detail.value = "Состав не ответил — попробуйте ещё раз"
                return@launch
            }
            val existing = dao.postItems(f.site, f.postId)
            val newRows = full.images.mapIndexed { idx, url ->
                ImageEntity(
                    id = if (full.images.size == 1) "${f.site}:${f.postId}"
                         else "${f.site}:${f.postId}:$idx",
                    site = f.site, postId = f.postId, postUrl = f.postUrl,
                    imageUrl = url, title = full.title, author = full.author,
                    status = Status.VIEWED, complete = true,
                    totalImages = maxOf(full.imageCount, full.images.size),
                    addedAt = existing.firstOrNull()?.addedAt ?: full.createdAtMs,
                    viewedAt = existing.firstOrNull()?.viewedAt ?: 0L,
                    downloaded = false,
                )
            }
            dao.insertAll(newRows)
            dao.markPostComplete(f.site, f.postId)
            // перечитать папку из базы и обновить просмотрщик живо
            viewer.value = buildFolder(dao.postItems(f.site, f.postId))
            detail.value = "Состав папки: ${full.images.size} изображений"
        }
    }

    fun closeViewer() {
        viewer.value = null
    }

    fun toggleSelect(f: FolderUi) {
        val cur = selected.value
        selected.value = if (f.key in cur) cur - f.key else cur + f.key
    }

    fun clearSelection() {
        selected.value = emptySet()
    }

    /** Удалить выбранные (папки целиком) из базы. */
    fun deleteSelected() {
        val keys = selected.value
        if (keys.isEmpty()) return
        viewModelScope.launch {
            dao.dismissAll(keys.map { DismissedEntity(it) })
            keys.forEach { key ->
                dao.deletePost(key.substringBefore(":"), key.substringAfter(":"))
            }
            selected.value = emptySet()
            detail.value = "Удалено из базы: ${keys.size} (возвращаться не будут)"
        }
    }

    /** Удалить одну папку (пост) из базы, напр. из просмотрщика. */
    fun deleteFolder(f: FolderUi) {
        viewModelScope.launch {
            dao.dismissAll(listOf(DismissedEntity(f.key)))
            dao.deletePost(f.site, f.postId)
            viewer.value = null
            detail.value = "Удалено из базы: «${f.title.ifEmpty { f.postId }}»"
        }
    }

    /** Убрать из базы всё, что не помечено как «new» — и запомнить в чёрный список. */
    fun cleanup() {
        viewModelScope.launch {
            val keys = dao.notNewKeys()
            dao.dismissAll(keys.map { DismissedEntity(it) })
            val n = dao.deleteNotNew()
            detail.value = "Очистка: удалено из базы $n (возвращаться не будут)"
        }
    }

    /** Скачать все изображения выбранных папок (прогресс в detail/progress). */
    fun download(foldersList: List<FolderUi>) {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true
            try {
                val rows = foldersList.flatMap { f ->
                    // у полной папки обложка-дубликат (id без ":idx") не нужна
                    if (f.images.size > 1) f.images.filter { it.id.count { c -> c == ':' } > 1 }
                    else f.images
                }.distinctBy { it.id }
                val total = rows.size
                if (total == 0) return@launch
                detail.value = "Скачиваю 0/$total…"
                progress.value = 0f
                var done = 0
                rows.forEach { item ->
                    val id = Downloader.enqueue(appContext, item.imageUrl, item.site, item.postId)
                    Downloader.waitAll(appContext, listOf(id)) { d, _ ->
                        if (d > 0) {
                            done += d
                            detail.value = "Скачиваю ${minOf(done, total)}/$total…"
                            progress.value = done.toFloat() / total
                        }
                    }
                    dao.markDownloaded(item.id)
                }
                detail.value = "Скачано: $total → Downloads/MyWaifus"
            } catch (e: Exception) {
                detail.value = "Ошибка скачивания: ${e.message}"
            } finally {
                busy.value = false
            }
        }
    }

    /** Диагностический отчёт: Download/mywaifus_debug.txt + копия в данных приложения. */
    private fun saveDebugReport(
        source: com.mrsabin.mywaifus.sources.Source,
        logs: List<String>,
        api: ApiResult,
        posts: List<ApiPost>,
        always: Boolean = false,
    ) {
        runCatching {
            val sb = StringBuilder()
            sb.appendLine("=== MyWaifus debug ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())} ===")
            sb.appendLine("exploreUrl: ${source.exploreUrl}")
            sb.appendLine("path=${if (api.usedFallback) "dom-fallback" else "api"} pages=${api.pagesFetched} " +
                "stopped=${api.stoppedBy} posts=${posts.size}")
            api.error?.let { sb.appendLine("error: $it") }
            sb.appendLine("first post: ${posts.firstOrNull()?.let { p ->
                "slug=${p.slug} date=${p.createdAtMs} imgs=${p.images.size}/${p.imageCount}"
            } ?: "нет"}")
            sb.appendLine("log:")
            logs.forEach { sb.appendLine("  $it") }
            val text = sb.toString()
            // копия в данных приложения (доступна всегда)
            appContext.getExternalFilesDir(null)?.let { d ->
                java.io.File(d, "mywaifus_debug.txt").writeText(text)
            }
            // копия в общий Download — прочитаем с телефона
            runCatching {
                val dl = java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "mywaifus_debug.txt"
                )
                dl.parentFile?.mkdirs()
                dl.writeText(text)
                dl.setReadable(true, false)
                dl.setWritable(true, false)
            }
        }
    }

    private fun group(list: List<ImageEntity>): List<FolderUi> =
        list.groupBy { it.site to it.postId }
            .map { (k, rows) -> buildFolder(rows) }
            .sortedByDescending { it.images.maxOf { r -> r.addedAt } }

    private fun buildFolder(rows: List<ImageEntity>): FolderUi {
        val first = rows.first()
        val hasNew = rows.any { it.status == Status.NEW }
        return FolderUi(
            key = "${first.site}:${first.postId}",
            site = first.site,
            postId = first.postId,
            title = first.title,
            author = first.author,
            coverUrl = first.imageUrl,
            postUrl = first.postUrl,
            images = rows,
            isNew = hasNew,
            isUnrated = !hasNew && rows.any { it.status == Status.UNRATED },
            incomplete = rows.any { !it.complete },
            totalImages = rows.firstOrNull()?.totalImages ?: 0,
        )
    }
}
