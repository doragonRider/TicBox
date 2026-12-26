package dev.ticbox.companion.platform.health

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.ticbox.companion.engine.health.ExistingHealthConnectExport
import dev.ticbox.companion.engine.health.HealthConnectExportKind
import dev.ticbox.companion.engine.health.HealthConnectExportStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Hashes and provider IDs only; no health values, account IDs or route points are stored here. */
class AndroidHealthConnectExportStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "health-connect.sqlite", null, DB_VERSION),
    HealthConnectExportStore, AutoCloseable {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE exports (
                source_key TEXT NOT NULL,
                kind TEXT NOT NULL,
                record_key TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                health_connect_id TEXT NOT NULL,
                version INTEGER NOT NULL,
                PRIMARY KEY (source_key, kind, record_key)
            )""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("No health-connect migration from $oldVersion to $newVersion")
    }

    override suspend fun find(
        sourceKey: String,
        kind: HealthConnectExportKind,
        recordKey: String,
    ): ExistingHealthConnectExport? = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE,
            arrayOf(FINGERPRINT, HEALTH_CONNECT_ID, RECORD_VERSION),
            "$SOURCE_KEY=? AND $KIND=? AND $RECORD_KEY=?",
            arrayOf(sourceKey, kind.name, recordKey),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else ExistingHealthConnectExport(cursor.getString(0), cursor.getString(1), cursor.getLong(2))
        }
    }

    override suspend fun save(
        sourceKey: String,
        kind: HealthConnectExportKind,
        recordKey: String,
        fingerprint: String,
        healthConnectId: String,
        version: Long,
    ) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(SOURCE_KEY, sourceKey)
            put(KIND, kind.name)
            put(RECORD_KEY, recordKey)
            put(FINGERPRINT, fingerprint)
            put(HEALTH_CONNECT_ID, healthConnectId)
            put(RECORD_VERSION, version)
        }
        check(writableDatabase.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE) >= 0) {
            "health_connect_export_store_write_failed"
        }
    }

    override fun close() = super.close()

    private companion object {
        const val DB_VERSION = 1
        const val TABLE = "exports"
        const val SOURCE_KEY = "source_key"
        const val KIND = "kind"
        const val RECORD_KEY = "record_key"
        const val FINGERPRINT = "fingerprint"
        const val HEALTH_CONNECT_ID = "health_connect_id"
        const val RECORD_VERSION = "version"
    }
}
