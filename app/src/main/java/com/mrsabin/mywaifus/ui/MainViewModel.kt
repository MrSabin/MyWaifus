package com.mrsabin.mywaifus.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mrsabin.mywaifus.data.AppDatabase
import com.mrsabin.mywaifus.data.ImageEntity
import com.mrsabin.mywaifus.data.Prefs
import com.mrsabin.mywaifus.data.Status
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
                // окно сбора: первый запуск — сутки, далее — с прошлого обновления (+1ч запас)
                val windowMin = if (firstRun) 1440L
                    else (System.currentTimeMillis() - prefs.lastRefreshAt) / 60000 + 60
                progress.value = 0f
                detail.value = "Открываю ${source.name}…"

                val timeline = mutableListOf<String>()
                val result = Harvester.harvestExplore(appContext, source, { n ->
                    detail.value = "Читаю ленту, найдено изображений: $n"
                }, timeline)
                val cards = result.cards
                if (cards.isEmpty()) {
                    detail.value = "Лента пуста или недоступна — отчёт: Download/mywaifus_debug.txt"
                    saveDebugReport(source, result, timeline)
                    return@launch
                }

                val known = dao.allIds().toSet()
                val fresh = cards.filter { "${source.id}:${it.id}" !in known }
                detail.value =
                    "Карточек в ленте: ${cards.size}, новых: ${fresh.size}" +
                        (if (firstRun) " (первый сбор: последние 24 часа)" else "")
                if (fresh.isEmpty()) {
                    prefs.lastRefreshAt = System.currentTimeMillis()
                    return@launch
                }

                val entities = mutableListOf<ImageEntity>()
                val total = fresh.size.coerceAtMost(60)
                var i = 0
                var stop = false
                for (card in fresh) {
                    if (stop || i >= total) break
                    i++
                    detail.value = "Папка $i/$total: «${card.title.ifEmpty { "без названия" }}»"
                    val post = runCatching {
                        Harvester.harvestPost(appContext, source, card.url)
                    }.getOrDefault(PostContent(emptyList(), null))

                    val ageMin = post.ageMin
                    if (ageMin != null && ageMin > windowMin) {
                        // лента отсортирована от новых к старым — дальше идут только старые
                        stop = true
                        if (entities.isEmpty() && !firstRun) {
                            detail.value = "Обновлений нет — проверено карточек: ${cards.size}"
                            prefs.lastRefreshAt = System.currentTimeMillis()
                            return@launch
                        }
                        break
                    }

                    val imgs = post.images.ifEmpty { listOf(card.img) }
                    imgs.forEachIndexed { idx, url ->
                        val id = if (imgs.size == 1) "${source.id}:${card.id}"
                        else "${source.id}:${card.id}:$idx"
                        entities += ImageEntity(
                            id = id, site = source.id, postId = card.id, postUrl = card.url,
                            imageUrl = url, title = card.title, author = card.author,
                        )
                    }
                    progress.value = i.toFloat() / total
                }

                if (entities.isNotEmpty()) {
                    dao.demoteNew(sessionStart)
                    dao.insertAll(entities)
                }
                prefs.lastRefreshAt = System.currentTimeMillis()
                detail.value = "Готово: добавлено изображений ${entities.size} (папок: $i)"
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
            keys.forEach { key ->
                dao.deletePost(key.substringBefore(":"), key.substringAfter(":"))
            }
            selected.value = emptySet()
            detail.value = "Удалено из базы: ${keys.size}"
        }
    }

    /** Удалить одну папку (пост) из базы, напр. из просмотрщика. */
    fun deleteFolder(f: FolderUi) {
        viewModelScope.launch {
            dao.deletePost(f.site, f.postId)
            viewer.value = null
            detail.value = "Удалено из базы: «${f.title.ifEmpty { f.postId }}»"
        }
    }

    /** Убрать из базы всё, что не помечено как «new». */
    fun cleanup() {
        viewModelScope.launch {
            val n = dao.deleteNotNew()
            detail.value = "Очистка: удалено из базы $n"
        }
    }

    /** Скачать все изображения выбранных папок (прогресс в detail/progress). */
    fun download(foldersList: List<FolderUi>) {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true
            try {
                val rows = foldersList.flatMap { it.images }.distinctBy { it.id }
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
    private fun saveDebugReport(source: com.mrsabin.mywaifus.sources.Source, r: ExploreResult, timeline: List<String>) {
        runCatching {
            val sb = StringBuilder()
            sb.appendLine("=== MyWaifus debug ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())} ===")
            sb.appendLine("exploreUrl: ${source.exploreUrl}")
            sb.appendLine("timeline:")
            timeline.forEach { sb.appendLine("  $it") }
            r.debugJson?.let { raw ->
                runCatching {
                    val j = if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"')
                        raw.substring(1, raw.length - 1) else raw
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
            .map { (k, rows) ->
                val first = rows.first()
                val hasNew = rows.any { it.status == Status.NEW }
                FolderUi(
                    key = "${k.first}:${k.second}",
                    site = k.first,
                    postId = k.second,
                    title = first.title,
                    author = first.author,
                    coverUrl = first.imageUrl,
                    postUrl = first.postUrl,
                    images = rows,
                    isNew = hasNew,
                    isUnrated = !hasNew && rows.any { it.status == Status.UNRATED },
                )
            }
            .sortedByDescending { it.images.maxOf { r -> r.addedAt } }
}
