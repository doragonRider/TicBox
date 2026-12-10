package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class HealthConnectExportTest {
    @Test
    fun activityDeltasKeepTheirIntervalsAndUnits() {
        val point = point(HealthPointType.DELTA_STEP, "123.9", 1000, 5000)
        val exported = HealthConnectConverter.point(point, setOf(HealthConnectCategory.ACTIVITY))
        assertNotNull(exported)
        assertEquals(HealthConnectExportKind.STEPS, exported.kind)
        assertEquals(1000, exported.startMillis)
        assertEquals(5000, exported.endMillis)
        assertEquals(123, exported.count)
        val floors = HealthConnectConverter.point(point(HealthPointType.CLIMBING_STAIRS, "6", 1000, 5000),
            setOf(HealthConnectCategory.ACTIVITY))
        assertEquals(2.0, floors?.value)
        assertNull(HealthConnectConverter.point(point, setOf(HealthConnectCategory.VITALS)))
        assertNull(HealthConnectConverter.point(point(HealthPointType.DELTA_STEP, "0", 1000, 5000),
            setOf(HealthConnectCategory.ACTIVITY)))
    }

    @Test
    fun vitalsRejectInvalidValuesAndUseTheirSampleTime() {
        val heart = HealthConnectConverter.point(point(HealthPointType.HEART_RATE, "72", 1000, 2000),
            setOf(HealthConnectCategory.VITALS))
        assertEquals(HealthConnectExportKind.HEART_RATE, heart?.kind)
        assertEquals(HealthConnectSample(2000, 72.0), heart?.samples?.single())
        assertNull(HealthConnectConverter.point(point(HealthPointType.HEART_RATE, "-1", 1000, 2000),
            setOf(HealthConnectCategory.VITALS)))
        assertNull(HealthConnectConverter.point(point(HealthPointType.BLOOD_OXYGEN, "101", 1000, 2000),
            setOf(HealthConnectCategory.VITALS)))
        assertEquals(HealthConnectExportKind.OXYGEN_SATURATION,
            HealthConnectConverter.point(point(HealthPointType.BLOOD_OXYGEN, "98", 1000, 2000),
                setOf(HealthConnectCategory.VITALS))?.kind)
    }

    @Test
    fun sleepStagesAreClippedToTheSession() {
        val source = source()
        val raw = raw(source, "sleep", HealthRecordKind.SESSION, 1000, 5000)
        val sleep = HealthSleepRecord(raw, "session", "device", null, 100, 1000, 5000,
            null, null, listOf(
                point(HealthPointType.MOTION, "7", 500, 2500, source = source),
                point(HealthPointType.MOTION, "8", 2500, 4000, source = source),
                point(HealthPointType.MOTION, "9", 4000, 7000, source = source),
            ), HealthRecordReadStatus.AVAILABLE, emptySet())
        val exported = HealthConnectConverter.sleep(sleep, setOf(HealthConnectCategory.SLEEP))
        assertNotNull(exported)
        assertEquals(listOf(1000L, 2500L, 4000L), exported.stages.map { it.startMillis })
        assertEquals(listOf(2500L, 4000L, 5000L), exported.stages.map { it.endMillis })
        assertEquals(listOf(HealthConnectSleepStage.AWAKE, HealthConnectSleepStage.REM, HealthConnectSleepStage.LIGHT),
            exported.stages.map { it.stage })
    }

    @Test
    fun exerciseRoutesAreOptInAndCoordinatesValidated() {
        val raw = raw(source(), "exercise", HealthRecordKind.FITNESS_RECORD, 1000, 5000)
        val exercise = HealthFitnessRecord(
            raw = raw, id = 1, hash = null, typeCode = 0, targetTypeCode = null,
            targetValueDecimal = null, accountId = null, vendorSyncCode = null, deletedCode = null,
            startMillis = 1000, endMillis = 5000, timestampRaw = null, durationMillis = null,
            distanceMeters = null, calorieKcalDecimal = null, steps = null, averageHeartRateBpm = null,
            rawGroups = null, swimTripsDecimal = null, swimDistanceRaw = null, swimPoolLengthRaw = null,
            swimStrokeRaw = null, deviceId = null, sessionModeCode = null, maxElevationMetersDecimal = null,
            minElevationMetersDecimal = null, cumulativeUpMetersDecimal = null, cumulativeDownMetersDecimal = null,
            scoreDecimal = null, rawExtra = null, mode = HealthFitnessMode.LAND, swimming = null, land = null,
            groups = null, extra = HealthFitnessExtra(HealthFitnessExtraKind.NONE, null, emptyList()),
            sentinelColumns = emptySet(), unknownColumns = emptySet(), issues = emptySet(),
        )
        val points = listOf(fitnessPoint(1, 2000, "52.5", "13.4"), fitnessPoint(2, 3000, "200", "13.4"))
        val without = HealthConnectConverter.exercise(exercise, points, setOf(HealthConnectCategory.WORKOUTS), false)
        assertNotNull(without)
        assertTrue(without.route.isEmpty())
        val with = HealthConnectConverter.exercise(exercise, points, setOf(HealthConnectCategory.WORKOUTS), true)
        assertNotNull(with)
        assertEquals(1, with.route.size)
        assertEquals(52.5, with.route.single().latitude)
        assertNull(HealthConnectConverter.exercise(exercise, points, emptySet(), true))
    }

    @Test
    fun exporterInsertsSkipsAndUpdatesWithoutDuplicating() = runTest {
        val store = MemoryStore()
        val writer = MemoryWriter()
        val exporter = HealthConnectExporter(store, writer)
        val original = record(10)
        assertEquals(HealthConnectExportSummary(inserted = 1), exporter.export(listOf(original)))
        val inserted = writer.inserted.single().single()
        assertEquals(1, inserted.version)
        assertEquals(64, inserted.clientRecordId.length)
        assertEquals(HealthConnectExportSummary(skipped = 1), exporter.export(listOf(original)))
        assertEquals(HealthConnectExportSummary(updated = 1), exporter.export(listOf(record(11))))
        assertEquals("hc-1", writer.updated.single().single().healthConnectId)
        assertEquals(2, store.current?.version)
    }

    @Test
    fun engineRequiresPermissionBeforeWriting() = runTest {
        val settings = MemorySettings()
        val backend = FakeBackend()
        val engine = HealthConnectEngine(CoroutineScope(coroutineContext), OnePointRecords(), settings, MemoryStore(), backend)
        runCurrent()
        assertEquals(HealthConnectSyncPhase.DISABLED, engine.state.value.phase)
        engine.setEnabled(true)
        runCurrent()
        assertEquals(HealthConnectSyncPhase.NEEDS_PERMISSION, engine.state.value.phase)
        engine.sync()
        assertEquals(0, backend.writer.insertCalls)
        backend.granted = setOf("write")
        engine.sync()
        assertEquals(HealthConnectSyncPhase.COMPLETED, engine.state.value.phase)
        assertEquals(1, backend.writer.insertCalls)
        engine.close()
    }

    private fun point(
        type: HealthPointType,
        value: String,
        start: Long,
        end: Long,
        source: HealthRecordSource.LocalDevice = source(),
    ): HealthPointRecord {
        val raw = raw(source, type.code.toString(), HealthRecordKind.POINT, start, end)
        return HealthPointRecord(raw, null, null, null, type.code, start, end, null, null, value,
            listOf(HealthPointValue(0, value, value, HealthValueStatus.NUMBER)),
            if (type == HealthPointType.MOTION) HealthMotionTransition(value.toLong(), null) else null, emptySet())
    }

    private fun fitnessPoint(id: Long, time: Long, latitude: String, longitude: String) = HealthFitnessPoint(
        raw(source(), id.toString(), HealthRecordKind.FITNESS_POINT, time, time), id, 1, time, time,
        null, null, latitude, longitude, null, null, null, null, null, null, null, null, null, null,
        null, null, HealthFitnessMode.LAND, null, null, emptySet(), emptySet(), emptySet())

    private fun record(count: Long) = HealthConnectExportRecord("source", "record", HealthConnectExportKind.STEPS,
        1000, 2000, count = count)

    private fun source() = HealthRecordSource.LocalDevice("user", PeerAddress("00:11:22:33:44:55"))

    private fun raw(
        source: HealthRecordSource,
        key: String,
        kind: HealthRecordKind,
        start: Long,
        end: Long,
    ) = HealthRawRecord(source, kind, key, null, null, start, end, null, false, 0, "{}")

    private class MemoryStore : HealthConnectExportStore {
        var current: ExistingHealthConnectExport? = null
        override suspend fun find(sourceKey: String, kind: HealthConnectExportKind, recordKey: String) = current
        override suspend fun save(sourceKey: String, kind: HealthConnectExportKind, recordKey: String,
            fingerprint: String, healthConnectId: String, version: Long) {
            current = ExistingHealthConnectExport(fingerprint, healthConnectId, version)
        }
    }

    private class MemoryWriter : HealthConnectWriter {
        val inserted = mutableListOf<List<HealthConnectWriteItem>>()
        val updated = mutableListOf<List<HealthConnectWriteItem>>()
        val insertCalls: Int get() = inserted.size
        override suspend fun insert(items: List<HealthConnectWriteItem>): List<String> {
            inserted += items
            return items.map { "hc-1" }
        }
        override suspend fun update(items: List<HealthConnectWriteItem>) { updated += items }
    }

    private class MemorySettings : HealthConnectSettingsStore {
        var settings = HealthConnectSettings()
        override suspend fun load() = settings
        override suspend fun save(settings: HealthConnectSettings) { this.settings = settings }
    }

    private class FakeBackend : HealthConnectBackend {
        override val availability = HealthConnectAvailability.AVAILABLE
        var granted = emptySet<String>()
        val writer = MemoryWriter()
        override suspend fun grantedPermissions() = granted
        override fun requiredPermissions(settings: HealthConnectSettings) = setOf("write")
        override fun writer(): HealthConnectWriter = writer
    }

    private inner class OnePointRecords : HealthRecordsClient {
        override suspend fun sources(): List<HealthRecordSource> = listOf(source())
        override suspend fun records(kind: HealthRecordKind, query: HealthRecordQuery) = error("unused")
        override suspend fun points(query: HealthPointQuery) =
            HealthPointPage(listOf(point(HealthPointType.DELTA_STEP, "12", 1000, 2000)), null)
        override suspend fun sleepRecords(query: HealthSleepQuery) = HealthSleepPage(emptyList(), null)
        override suspend fun fitnessRecords(query: HealthFitnessRecordQuery) = HealthFitnessRecordPage(emptyList(), null)
        override suspend fun fitnessPoints(query: HealthFitnessPointQuery) = error("unused")
        override fun close() = Unit
    }
}
