package dev.iptv.player.download

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

object DlStatus {
    /** Waiting for its turn (or held back while a stream plays). */
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    /** Stopped by the user; resumes only when asked. */
    const val PAUSED = "PAUSED"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
}

/**
 * One movie or series episode saved for offline viewing. [id] = favorite key ("playlistId|TYPE|streamId"), so the
 * player, history and progress all find it with the ids they already use.
 */
@Entity(tableName = "download")
data class Download(
    @PrimaryKey val id: String,
    val playlistId: String,
    val streamId: String,
    /** ContentType name: MOVIE or SERIES (an episode). */
    val type: String,
    val title: String,
    val logo: String?,
    val url: String,
    /** Request headers the stream needs, "Name: value" lines. */
    val headers: String = "",
    val seriesId: String? = null,
    val seriesName: String? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val status: String = DlStatus.QUEUED,
    val filePath: String? = null,
    val bytes: Long = 0,
    /** Size reported by the server; 0 while unknown. */
    val totalBytes: Long = 0,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<Download>>

    @Query("SELECT * FROM download")
    suspend fun all(): List<Download>

    @Query("SELECT * FROM download WHERE id = :id")
    fun observe(id: String): Flow<Download?>

    @Query("SELECT * FROM download WHERE playlistId = :playlistId AND seriesId = :seriesId")
    fun observeSeries(playlistId: String, seriesId: String): Flow<List<Download>>

    @Query("SELECT * FROM download WHERE id = :id")
    suspend fun get(id: String): Download?

    /** Oldest waiting item first, so a season downloads in the order it was added. */
    @Query("SELECT * FROM download WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT 1")
    suspend fun nextQueued(): Download?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(d: Download)

    @Query("DELETE FROM download WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE download SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: String, error: String? = null)

    @Query("UPDATE download SET bytes = :bytes, totalBytes = :total WHERE id = :id")
    suspend fun setProgress(id: String, bytes: Long, total: Long)

    @Query("UPDATE download SET status = 'QUEUED' WHERE status = 'RUNNING'")
    suspend fun requeueRunning()

    @Query("UPDATE download SET status = 'PAUSED' WHERE status IN ('QUEUED', 'RUNNING')")
    suspend fun pauseAll()

    @Query("UPDATE download SET status = 'QUEUED', error = NULL WHERE status IN ('PAUSED', 'FAILED')")
    suspend fun resumeAll()
}

@Database(entities = [Download::class], version = 1, exportSchema = false)
abstract class DownloadDb : RoomDatabase() {
    abstract fun dao(): DownloadDao

    companion object {
        @Volatile private var instance: DownloadDb? = null

        fun get(context: Context): DownloadDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, DownloadDb::class.java, "downloads.db").build().also { instance = it }
        }
    }
}
