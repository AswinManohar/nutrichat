package app.mealsy.data.offline

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.mealsy.data.local.HabitCacheDao
import app.mealsy.data.local.HabitCacheEntity

/** The app's local Room database: offline meal replay queue + habit cache. */
@Database(
    entities = [PendingLogEntity::class, HabitCacheEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class MealsyDb : RoomDatabase() {
    abstract fun pendingLogDao(): PendingLogDao

    abstract fun habitCacheDao(): HabitCacheDao

    companion object {
        /** Adds the `habit_cache` table without disturbing queued offline meal logs. */
        val MIGRATION_1_2: Migration =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `habit_cache` (
                            `cacheKey` TEXT NOT NULL,
                            `payloadJson` TEXT NOT NULL,
                            `updatedAtMs` INTEGER NOT NULL,
                            PRIMARY KEY(`cacheKey`)
                        )
                        """.trimIndent(),
                    )
                }
            }
    }
}
