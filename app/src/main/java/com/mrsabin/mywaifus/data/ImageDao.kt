package com.mrsabin.mywaifus.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ImageDao {

    @Query("SELECT * FROM items ORDER BY addedAt DESC")
    fun all(): Flow<List<ImageEntity>>

    @Query("SELECT COUNT(*) FROM items WHERE status = :status")
    fun countByStatus(status: Int): Flow<Int>

    @Query("SELECT id FROM items")
    suspend fun allIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<ImageEntity>)

    /** NEW -> UNRATED для всего, что было добавлено до начала текущей сессии. */
    @Query("UPDATE items SET status = 1 WHERE status = 0 AND addedAt < :sessionStart")
    suspend fun demoteNew(sessionStart: Long)

    @Query("UPDATE items SET status = 2, viewedAt = :at WHERE site = :site AND postId = :postId AND status != 2")
    suspend fun markPostViewed(site: String, postId: String, at: Long)

    @Query("UPDATE items SET downloaded = 1 WHERE id = :id")
    suspend fun markDownloaded(id: String)

    @Query("DELETE FROM items WHERE site = :site AND postId = :postId")
    suspend fun deletePost(site: String, postId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDismissed(items: List<DismissedEntity>)

    @Query("SELECT id FROM dismissed")
    suspend fun allDismissed(): List<String>

    /** Убрать из базы всё, что не помечено как новое. */
    @Query("DELETE FROM items WHERE status != 0")
    suspend fun deleteNotNew(): Int

    @Query("SELECT * FROM items WHERE site = :site AND postId = :postId")
    suspend fun postItems(site: String, postId: String): List<ImageEntity>

    @Query("UPDATE items SET complete = 1 WHERE site = :site AND postId = :postId")
    suspend fun markPostComplete(site: String, postId: String)

    /** Обложка получает полную версию изображения (после догрузки состава). */
    @Query("UPDATE items SET imageUrl = :url WHERE id = :id")
    suspend fun updateImageUrl(id: String, url: String)

    /** Счётчик изображений поста (из API ленты, для значка «есть ещё»). */
    @Query("UPDATE items SET totalImages = :n WHERE site = :site AND postId = :postId")
    suspend fun updateTotalImages(site: String, postId: String, n: Int)

    @Query("SELECT id FROM dismissed")
    suspend fun dismissedIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun dismissAll(items: List<DismissedEntity>)

    /** Ключи постов, которые будут вычищены (чтобы занести их в чёрный список). */
    @Query("SELECT DISTINCT site || ':' || postId FROM items WHERE status != 0")
    suspend fun notNewKeys(): List<String>
}
