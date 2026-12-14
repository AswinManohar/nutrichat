package app.mealsy.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Room cache row storing serialized JSON payloads for `/habits/plan`,
 * `/habits/heatmap`, and `/routines` to enable instant stale-while-revalidate
 * reads on cold start and tab switches.
 */
@Entity(tableName = "habit_cache")
data class HabitCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payloadJson: String,
    val updatedAtMs: Long,
)

/** Room DAO for [HabitCacheEntity]. */
@Dao
interface HabitCacheDao {
    @Query("SELECT * FROM habit_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun get(key: String): HabitCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HabitCacheEntity)

    @Query("DELETE FROM habit_cache WHERE cacheKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM habit_cache")
    suspend fun clearAll()
}

/**
 * Abstraction over local habit cache persistence so [app.mealsy.data.repo.HabitsRepository]
 * can be unit-tested on the JVM without Robolectric while using Room in production.
 */
interface HabitCacheStore {
    suspend fun read(key: String): String?

    suspend fun write(
        key: String,
        payloadJson: String,
    )

    suspend fun delete(key: String)

    suspend fun clearAll()
}

/** Room-backed [HabitCacheStore] persisting snapshots into `mealsy-offline.db`. */
@Singleton
class RoomHabitCacheStore
    @Inject
    constructor(
        private val dao: HabitCacheDao,
    ) : HabitCacheStore {
        override suspend fun read(key: String): String? = dao.get(key)?.payloadJson

        override suspend fun write(
            key: String,
            payloadJson: String,
        ) {
            dao.upsert(
                HabitCacheEntity(
                    cacheKey = key,
                    payloadJson = payloadJson,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }

        override suspend fun delete(key: String) {
            dao.delete(key)
        }

        override suspend fun clearAll() {
            dao.clearAll()
        }
    }
