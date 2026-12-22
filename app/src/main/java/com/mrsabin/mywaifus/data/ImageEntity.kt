package com.mrsabin.mywaifus.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Статусы карточки. */
object Status {
    const val NEW = 0      // "new" — свежак с последнего обновления
    const val UNRATED = 1  // "не оценено" — осталось с прошлой сессии
    const val VIEWED = 2   // просмотрено — тег снят
}

@Entity(tableName = "items")
data class ImageEntity(
    @PrimaryKey val id: String,      // "betterwaifu:<postId>"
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
)
