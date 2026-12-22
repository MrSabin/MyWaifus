package com.mrsabin.mywaifus.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mrsabin.mywaifus.data.AppDatabase
import com.mrsabin.mywaifus.data.DismissedEntity
import com.mrsabin.mywaifus.data.ImageEntity
import com.mrsabin.mywaifus.data.Prefs
import com.mrsabin.mywaifus.data.Status
import com.mrsabin.mywaifus.harvest.Card
import com.mrsabin.mywaifus.harvest.ExploreResult
import com.mrsabin.mywaifus.harvest.Harvester
import com.mrsabin.mywaifus.harvest.PostContent
import com.mrsabin.mywaifus.sources.SOURCES
import com.mrsabin.mywaifus.util.Downloader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
) {
    val isFolder: Boolean get() = images.size > 1
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val dao = AppDatabase.get(app).dao()
    private val prefs = Prefs(app)
    private val appContext = app
    private val sessionStart = System.currentTimeMillis()

    val items: StateFlow<List<ImageEntity>> =
        dao.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val folders: StateFlow<List<FolderUi>> =
        items.map { group(it) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val newCount: StateFlow<Int> = dao.countByStatus(Status.NEW)
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val unratedCount: StateFlow<Int> = dao.countByStatus(Status.UNRATED)
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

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
                val source = SOURCES.first()
                val firstRun = prefs.lastRefreshAt == 0L
                progress.value = 0f
                detail.value = "Открываю ${source.name}…"

                val timeline = mutableListOf<String>()
                val knownAll = dao.allIds() + dao.allDismissed()
                val known = knownAll.toSet()
                val knownPostKeys = knownAll
                    .mapNotNull {
                        // ключи постов: "site:postId" или "site:postId:idx"
                        val parts = it.split(":")
                        if (parts.size >= 2) "${parts[0]}:${parts[1]}" else null
                    }
                    .toSet()

                val result = Harvester.harvestExplore(appContext, source, { n ->
                    detail.value = "Читаю ленту, найдено изображений: $n"
                }, timeline, knownPostKeys, maxCards = if (firstRun) 300 else 1000)

                val cards = result.cards
                if (cards.isEmpty()) {
                    detail.value = "Лента пуста или недоступна — отчёт: Download/mywaifus_debug.txt"
                    saveDebugReport(source, result, timeline)
                    return@launch
                }

                // Быстрый сбор: папки записываем одной обложкой, полный состав
                // докачивается кнопкой «Догрузить папку». Пост-страницы не открываем.
                // Дополняем ленту постами из перехваченного JSON сайта:
                // в JSON все посты с датами, DOM отрисовал только часть.
                val byId = cards.associateBy { it.id }
                val merged = cards.toMutableList()
                result.captured.forEach { (key, cap) ->
                    if (byId.containsKey(key)) return@forEach
                    val img = cap.img ?: return@forEach
                    val url = cap.url ?: "https://betterwaifu.com/post/$key"
                    merged.add(Card(key, img, url, cap.title ?: "", "", null))
                }
                // сортируем по дате поста: новые сверху (даты из JSON)
                val mergedFinal = if (result.captured.isNotEmpty()) {
                    merged.sortedByDescending { card ->
                        result.captured[card.id]?.dateMs ?: card.ageMin?.let {
                            System.currentTimeMillis() - it * 60_000L
                        } ?: 0L
                    }
                } else merged
                android.util.Log.i("MyWaifus", "merge: dom=${cards.size} captured=${result.captured.size} merged=${merged.size}")

                // Граница снапшота: до первого известного (в базе или чёрном списке)
                val fresh = mutableListOf<Card>()
                for (card in mergedFinal) {
                    val k = "${source.id}:${card.id}"
                    if (k in known) break
                    fresh.add(card)
                }
                detail.value =
                    "Лента: ${mergedFinal.size}, новых: ${fresh.size}" +
                        (if (firstRun) " (первый сбор)" else "")
                if (fresh.isEmpty()) {
                    prefs.lastRefreshAt = System.currentTimeMillis()
                    saveDebugReport(
                        source, result, timeline,
                        extra = "dom=${cards.size} captured=${result.captured.size} merged=${mergedFinal.size} fresh=0",
                        always = true,
                    )
                    return@launch
                }

                val entities = mutableListOf<ImageEntity>()
                for (card in fresh) {
                    // дата поста: приоритет — JSON-трафик сайта, fallback — DOM
                    val capturedDate = result.captured[card.id]?.dateMs
                    val postTime = capturedDate
                        ?: card.ageMin?.let { System.currentTimeMillis() - it * 60_000L }
                        ?: System.currentTimeMillis()
                    entities += ImageEntity(
                        id = "${source.id}:${card.id}",
                        site = source.id, postId = card.id, postUrl = card.url,
                        imageUrl = card.img, title = card.title, author = card.author,
                        addedAt = postTime,
                        complete = false,
                    )
                }
                dao.demoteNew(sessionStart)
                dao.insertAll(entities)
                prefs.lastRefreshAt = System.currentTimeMillis()
                detail.value = "Готово: новых папок ${entities.size}"
                saveDebugReport(
                    source, result, timeline,
                    extra = "dom=${cards.size} captured=${result.captured.size} merged=${mergedFinal.size} " +
                        "fresh=${fresh.size} inserted=${entities.size} firstRun=$firstRun",
                    always = true,
                )
            } catch (e: Exception) {
                detail.value = "Ошибка обновления: ${e.message}"
            } finally {
                busy.value = false
            }
        }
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
        if (f.images.firstOrNull()?.complete != false) return
        viewModelScope.launch {
            detail.value = "Собираю состав папки «${f.title.ifEmpty { f.postId }}»…"
            val source = SOURCES.first { it.id == f.site }
            val post = runCatching {
                Harvester.harvestPost(appContext, source, f.postUrl)
            }.getOrDefault(PostContent(emptyList(), null))
            val imgs = post.images
            if (imgs.size > 1) {
                dao.insertAll(imgs.mapIndexed { idx, url ->
                    ImageEntity(
                        id = "${f.site}:${f.postId}:$idx",
                        site = f.site, postId = f.postId, postUrl = f.postUrl,
                        imageUrl = url, title = f.title, author = f.author,
                        status = Status.VIEWED, complete = true,
                    )
                })
                imgs.firstOrNull()?.let { dao.updateImageUrl("${f.site}:${f.postId}", it) }
            }
            dao.markPostComplete(f.site, f.postId)
            // перечитать папку из базы и обновить просмотрщик живо
            viewer.value = buildFolder(dao.postItems(f.site, f.postId))
            detail.value = "Состав папки: ${imgs.size} изображений"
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
        r: ExploreResult,
        timeline: List<String>,
        extra: String = "",
        always: Boolean = false,
    ) {
        runCatching {
            val sb = StringBuilder()
            sb.appendLine("=== MyWaifus debug ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())} ===")
            sb.appendLine("exploreUrl: ${source.exploreUrl}")
            sb.appendLine(extra)
            sb.appendLine("timeline:")
            timeline.forEach { sb.appendLine("  $it") }
            r.debugJson?.let { raw ->
                runCatching {
                    val j = Harvester.unquoteForDebug(raw)
                    val o = org.json.JSONObject(j)
                    sb.appendLine("url: ${o.optString("url")}")
                    sb.appendLine("title: ${o.optString("title")}")
                    sb.appendLine("readyState: ${o.optString("readyState")}")
                    sb.appendLine("cookieEnabled: ${o.optBoolean("cookieEnabled")}")
                    sb.appendLine("cookies: ${o.optString("cookies")}")
                    sb.appendLine("links: ${o.optInt("links")} postLinks: ${o.optInt("postLinks")} images: ${o.optInt("images")}")
                    sb.appendLine("bodyText: ${o.optString("bodyText").replace('\n', ' ')}")
                    sb.appendLine("firstImgs: " + o.optJSONArray("firstImgs")?.let { arr ->
                        (0 until arr.length()).mapNotNull { runCatching { arr.getString(it) }.getOrNull() }
                            .joinToString(" | ")
                    })
                }.onFailure { sb.appendLine("debug parse fail: ${it.message}") }
            } ?: sb.appendLine("debugJson: null (карточки были найдены)")
            sb.appendLine("captured posts: ${r.captured.size}")
            r.capturedUrls.take(20).forEach { sb.appendLine("api: $it") }
            r.sampleJson?.let { sb.appendLine("sample: $it") }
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
        )
    }
}
