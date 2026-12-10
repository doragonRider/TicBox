package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import java.security.MessageDigest

enum class HealthConnectExportKind {
    STEPS, DISTANCE, CALORIES, FLOORS, HEART_RATE, OXYGEN_SATURATION, RESPIRATORY_RATE, VO2MAX,
    BODY_TEMPERATURE, SLEEP, EXERCISE,
}

enum class HealthConnectSleepStage { UNKNOWN, AWAKE, LIGHT, DEEP, REM }

data class HealthConnectSample(val timeMillis: Long, val value: Double)
data class HealthConnectStage(val startMillis: Long, val endMillis: Long, val stage: HealthConnectSleepStage)
data class HealthConnectLocation(
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
)

data class HealthConnectExportRecord(
    val sourceKey: String,
    val recordKey: String,
    val kind: HealthConnectExportKind,
    val startMillis: Long,
    val endMillis: Long,
    val value: Double? = null,
    val count: Long? = null,
    val samples: List<HealthConnectSample> = emptyList(),
    val stages: List<HealthConnectStage> = emptyList(),
    val sportCode: Long? = null,
    val route: List<HealthConnectLocation> = emptyList(),
    val autoDetected: Boolean = true,
)

data class ExistingHealthConnectExport(
    val fingerprint: String,
    val healthConnectId: String,
    val version: Long,
)

interface HealthConnectExportStore {
    suspend fun find(
        sourceKey: String,
        kind: HealthConnectExportKind,
        recordKey: String,
    ): ExistingHealthConnectExport?

    suspend fun save(
        sourceKey: String,
        kind: HealthConnectExportKind,
        recordKey: String,
        fingerprint: String,
        healthConnectId: String,
        version: Long,
    )
}

data class HealthConnectWriteItem(
    val record: HealthConnectExportRecord,
    val clientRecordId: String,
    val healthConnectId: String?,
    val version: Long,
)

interface HealthConnectWriter {
    /** Returned Health Connect IDs are in exactly the same order as [items]. */
    suspend fun insert(items: List<HealthConnectWriteItem>): List<String>

    suspend fun update(items: List<HealthConnectWriteItem>)
}

data class HealthConnectExportSummary(
    val inserted: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
) {
    operator fun plus(other: HealthConnectExportSummary) = HealthConnectExportSummary(
        inserted + other.inserted, updated + other.updated, skipped + other.skipped,
    )
}

class HealthConnectExporter(
    private val store: HealthConnectExportStore,
    private val writer: HealthConnectWriter,
) {
    suspend fun export(records: List<HealthConnectExportRecord>): HealthConnectExportSummary {
        val inserts = mutableListOf<HealthConnectWriteItem>()
        val insertMetadata = mutableListOf<ExportMetadata>()
        val updates = mutableListOf<HealthConnectWriteItem>()
        val updateMetadata = mutableListOf<ExportMetadata>()
        var skipped = 0
        for (record in records) {
            val fingerprint = digest("content\u0000$record")
            val clientId = digest("client-v1\u0000${record.sourceKey}\u0000${record.kind}\u0000${record.recordKey}")
            val existing = store.find(record.sourceKey, record.kind, record.recordKey)
            if (existing?.fingerprint == fingerprint) {
                skipped++
                continue
            }
            val metadata = ExportMetadata(fingerprint, clientId, existing?.version?.plus(1) ?: 1)
            if (existing == null) {
                inserts += HealthConnectWriteItem(record, clientId, null, metadata.version)
                insertMetadata += metadata
            } else {
                updates += HealthConnectWriteItem(record, clientId, existing.healthConnectId, metadata.version)
                updateMetadata += metadata
            }
        }
        if (inserts.isNotEmpty()) {
            val ids = writer.insert(inserts)
            require(ids.size == inserts.size) { "Health Connect returned a different number of record IDs" }
            inserts.forEachIndexed { index, item ->
                val metadata = insertMetadata[index]
                store.save(item.record.sourceKey, item.record.kind, item.record.recordKey,
                    metadata.fingerprint, ids[index], metadata.version)
            }
        }
        if (updates.isNotEmpty()) {
            writer.update(updates)
            updates.forEachIndexed { index, item ->
                val metadata = updateMetadata[index]
                store.save(item.record.sourceKey, item.record.kind, item.record.recordKey,
                    metadata.fingerprint, checkNotNull(item.healthConnectId), metadata.version)
            }
        }
        return HealthConnectExportSummary(inserts.size, updates.size, skipped)
    }

    private data class ExportMetadata(val fingerprint: String, val clientId: String, val version: Long)

    companion object {
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

object HealthConnectConverter {
    fun point(point: HealthPointRecord, categories: Set<HealthConnectCategory>): HealthConnectExportRecord? {
        val type = point.type ?: return null
        val category = when (type) {
            HealthPointType.DELTA_STEP, HealthPointType.DELTA_DISTANCE, HealthPointType.DELTA_CALORIE,
            HealthPointType.CLIMBING_STAIRS -> HealthConnectCategory.ACTIVITY
            HealthPointType.HEART_RATE, HealthPointType.BLOOD_OXYGEN, HealthPointType.RESPIRATION_RATE,
            HealthPointType.VO2MAX, HealthPointType.TEMPERATURE -> HealthConnectCategory.VITALS
            else -> return null
        }
        if (category !in categories || point.deleted == true) return null
        val kind = when (type) {
            HealthPointType.DELTA_STEP -> HealthConnectExportKind.STEPS
            HealthPointType.DELTA_DISTANCE -> HealthConnectExportKind.DISTANCE
            HealthPointType.DELTA_CALORIE -> HealthConnectExportKind.CALORIES
            HealthPointType.CLIMBING_STAIRS -> HealthConnectExportKind.FLOORS
            HealthPointType.HEART_RATE -> HealthConnectExportKind.HEART_RATE
            HealthPointType.BLOOD_OXYGEN -> HealthConnectExportKind.OXYGEN_SATURATION
            HealthPointType.RESPIRATION_RATE -> HealthConnectExportKind.RESPIRATORY_RATE
            HealthPointType.VO2MAX -> HealthConnectExportKind.VO2MAX
            HealthPointType.TEMPERATURE -> HealthConnectExportKind.BODY_TEMPERATURE
        }
        val sourceKey = sourceKey(point.raw.source)
        val recordKey = point.raw.key
        val value = point.values.firstOrNull()?.decimal?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (value < 0) return null
        if (type == HealthPointType.BLOOD_OXYGEN && value > 100) return null
        if (type in setOf(HealthPointType.HEART_RATE, HealthPointType.RESPIRATION_RATE,
                HealthPointType.VO2MAX) && value <= 0) return null
        if (kind == HealthConnectExportKind.HEART_RATE) {
            val time = point.endMillis ?: point.startMillis ?: return null
            if (time == Long.MIN_VALUE) return null
            return HealthConnectExportRecord(sourceKey, recordKey, kind, time - 1, time,
                samples = listOf(HealthConnectSample(time, value)))
        }
        if (kind in setOf(HealthConnectExportKind.OXYGEN_SATURATION, HealthConnectExportKind.RESPIRATORY_RATE,
                HealthConnectExportKind.VO2MAX, HealthConnectExportKind.BODY_TEMPERATURE)) {
            val time = point.endMillis ?: point.startMillis ?: return null
            return HealthConnectExportRecord(sourceKey, recordKey, kind, time, time, value = value)
        }
        val start = point.startMillis ?: return null
        val end = point.endMillis ?: return null
        if (end <= start) return null
        return when (kind) {
            HealthConnectExportKind.STEPS -> HealthConnectExportRecord(sourceKey, recordKey, kind, start, end,
                count = value.toLong().takeIf { it > 0 } ?: return null)
            HealthConnectExportKind.DISTANCE, HealthConnectExportKind.CALORIES ->
                HealthConnectExportRecord(sourceKey, recordKey, kind, start, end, value = value)
            HealthConnectExportKind.FLOORS -> HealthConnectExportRecord(sourceKey, recordKey, kind, start, end,
                value = value / 3.0)
            else -> null
        }
    }

    fun sleep(record: HealthSleepRecord, categories: Set<HealthConnectCategory>): HealthConnectExportRecord? {
        if (HealthConnectCategory.SLEEP !in categories || record.deleted == true) return null
        val start = record.startMillis ?: return null
        val end = record.endMillis ?: return null
        if (end <= start) return null
        val stages = record.motionIntervals.mapNotNull { point ->
            val stage = when (point.motion?.state) {
                HealthMotionState.AWAKE -> HealthConnectSleepStage.AWAKE
                HealthMotionState.REM -> HealthConnectSleepStage.REM
                HealthMotionState.LIGHT_SLEEP -> HealthConnectSleepStage.LIGHT
                HealthMotionState.DEEP_SLEEP -> HealthConnectSleepStage.DEEP
                HealthMotionState.UNKNOWN, HealthMotionState.UNDEFINED -> HealthConnectSleepStage.UNKNOWN
                else -> null
            } ?: return@mapNotNull null
            val stageStart = point.startMillis ?: return@mapNotNull null
            val stageEnd = point.endMillis ?: return@mapNotNull null
            val clippedStart = maxOf(start, stageStart)
            val clippedEnd = minOf(end, stageEnd)
            if (clippedEnd <= clippedStart) null
            else HealthConnectStage(clippedStart, clippedEnd, stage)
        }
        return HealthConnectExportRecord(sourceKey(record.raw.source), record.raw.key, HealthConnectExportKind.SLEEP,
            start, end, stages = stages)
    }

    fun exercise(
        record: HealthFitnessRecord,
        points: List<HealthFitnessPoint>,
        categories: Set<HealthConnectCategory>,
        includeRoutes: Boolean,
    ): HealthConnectExportRecord? {
        if (HealthConnectCategory.WORKOUTS !in categories || record.deleted == true) return null
        val start = record.startMillis ?: return null
        val end = record.endMillis ?: return null
        if (end <= start) return null
        val route = if (includeRoutes) points.mapNotNull { point ->
            val time = point.timestampMillis ?: return@mapNotNull null
            if (time < start || time > end) return@mapNotNull null
            val latitude = point.latitudeDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 }
                ?: return@mapNotNull null
            val longitude = point.longitudeDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 }
                ?: return@mapNotNull null
            val altitude = point.elevationMetersDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() }
            HealthConnectLocation(time, latitude, longitude, altitude)
        }.sortedBy(HealthConnectLocation::timeMillis) else emptyList()
        return HealthConnectExportRecord(sourceKey(record.raw.source), record.raw.key, HealthConnectExportKind.EXERCISE,
            start, end, sportCode = record.typeCode, route = route, autoDetected = record.autoDetected != false)
    }

    fun sourceKey(source: HealthRecordSource): String = when (source) {
        is HealthRecordSource.LocalDevice -> "local:${source.localUserId}:${source.peer.value}"
        is HealthRecordSource.MobvoiCloud -> error("Cloud sources are not Health Connect inputs")
    }
}
