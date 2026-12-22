package com.mrsabin.mywaifus.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Статусы карточки. */
object Status {
    const val NEW = 0      // "new" — свежак с последнего обновления
    const val UNRATED = 1  // "не оценено" — осталось с прошлой сессии
    const val VIEWED = 2   // просмотрено — тег снят
}

/**
 * Изображение. Пост-«папка» при сборе записывается одной обложкой;
 * полный состав подтягивается при просмотре папки (тогда complete=1).
 */
@Entity(tableName = "items")
data class ImageEntity(
    @PrimaryKey val id: String,      // "betterwaifu:<postId>" или "betterwaifu:<postId>:<idx>"
    val site: String,
    val postId: String,
    val postUrl: String,
    val imageUrl: String,
    val title: String,
    val author: String,
    val status: Int = Status.NEW,
    val addedAt: Long = System.currentTimeMillis(),
    val viewedAt: Long = 0,
    val downloaded: Boolean = false,
    val complete: Boolean = true,    // false = в базе только обложка
    val totalImages: Int = 0,        // imageCount из API: 0/1 = одна, >1 = есть ещё
)

/** Чёрный список: удалённые/очищенные посты больше не показываются. */
@Entity(tableName = "dismissed")
data class DismissedEntity(
    @PrimaryKey val id: String,      // "site:postId"
    val dismissedAt: Long = System.currentTimeMillis(),
)
