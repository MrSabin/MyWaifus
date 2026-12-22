package com.mrsabin.mywaifus.util

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.delay

/** Скачивание картинок через системный DownloadManager (в папку Downloads/MyWaifus). */
object Downloader {

    fun enqueue(context: Context, url: String, site: String, postId: String): Long {
        val base = url.substringAfterLast('/').substringBefore('?').ifEmpty { "image" }
        val name = "${site}_${postId}_$base"
        val mime = when {
            url.contains(".png", ignoreCase = true) -> "image/png"
            url.contains(".jpg", ignoreCase = true) || url.contains(".jpeg", ignoreCase = true) ->
                "image/jpeg"
            url.contains(".gif", ignoreCase = true) -> "image/gif"
            else -> "image/webp"
        }
        val req = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(name)
            setDescription("My waifus")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "MyWaifus/$name")
            setMimeType(mime)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
        }
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        return dm.enqueue(req)
    }

    /** Ждать завершения всех загрузок; onDone(готово, всего). */
    suspend fun waitAll(context: Context, ids: List<Long>, onDone: (Int, Int) -> Unit) {
        if (ids.isEmpty()) return
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val pending = ids.toMutableSet()
        while (pending.isNotEmpty()) {
            delay(500)
            val cursor = dm.query(DownloadManager.Query().setFilterById(*pending.toLongArray()))
            val finished = mutableSetOf<Long>()
            cursor?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val stIdx = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                while (c.moveToNext()) {
                    val st = c.getInt(stIdx)
                    if (st == DownloadManager.STATUS_SUCCESSFUL || st == DownloadManager.STATUS_FAILED) {
                        finished += c.getLong(idIdx)
                    }
                }
            }
            if (finished.isNotEmpty()) pending.removeAll(finished)
            onDone(ids.size - pending.size, ids.size)
        }
    }
}
