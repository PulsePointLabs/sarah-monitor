package com.pulsepointlabs.sarahmonitor.session

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** One recording. Summary fields are filled in when it ends (and refreshed when it's edited). */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val startTimeMs: Long,
    val endTimeMs: Long? = null,
    val notes: String = "",
    val averageHr: Double? = null,
    val minHr: Int? = null,
    val maxHr: Int? = null,
    val rmssdMs: Double? = null,
    val sdnnMs: Double? = null,
    val pnn50Percent: Double? = null,
    val hrvQuality: String? = null,
    val pelvicMaxKpa: Double? = null,
    val pelvicAverageKpa: Double? = null,
    val pelvicPulseCount: Int? = null,
    val pelvicLongestHoldS: Double? = null,
    val markerCount: Int = 0,
    /** Up to 48 comma-separated HR values for the list sparkline. */
    val hrSparkline: String = "",
    /** [SessionCategory] name; null for sessions recorded before categories existed. */
    val category: String? = null,
    /** JSON [SessionDetails]: check-ins, devices used, wrap-up and the linked video. */
    val details: String? = null
) {
    val durationMs: Long get() = (endTimeMs ?: System.currentTimeMillis()) - startTimeMs
    val active: Boolean get() = endTimeMs == null
}

/** One H10 heart-rate packet (about 1/s) with the rolling HRV and Load at that moment. */
@Entity(tableName = "hr_samples", indices = [Index("sessionId", "timestampMs")])
data class HrSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val timestampMs: Long,
    val bpm: Int,
    val rmssdMs: Double?,
    val sdnnMs: Double?,
    val pnn50Percent: Double?,
    val load: Int?,
    val contact: Boolean?,
    /** Estimated stress 0–100 (see StressEstimator); null before v4 or when unavailable. */
    val stress: Int? = null,
    /** Breathing rate (breaths/min): from the ECG (0.38+), else chest motion, else the RR intervals. */
    val breathsPerMin: Double? = null,
    /**
     * Chest-strap motion, milli-g. 0.38–0.48: 90th percentile of | |a| − 1000 | over 10 s (carried a 40–60 mg offset
     * from the strap's calibration). 0.49+: 10 s mean of the 1 Hz high-passed acceleration (gravity and breathing
     * taken out; still ≈ 3–12). Check the app version before comparing across versions.
     */
    val motionMg: Double? = null,
    /** Strokes per minute while stroking (chest accelerometer rhythm); null when not stroking. 0.38+. */
    val strokesPerMin: Double? = null,
    /** Rhythmic stroking motion going on. 0.38+. */
    val stroking: Boolean? = null,
    /** Breath held (ECG-derived respiration flat for 8 s+). 0.38+. */
    val breathHold: Boolean? = null,
    /** Where [breathsPerMin] came from: "chest" (0.49+), "ecg", "rr" or "mic". 0.38+. */
    val breathSource: String? = null,
    /** Posture from the strap: Upright, Reclined, Back, Right, Left, Front. 0.49+. */
    val posture: String? = null,
    /** Trunk angle from upright, degrees (0 upright, 90 flat). 0.49+. */
    val inclineDeg: Double? = null,
    /** Breathing depth from the chest wall, % of his usual in that posture. 0.49+. */
    val breathDepthPct: Int? = null
)

@Entity(tableName = "rr_samples", indices = [Index("sessionId", "timestampMs")])
data class RrEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val timestampMs: Long,
    val rawMs: Int,
    val cleanMs: Int?,
    val accepted: Boolean,
    val artifact: Boolean,
    val rejectionReason: String?
)

/**
 * CIVET pressure (about 10/s, every sample the sensor sends). [aboveRestKpa] is null until a rest level exists;
 * the rest in force is `pressureKpa - aboveRestKpa`. [quality] is a [com.pulsepointlabs.sarahmonitor.core.PressureQuality]
 * name (0.25.0+); null on older recordings.
 */
@Entity(tableName = "pelvic_samples", indices = [Index("sessionId", "timestampMs")])
data class PelvicSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val timestampMs: Long,
    val pressureKpa: Double,
    val aboveRestKpa: Double?,
    val holding: Boolean,
    val quality: String? = null
)

/**
 * Something that changed what a sensor's data means, recorded automatically: connection changes, calibration
 * (rest/reference captures, zeroing), logging on/off, suspected displacement, user resumes. Never entered by hand.
 */
@Entity(tableName = "sensor_events", indices = [Index("sessionId", "timestampMs")])
data class SensorEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val timestampMs: Long,
    /** "civet", "h10", "omron", "emg". */
    val device: String,
    val kind: String,
    val detail: String
)

/** EMG envelope from the Arduino/MyoWare: every sample at 100 Hz from 0.38 (25 Hz averages before). pct = % of the calibrated hold. */
@Entity(tableName = "emg_samples", indices = [Index("sessionId", "timestampMs")])
data class EmgSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val timestampMs: Long,
    val ch1: Double,
    val ch2: Double?,
    val pct1: Double?,
    val pct2: Double?
)

/** A block of H10 ECG: [timestamps] as int32 offsets from [startMs], [microvolts] as int32, little-endian. */
@Entity(tableName = "ecg_chunks", indices = [Index("sessionId", "startMs")])
data class EcgChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val startMs: Long,
    val endMs: Long,
    val sampleCount: Int,
    val data: ByteArray
)

/** A block of raw H10 accelerometer samples at full rate (0.38+): see [AccCodec]. */
@Entity(tableName = "acc_chunks", indices = [Index("sessionId", "startMs")])
data class AccChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val startMs: Long,
    val endMs: Long,
    val sampleCount: Int,
    val data: ByteArray
)

@Entity(tableName = "markers", indices = [Index("sessionId")])
data class MarkerEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val timestampMs: Long,
    /** Comma-separated types, e.g. "event,symptom". */
    val types: String,
    val label: String,
    val note: String = "",
    /** Self-reported check-in: how you feel, 1 (awful) – 5 (great). */
    val wellbeing: Int? = null,
    /** Self-reported stress, 0 (none) – 10 (extreme). */
    val selfStress: Int? = null,
    /** JSON: everything live at the moment it was marked (see EventSnapshot). Null for events added in review. */
    val snapshot: String? = null,
    /** Where the event came from ([EventSource] name); null = marked live during the recording. */
    val source: String? = null,
    /** End of a time range (null = a single moment). */
    val endTimeMs: Long? = null,
    /** How far off the time may be, ± seconds (null = exact / as pressed). */
    val uncertaintyS: Int? = null
)

/** When an event happened and how well that's known (edited in review). */
data class EventTiming(val startMs: Long, val endMs: Long?, val source: EventSource, val uncertaintyS: Int?) {
    companion object {
        fun of(m: MarkerEntity) = EventTiming(m.timestampMs, m.endTimeMs, EventSource.of(m.source), m.uncertaintyS)
    }
}

/** Where an event's time and content came from. Live presses and spoken notes are contemporaneous; the rest are not. */
enum class EventSource(val label: String, val retrospective: Boolean) {
    Live("Marked live", false),
    Recollection("From memory", true),
    Video("Video review", true),
    Observation("Direct observation", true),
    Notes("Written notes", true),
    SensorCandidate("Confirmed sensor candidate", true);

    companion object {
        fun of(name: String?): EventSource = entries.firstOrNull { it.name == name } ?: Live
    }
}

@Dao
interface SessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertSession(session: SessionEntity)
    @Query("SELECT * FROM sessions ORDER BY startTimeMs DESC") fun observeSessions(): Flow<List<SessionEntity>>
    @Query("SELECT * FROM sessions ORDER BY startTimeMs") suspend fun allSessions(): List<SessionEntity>
    @Query("SELECT * FROM sessions WHERE id = :id") fun observeSession(id: String): Flow<SessionEntity?>
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun getSession(id: String): SessionEntity?
    // Targeted updates, so editing one thing never writes back a stale copy of the rest of the row.
    @Query("UPDATE sessions SET details = :details WHERE id = :id") suspend fun setDetails(id: String, details: String?)
    @Query("UPDATE sessions SET notes = :notes WHERE id = :id") suspend fun setNotes(id: String, notes: String)
    @Query("UPDATE sessions SET title = :title WHERE id = :id") suspend fun setTitle(id: String, title: String)
    @Query("UPDATE sessions SET markerCount = :count WHERE id = :id") suspend fun setMarkerCount(id: String, count: Int)
    @Query("SELECT * FROM sessions WHERE endTimeMs IS NULL ORDER BY startTimeMs DESC LIMIT 1") suspend fun getActiveSession(): SessionEntity?
    @Query("SELECT * FROM sessions WHERE endTimeMs IS NOT NULL ORDER BY endTimeMs DESC LIMIT 1") suspend fun latestFinished(): SessionEntity?
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun deleteSession(id: String)
    /** The session that started just before [startMs] (for joining a session split by a restart). */
    @Query("SELECT * FROM sessions WHERE startTimeMs < :startMs ORDER BY startTimeMs DESC LIMIT 1") suspend fun sessionBefore(startMs: Long): SessionEntity?
    @Query("UPDATE hr_samples SET sessionId = :to WHERE sessionId = :from") suspend fun moveHr(from: String, to: String)
    @Query("UPDATE rr_samples SET sessionId = :to WHERE sessionId = :from") suspend fun moveRr(from: String, to: String)
    @Query("UPDATE pelvic_samples SET sessionId = :to WHERE sessionId = :from") suspend fun movePelvic(from: String, to: String)
    @Query("UPDATE sensor_events SET sessionId = :to WHERE sessionId = :from") suspend fun moveSensorEvents(from: String, to: String)
    @Query("UPDATE emg_samples SET sessionId = :to WHERE sessionId = :from") suspend fun moveEmg(from: String, to: String)
    @Query("UPDATE ecg_chunks SET sessionId = :to WHERE sessionId = :from") suspend fun moveEcg(from: String, to: String)
    @Query("UPDATE markers SET sessionId = :to WHERE sessionId = :from") suspend fun moveMarkers(from: String, to: String)
    /** Marks saved with the old "edge" type (now near climax). */
    @Query("SELECT * FROM markers WHERE types LIKE '%edge%'") suspend fun edgeMarkers(): List<MarkerEntity>

    @Insert suspend fun insertHr(rows: List<HrSampleEntity>)
    @Insert suspend fun insertRr(rows: List<RrEntity>)
    @Insert suspend fun insertPelvic(rows: List<PelvicSampleEntity>)
    @Insert suspend fun insertEcg(rows: List<EcgChunkEntity>)
    @Insert suspend fun insertEmg(rows: List<EmgSampleEntity>)
    @Insert suspend fun insertSensorEvents(rows: List<SensorEventEntity>)
    @Query("SELECT * FROM sensor_events WHERE sessionId = :id ORDER BY timestampMs, id") suspend fun getSensorEvents(id: String): List<SensorEventEntity>
    @Query("DELETE FROM sensor_events WHERE sessionId = :id") suspend fun deleteSensorEvents(id: String)
    @Query("SELECT * FROM emg_samples WHERE sessionId = :id ORDER BY timestampMs") suspend fun getEmg(id: String): List<EmgSampleEntity>
    @Query("DELETE FROM emg_samples WHERE sessionId = :id") suspend fun deleteEmg(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertMarker(marker: MarkerEntity)
    @Query("DELETE FROM markers WHERE id = :id") suspend fun deleteMarker(id: String)

    @Query("SELECT * FROM hr_samples WHERE sessionId = :id ORDER BY timestampMs") suspend fun getHr(id: String): List<HrSampleEntity>
    /** 0.58: when a session last got anything (beats, pressure, a note), to catch one left running. */
    @Query("SELECT MAX(t) FROM (SELECT MAX(timestampMs) AS t FROM hr_samples WHERE sessionId = :id UNION ALL SELECT MAX(timestampMs) FROM pelvic_samples WHERE sessionId = :id UNION ALL SELECT MAX(timestampMs) FROM markers WHERE sessionId = :id)")
    suspend fun lastDataAt(id: String): Long?
    @Query("SELECT * FROM rr_samples WHERE sessionId = :id ORDER BY timestampMs, id") suspend fun getRr(id: String): List<RrEntity>
    @Query("SELECT * FROM pelvic_samples WHERE sessionId = :id ORDER BY timestampMs") suspend fun getPelvic(id: String): List<PelvicSampleEntity>
    @Query("SELECT * FROM markers WHERE sessionId = :id ORDER BY timestampMs") suspend fun getMarkers(id: String): List<MarkerEntity>
    @Query("SELECT * FROM markers WHERE sessionId = :id ORDER BY timestampMs") fun observeMarkers(id: String): Flow<List<MarkerEntity>>
    @Query("SELECT * FROM ecg_chunks WHERE sessionId = :id AND endMs >= :fromMs AND startMs <= :toMs ORDER BY startMs")
    suspend fun getEcg(id: String, fromMs: Long, toMs: Long): List<EcgChunkEntity>
    @Query("SELECT COUNT(*) FROM ecg_chunks WHERE sessionId = :id") suspend fun ecgChunkCount(id: String): Int
    @Insert suspend fun insertAcc(rows: List<AccChunkEntity>)
    @Query("SELECT * FROM acc_chunks WHERE sessionId = :id AND endMs >= :fromMs AND startMs <= :toMs ORDER BY startMs")
    suspend fun getAcc(id: String, fromMs: Long, toMs: Long): List<AccChunkEntity>
    @Query("DELETE FROM acc_chunks WHERE sessionId = :id") suspend fun deleteAcc(id: String)
    @Query("UPDATE acc_chunks SET sessionId = :to WHERE sessionId = :from") suspend fun moveAcc(from: String, to: String)

    @Query("DELETE FROM hr_samples WHERE sessionId = :id") suspend fun deleteHr(id: String)
    @Query("DELETE FROM rr_samples WHERE sessionId = :id") suspend fun deleteRr(id: String)
    @Query("DELETE FROM pelvic_samples WHERE sessionId = :id") suspend fun deletePelvic(id: String)
    @Query("DELETE FROM ecg_chunks WHERE sessionId = :id") suspend fun deleteEcg(id: String)
    @Query("DELETE FROM markers WHERE sessionId = :id") suspend fun deleteMarkers(id: String)

    suspend fun deleteEverything(id: String) {
        deleteHr(id); deleteRr(id); deletePelvic(id); deleteEcg(id); deleteAcc(id); deleteEmg(id); deleteSensorEvents(id); deleteMarkers(id); deleteSession(id)
    }
}

@Database(
    entities = [SessionEntity::class, HrSampleEntity::class, RrEntity::class, PelvicSampleEntity::class, EcgChunkEntity::class, MarkerEntity::class, EmgSampleEntity::class, SensorEventEntity::class, AccChunkEntity::class],
    version = 9,
    exportSchema = false
)
abstract class SessionDatabase : RoomDatabase() {
    abstract fun dao(): SessionDao

    companion object {
        @Volatile private var instance: SessionDatabase? = null

        /**
         * 0.25.0: pressure quality per sample, sensor events, and retrospective event fields (source, range,
         * timing uncertainty). Additive only: existing rows keep their data, new columns are null.
         */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pelvic_samples` ADD COLUMN `quality` TEXT")
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `source` TEXT")
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `endTimeMs` INTEGER")
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `uncertaintyS` INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS `sensor_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` TEXT NOT NULL, `timestampMs` INTEGER NOT NULL, `device` TEXT NOT NULL, `kind` TEXT NOT NULL, `detail` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sensor_events_sessionId_timestampMs` ON `sensor_events` (`sessionId`, `timestampMs`)")
            }
        }

        /** 0.49.0: posture, trunk angle and breathing depth per second. Additive only. */
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `posture` TEXT")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `inclineDeg` REAL")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `breathDepthPct` INTEGER")
            }
        }

        /** 0.38.0: chest motion, stroking and breathing per second; raw accelerometer at full rate. Additive only. */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `motionMg` REAL")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `strokesPerMin` REAL")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `stroking` INTEGER")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `breathHold` INTEGER")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `breathSource` TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `acc_chunks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` TEXT NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `sampleCount` INTEGER NOT NULL, `data` BLOB NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_acc_chunks_sessionId_startMs` ON `acc_chunks` (`sessionId`, `startMs`)")
            }
        }

        /** 0.20.0: structured session details (check-ins, devices, wrap-up, video link). */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `details` TEXT")
            }
        }

        /** 0.15.0: snapshot of everything live when an event is marked. */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `snapshot` TEXT")
            }
        }

        /** 0.14.0: estimated stress + breathing per sample; check-in ratings on events. */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `stress` INTEGER")
                db.execSQL("ALTER TABLE `hr_samples` ADD COLUMN `breathsPerMin` REAL")
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `wellbeing` INTEGER")
                db.execSQL("ALTER TABLE `markers` ADD COLUMN `selfStress` INTEGER")
            }
        }

        /** 0.13.0: session category (general / sexual types / hybrid). */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `category` TEXT")
            }
        }

        /** 0.10.0: EMG samples. Existing sessions are kept. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `emg_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` TEXT NOT NULL, `timestampMs` INTEGER NOT NULL, `ch1` REAL NOT NULL, `ch2` REAL, `pct1` REAL, `pct2` REAL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_emg_samples_sessionId_timestampMs` ON `emg_samples` (`sessionId`, `timestampMs`)")
            }
        }
        fun get(context: Context): SessionDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, SessionDatabase::class.java, "sarah_monitor_sessions.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9)
                .build().also { instance = it }
        }
    }
}

/** Packs raw accelerometer samples (offset int32, x/y/z int16 milli-g; little-endian) into [AccChunkEntity.data]. */
object AccCodec {
    fun encode(startMs: Long, t: LongArray, x: IntArray, y: IntArray, z: IntArray): ByteArray {
        val b = java.nio.ByteBuffer.allocate(t.size * 10).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in t.indices) {
            b.putInt((t[i] - startMs).toInt())
            b.putShort(x[i].coerceIn(-32768, 32767).toShort()); b.putShort(y[i].coerceIn(-32768, 32767).toShort()); b.putShort(z[i].coerceIn(-32768, 32767).toShort())
        }
        return b.array()
    }

    /** (timestamps, x, y, z) in milli-g. */
    fun decode(c: AccChunkEntity): List<IntArray> {
        val b = java.nio.ByteBuffer.wrap(c.data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val n = c.data.size / 10
        val t = IntArray(n); val x = IntArray(n); val y = IntArray(n); val z = IntArray(n)
        for (i in 0 until n) { t[i] = b.getInt(); x[i] = b.getShort().toInt(); y[i] = b.getShort().toInt(); z[i] = b.getShort().toInt() }
        return listOf(t, x, y, z)
    }
}

/** Packs ECG samples into [EcgChunkEntity.data] and back. */
object EcgCodec {
    fun encode(startMs: Long, timestamps: LongArray, microvolts: IntArray): ByteArray {
        val buffer = java.nio.ByteBuffer.allocate(timestamps.size * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in timestamps.indices) {
            buffer.putInt((timestamps[i] - startMs).toInt())
            buffer.putInt(microvolts[i])
        }
        return buffer.array()
    }

    /** Returns (timestamps, microvolts). */
    fun decode(chunk: EcgChunkEntity): Pair<LongArray, IntArray> {
        val buffer = java.nio.ByteBuffer.wrap(chunk.data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val n = chunk.data.size / 8
        val ts = LongArray(n)
        val uv = IntArray(n)
        for (i in 0 until n) {
            ts[i] = chunk.startMs + buffer.getInt()
            uv[i] = buffer.getInt()
        }
        return ts to uv
    }
}
