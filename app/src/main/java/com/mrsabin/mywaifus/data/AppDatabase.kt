package com.mrsabin.mywaifus.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [ImageEntity::class, DismissedEntity::class], version = 4, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): ImageDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, AppDatabase::class.java, "mywaifus.db"
            )
                .fallbackToDestructiveMigration()
                .build().also { instance = it }
        }
    }
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("mywaifus", Context.MODE_PRIVATE)

    var lastRefreshAt: Long
        get() = sp.getLong("last_refresh", 0L)
        set(v) = sp.edit().putLong("last_refresh", v).apply()

    fun lastRefreshAtFor(site: String): Long = sp.getLong("last_refresh_$site", 0L)
    fun setLastRefreshAtFor(site: String, v: Long) {
        sp.edit().putLong("last_refresh_$site", v).apply()
    }
}
