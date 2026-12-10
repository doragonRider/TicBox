package dev.ticbox.companion.platform.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Temperature
import dev.ticbox.companion.api.HealthConnectAvailability
import dev.ticbox.companion.api.HealthConnectCategory
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.engine.health.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class AndroidHealthConnectBackend(context: Context) : HealthConnectBackend {
    private val context = context.applicationContext
    private val writer = AndroidHealthConnectWriter(this.context)
    override val availability: HealthConnectAvailability
        get() = try {
            when (HealthConnectClient.getSdkStatus(context)) {
                HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectAvailability.UPDATE_REQUIRED
                else -> HealthConnectAvailability.NOT_INSTALLED
            }
        } catch (_: Exception) {
            HealthConnectAvailability.UNAVAILABLE
        }

    override suspend fun grantedPermissions(): Set<String> = writer.client().permissionController.getGrantedPermissions()

    override fun requiredPermissions(settings: HealthConnectSettings): Set<String> = buildSet {
        if (HealthConnectCategory.ACTIVITY in settings.categories) {
            add(HealthPermission.getWritePermission(StepsRecord::class))
            add(HealthPermission.getWritePermission(DistanceRecord::class))
            add(HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class))
            add(HealthPermission.getWritePermission(FloorsClimbedRecord::class))
        }
        if (HealthConnectCategory.VITALS in settings.categories) {
            add(HealthPermission.getWritePermission(HeartRateRecord::class))
            add(HealthPermission.getWritePermission(OxygenSaturationRecord::class))
            add(HealthPermission.getWritePermission(RespiratoryRateRecord::class))
            add(HealthPermission.getWritePermission(Vo2MaxRecord::class))
            add(HealthPermission.getWritePermission(BodyTemperatureRecord::class))
        }
        if (HealthConnectCategory.SLEEP in settings.categories) add(HealthPermission.getWritePermission(SleepSessionRecord::class))
        if (HealthConnectCategory.WORKOUTS in settings.categories) {
            add(HealthPermission.getWritePermission(ExerciseSessionRecord::class))
            if (settings.includeRoutes) add(HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE)
        }
    }

    override fun writer(): HealthConnectWriter = writer
}

class AndroidHealthConnectWriter(private val context: Context) : HealthConnectWriter {
    private val healthConnect by lazy { HealthConnectClient.getOrCreate(context) }
    fun client(): HealthConnectClient = healthConnect

    override suspend fun insert(items: List<HealthConnectWriteItem>): List<String> =
        items.chunked(CHUNK_SIZE).flatMap { chunk ->
            healthConnect.insertRecords(chunk.map { healthConnectRecord(it) }).recordIdsList
        }

    override suspend fun update(items: List<HealthConnectWriteItem>) {
        items.chunked(CHUNK_SIZE).forEach { chunk ->
            healthConnect.updateRecords(chunk.map { healthConnectRecord(it) })
        }
    }

    private companion object { const val CHUNK_SIZE = 100 }
}

private fun healthConnectRecord(item: HealthConnectWriteItem): Record {
    val record = item.record
    val device = Device(Device.TYPE_WATCH, "Mobvoi", null)
    val id = item.healthConnectId
    val metadata = when {
        id != null && record.autoDetected -> Metadata.autoRecordedWithId(id, device)
        id != null -> Metadata.activelyRecordedWithId(id, device)
        record.autoDetected -> Metadata.autoRecorded(device, item.clientRecordId, item.version)
        else -> Metadata.activelyRecorded(device, item.clientRecordId, item.version)
    }
    val start = instant(record.startMillis)
    val end = instant(record.endMillis)
    return when (record.kind) {
        HealthConnectExportKind.STEPS -> StepsRecord(start, offset(start), end, offset(end),
            record.count?.takeIf { it > 0 } ?: error("Step count must be positive"), metadata)
        HealthConnectExportKind.DISTANCE -> DistanceRecord(start, offset(start), end, offset(end),
            Length.meters(record.value ?: 0.0), metadata)
        HealthConnectExportKind.CALORIES -> TotalCaloriesBurnedRecord(start, offset(start), end, offset(end),
            Energy.kilocalories(record.value ?: 0.0), metadata)
        HealthConnectExportKind.FLOORS -> FloorsClimbedRecord(start, offset(start), end, offset(end), record.value ?: 0.0, metadata)
        HealthConnectExportKind.HEART_RATE -> HeartRateRecord(start, offset(start), end, offset(end),
            record.samples.map { HeartRateRecord.Sample(instant(it.timeMillis), it.value.toLong()) }, metadata)
        HealthConnectExportKind.OXYGEN_SATURATION -> OxygenSaturationRecord(end, offset(end), Percentage(record.value ?: 0.0), metadata)
        HealthConnectExportKind.RESPIRATORY_RATE -> RespiratoryRateRecord(end, offset(end), record.value ?: 0.0, metadata)
        HealthConnectExportKind.VO2MAX -> Vo2MaxRecord(end, offset(end), metadata, record.value ?: 0.0)
        HealthConnectExportKind.BODY_TEMPERATURE -> BodyTemperatureRecord(end, offset(end), metadata,
            Temperature.celsius(record.value ?: 0.0))
        HealthConnectExportKind.SLEEP -> SleepSessionRecord(start, offset(start), end, offset(end), metadata,
            "TicWatch", null, record.stages.map {
                SleepSessionRecord.Stage(instant(it.startMillis), instant(it.endMillis), sleepStage(it.stage))
            })
        HealthConnectExportKind.EXERCISE -> exerciseRecord(record, start, end, metadata)
    }
}

private fun exerciseRecord(record: HealthConnectExportRecord, start: Instant, end: Instant, metadata: Metadata): ExerciseSessionRecord {
    val type = exerciseType(record.sportCode)
    if (record.route.isEmpty()) return ExerciseSessionRecord(start, offset(start), end, offset(end), metadata, type)
    val route = ExerciseRoute(record.route.map {
        ExerciseRoute.Location(instant(it.timeMillis), it.latitude, it.longitude,
            null, null, it.altitudeMeters?.let(Length::meters))
    })
    return ExerciseSessionRecord(start, offset(start), end, offset(end), metadata, type,
        "TicWatch", null, emptyList(), emptyList(), route)
}

private fun sleepStage(stage: HealthConnectSleepStage): Int = when (stage) {
    HealthConnectSleepStage.UNKNOWN -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
    HealthConnectSleepStage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
    HealthConnectSleepStage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
    HealthConnectSleepStage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
    HealthConnectSleepStage.REM -> SleepSessionRecord.STAGE_TYPE_REM
}

private fun instant(value: Long): Instant = Instant.ofEpochMilli(value)
private fun offset(value: Instant): ZoneOffset = ZoneId.systemDefault().rules.getOffset(value)

private fun exerciseType(code: Long?): Int = when (code) {
    0L, 5L, 6L, 7L, 132L -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
    2L -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL
    1L, 8L, 135L -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
    3L, 10L -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
    12L -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
    9L, 64L -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
    11L, 55L -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER
    13L -> ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE
    14L -> ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL
    15L -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
    17L, 107L, 108L, 109L -> ExerciseSessionRecord.EXERCISE_TYPE_ROCK_CLIMBING
    18L, 133L -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
    20L -> ExerciseSessionRecord.EXERCISE_TYPE_GYMNASTICS
    21L -> ExerciseSessionRecord.EXERCISE_TYPE_SOCCER
    22L -> ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL
    24L, 37L -> ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
    50L -> ExerciseSessionRecord.EXERCISE_TYPE_PILATES
    51L, 104L -> ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS
    52L -> ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON
    53L -> ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS
    54L, 110L, 136L -> ExerciseSessionRecord.EXERCISE_TYPE_SKATING
    56L -> ExerciseSessionRecord.EXERCISE_TYPE_TENNIS
    57L -> ExerciseSessionRecord.EXERCISE_TYPE_BASEBALL
    58L, 120L -> ExerciseSessionRecord.EXERCISE_TYPE_VOLLEYBALL
    59L -> ExerciseSessionRecord.EXERCISE_TYPE_CRICKET
    60L -> ExerciseSessionRecord.EXERCISE_TYPE_RUGBY
    61L, 97L -> ExerciseSessionRecord.EXERCISE_TYPE_ICE_HOCKEY
    62L -> ExerciseSessionRecord.EXERCISE_TYPE_DANCING
    77L -> ExerciseSessionRecord.EXERCISE_TYPE_ROWING
    96L -> ExerciseSessionRecord.EXERCISE_TYPE_GOLF
    98L -> ExerciseSessionRecord.EXERCISE_TYPE_SQUASH
    100L, 116L, 142L, 143L, 144L -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
    101L, 78L -> ExerciseSessionRecord.EXERCISE_TYPE_PADDLING
    102L -> ExerciseSessionRecord.EXERCISE_TYPE_SAILING
    103L -> ExerciseSessionRecord.EXERCISE_TYPE_SURFING
    119L -> ExerciseSessionRecord.EXERCISE_TYPE_WATER_POLO
    122L, 123L, 124L, 125L, 126L, 127L, 128L, 131L, 137L, 138L, 139L, 141L, 146L, 147L, 148L ->
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
    140L -> ExerciseSessionRecord.EXERCISE_TYPE_EXERCISE_CLASS
    129L -> ExerciseSessionRecord.EXERCISE_TYPE_ICE_SKATING
    154L -> ExerciseSessionRecord.EXERCISE_TYPE_SKIING
    156L -> ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AMERICAN
    157L -> ExerciseSessionRecord.EXERCISE_TYPE_FOOTBALL_AUSTRALIAN
    158L -> ExerciseSessionRecord.EXERCISE_TYPE_RACQUETBALL
    159L -> ExerciseSessionRecord.EXERCISE_TYPE_SOFTBALL
    160L, 161L -> ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING
    else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
}
