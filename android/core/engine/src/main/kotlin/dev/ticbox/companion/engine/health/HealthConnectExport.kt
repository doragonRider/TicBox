package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    val rejected: Int = 0,
) {
    operator fun plus(other: HealthConnectExportSummary) = HealthConnectExportSummary(
        inserted + other.inserted, updated + other.updated, skipped + other.skipped, rejected + other.rejected,
    )
}

class HealthConnectExporter(
    private val store: HealthConnectExportStore,
    private val writer: HealthConnectWriter,
) {
    suspend fun export(records: List<HealthConnectExportRecord>): HealthConnectExportSummary {
        // Persist each completed request before starting the next. A retry reuses the same
        // client ID even when the process stops between the provider write and local save.
        var result = HealthConnectExportSummary()
        for (batch in records.chunked(100)) {
            currentCoroutineContext().ensureActive()
            result += exportBatch(batch)
        }
        return result
    }

    private suspend fun exportBatch(records: List<HealthConnectExportRecord>): HealthConnectExportSummary {
        val inserts = mutableListOf<Pending>()
        val updates = mutableListOf<Pending>()
        var skipped = 0
        for (record in records) {
            val fingerprint = (if (record.route.isEmpty()) "" else ROUTED) + digest("content\u0000$record")
            val existing = store.find(record.sourceKey, record.kind, record.recordKey)
            // Health Connect interprets updating a routed session without its route as
            // deletion when Android still grants route access. Never infer deletion from
            // an opt-out, an incomplete watch sync, or an unavailable set of GPS fixes.
            if (existing?.fingerprint == fingerprint ||
                (record.route.isEmpty() && existing?.fingerprint?.startsWith(ROUTED) == true)) {
                skipped++
                continue
            }
            val clientId = digest("client-v1\u0000${record.sourceKey}\u0000${record.kind}\u0000${record.recordKey}")
            val item = HealthConnectWriteItem(record, clientId, existing?.healthConnectId, existing?.version?.plus(1) ?: 1)
            val target = if (existing == null) inserts else updates
            target += Pending(item, fingerprint)
        }
        return HealthConnectExportSummary(skipped = skipped) + write(inserts) + write(updates)
    }

    private data class Pending(val item: HealthConnectWriteItem, val fingerprint: String)

    // Only split a rejected record batch. Permission, quota, storage, and transport failures
    // must propagate. Never retry a successful provider write because local bookkeeping failed.
    private suspend fun write(batch: List<Pending>): HealthConnectExportSummary {
        if (batch.isEmpty()) return HealthConnectExportSummary()
        currentCoroutineContext().ensureActive()
        val items = batch.map { it.item }
        val inserting = items.first().healthConnectId == null
        val ids = try {
            if (inserting) writer.insert(items) else {
                writer.update(items)
                items.map { checkNotNull(it.healthConnectId) }
            }
        } catch (_: IllegalArgumentException) {
            if (batch.size == 1) return HealthConnectExportSummary(rejected = 1)
            val middle = batch.size / 2
            return write(batch.subList(0, middle)) + write(batch.subList(middle, batch.size))
        }
        require(ids.size == items.size && ids.all { it.isNotBlank() } && ids.distinct().size == ids.size) {
            "Invalid Health Connect record IDs"
        }
        batch.forEachIndexed { index, (item, fingerprint) ->
            store.save(item.record.sourceKey, item.record.kind, item.record.recordKey,
                fingerprint, ids[index], item.version)
        }
        return if (inserting) HealthConnectExportSummary(inserted = items.size)
            else HealthConnectExportSummary(updated = items.size)
    }

    companion object {
        private const val ROUTED = "route:"
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).toHexString()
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
        if (category !in categories || point.raw.deleted || point.deleted == true) return null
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
        val recordKey = HealthConnectExporter.digest(point.raw.key)
        val value = point.values.firstOrNull()?.decimal?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        // Match Health Connect's record constraints. One invalid value rejects a whole batch.
        val valid = when (kind) {
            HealthConnectExportKind.HEART_RATE -> value in 1.0..300.0
            HealthConnectExportKind.OXYGEN_SATURATION, HealthConnectExportKind.VO2MAX,
            HealthConnectExportKind.BODY_TEMPERATURE -> value > 0 && value <= 100
            HealthConnectExportKind.RESPIRATORY_RATE -> value > 0 && value <= 1000
            HealthConnectExportKind.FLOORS -> value in 0.0..3_000_000.0
            else -> value in 0.0..1_000_000.0
        }
        if (!valid) return null
        if (kind == HealthConnectExportKind.HEART_RATE) {
            val time = point.endMillis ?: point.startMillis ?: return null
            if (time == Long.MAX_VALUE) return null
            return HealthConnectExportRecord(sourceKey, recordKey, kind, time, time + 1,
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
        if (HealthConnectCategory.SLEEP !in categories || record.raw.deleted || record.deleted == true) return null
        val start = record.startMillis ?: return null
        val end = record.endMillis ?: return null
        if (end <= start) return null
        val stages = record.motionIntervals.mapNotNull { point ->
            if (point.raw.source != record.raw.source || point.raw.deleted || point.deleted == true) return@mapNotNull null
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
        }.sortedBy(HealthConnectStage::startMillis)
        // Clip overlapping transitions deterministically, without inventing stages in gaps.
        val ordered = mutableListOf<HealthConnectStage>()
        for (stage in stages) {
            val from = maxOf(ordered.lastOrNull()?.endMillis ?: start, stage.startMillis)
            if (from < stage.endMillis) ordered += stage.copy(startMillis = from)
        }
        return HealthConnectExportRecord(sourceKey(record.raw.source), HealthConnectExporter.digest(record.raw.key), HealthConnectExportKind.SLEEP,
            start, end, stages = ordered)
    }

    fun exercise(
        record: HealthFitnessRecord,
        points: List<HealthFitnessPoint>,
        categories: Set<HealthConnectCategory>,
        includeRoutes: Boolean,
    ): HealthConnectExportRecord? {
        if (HealthConnectCategory.WORKOUTS !in categories || record.raw.deleted || record.deleted == true) return null
        val start = record.startMillis ?: return null
        val end = record.endMillis ?: return null
        if (end <= start) return null
        val route = if (includeRoutes) points.mapNotNull { point ->
            val time = point.timestampMillis ?: return@mapNotNull null
            if (point.raw.source != record.raw.source || point.raw.deleted || record.id == null ||
                point.recordId != record.id || time < start || time >= end) return@mapNotNull null
            val latitude = point.latitudeDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 }
                ?: return@mapNotNull null
            val longitude = point.longitudeDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 }
                ?: return@mapNotNull null
            val altitude = point.elevationMetersDecimal?.toDoubleOrNull()?.takeIf { it.isFinite() }
            HealthConnectLocation(time, latitude, longitude, altitude)
        }.sortedBy(HealthConnectLocation::timeMillis).distinctBy(HealthConnectLocation::timeMillis) else emptyList()
        return HealthConnectExportRecord(sourceKey(record.raw.source), HealthConnectExporter.digest(record.raw.key), HealthConnectExportKind.EXERCISE,
            start, end, sportCode = record.typeCode, route = route, autoDetected = record.autoDetected != false)
    }

    fun sourceKey(source: HealthRecordSource): String = when (source) {
        is HealthRecordSource.LocalDevice -> HealthConnectExporter.digest("local:${source.localUserId}:${source.peer.value}")
        is HealthRecordSource.MobvoiCloud -> error("Cloud sources are not Health Connect inputs")
    }
}
