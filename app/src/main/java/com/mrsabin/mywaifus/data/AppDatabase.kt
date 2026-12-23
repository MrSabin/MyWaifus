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

    // Настройки сбора по сервису: API / парсер / число попыток API.
    fun useApiFor(site: String): Boolean = sp.getBoolean("use_api_$site", true)
    fun setUseApiFor(site: String, v: Boolean) {
        sp.edit().putBoolean("use_api_$site", v).apply()
    }

    fun useParserFor(site: String): Boolean = sp.getBoolean("use_parser_$site", false)
    fun setUseParserFor(site: String, v: Boolean) {
        sp.edit().putBoolean("use_parser_$site", v).apply()
    }

    fun apiAttemptsFor(site: String): Int =
        sp.getInt("api_attempts_$site", 3).coerceIn(1, 10)
    fun setApiAttemptsFor(site: String, v: Int) {
        sp.edit().putInt("api_attempts_$site", v.coerceIn(1, 10)).apply()
    }
}
