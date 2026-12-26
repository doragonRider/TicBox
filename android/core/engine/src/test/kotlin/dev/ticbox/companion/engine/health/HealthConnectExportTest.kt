package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
        val overlapping = sleep.copy(relatedPoints = sleep.relatedPoints.reversed() +
            point(HealthPointType.MOTION, "8", 1600, 2300, source))
        assertEquals(exported.stages, HealthConnectConverter.sleep(overlapping, setOf(HealthConnectCategory.SLEEP))?.stages)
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
        val points = listOf(
            fitnessPoint(1, 2000, "52.5", "13.4"), fitnessPoint(2, 3000, "200", "13.4"),
            fitnessPoint(3, 2000, "53", "14"), fitnessPoint(4, 5000, "53", "14"),
            fitnessPoint(5, 4000, "53", "14").copy(recordId = 2),
        )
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
    fun omittingRoutesNeverErasesAnExistingRoute() = runTest {
        val writer = MemoryWriter()
        val exporter = HealthConnectExporter(MemoryStore(), writer)
        val workout = HealthConnectExportRecord("source", "session", HealthConnectExportKind.EXERCISE, 1, 100)
        val routed = workout.copy(route = listOf(HealthConnectLocation(5, 12.0, 14.0)))
        assertEquals(1, exporter.export(listOf(workout)).inserted)
        assertEquals(1, exporter.export(listOf(routed)).updated)
        assertEquals(1, exporter.export(listOf(workout)).skipped)
        assertEquals(1, exporter.export(listOf(routed)).skipped)
        assertEquals(1, writer.updated.size)
        assertEquals(routed, writer.updated.single().single().record)
    }

    @Test
    fun retryAfterIncompleteInsertReusesClientIdsAndKeepsCompletedBatches() = runTest {
        val index = mutableMapOf<String, ExistingHealthConnectExport>()
        val store = object : HealthConnectExportStore {
            override suspend fun find(sourceKey: String, kind: HealthConnectExportKind, recordKey: String) =
                index[recordKey]
            override suspend fun save(sourceKey: String, kind: HealthConnectExportKind, recordKey: String,
                fingerprint: String, healthConnectId: String, version: Long) {
                index[recordKey] = ExistingHealthConnectExport(fingerprint, healthConnectId, version)
            }
        }
        val requests = mutableListOf<List<String>>()
        val writer = object : HealthConnectWriter {
            override suspend fun insert(items: List<HealthConnectWriteItem>): List<String> {
                val ids = items.map { it.clientRecordId }
                requests += ids
                return if (requests.size == 2) emptyList() else ids
            }
            override suspend fun update(items: List<HealthConnectWriteItem>) = error("unexpected update")
        }
        val exporter = HealthConnectExporter(store, writer)
        val records = (1..101).map { record(1).copy(recordKey = it.toString()) }
        assertFailsWith<IllegalArgumentException> { exporter.export(records) }
        assertEquals(100, index.size)
        assertEquals(HealthConnectExportSummary(inserted = 1, skipped = 100), exporter.export(records))
        assertEquals(requests[1], requests[2])
    }

    @Test
    fun engineRequiresPermissionBeforeWriting() = runTest {
        val settings = MemorySettings()
        val backend = FakeBackend()
        val engine = HealthConnectEngine(CoroutineScope(coroutineContext), OnePointRecords(), settings, MemoryStore(), backend)
        runCurrent()
        assertEquals(HealthConnectSyncPhase.DISABLED, engine.state.value.phase)
        engine.selectSource(source())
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

    @Test
    fun invalidSamplesDoNotPoisonTheBatch() {
        val categories = HealthConnectCategory.entries.toSet()
        for ((type, value) in listOf(HealthPointType.HEART_RATE to "301", HealthPointType.VO2MAX to "101",
                HealthPointType.DELTA_STEP to "1000001", HealthPointType.RESPIRATION_RATE to "1001",
                HealthPointType.TEMPERATURE to "200", HealthPointType.DELTA_DISTANCE to "NaN")) {
            assertNull(HealthConnectConverter.point(point(type, value, 1, 2), categories))
        }
        val heart = assertNotNull(HealthConnectConverter.point(point(HealthPointType.HEART_RATE, "80", 1, 2), categories))
        assertTrue(heart.samples.single().timeMillis in heart.startMillis until heart.endMillis)
    }

    @Test
    fun switchWatchDoesNotTransferConsentOrExportAnOldCompletion() = runTest {
        val settings = MemorySettings()
        val backend = FakeBackend().apply { granted = setOf("write") }
        val engine = HealthConnectEngine(this, OnePointRecords(), settings, MemoryStore(), backend)
        engine.selectSource(source())
        engine.setEnabled(true)
        engine.setIncludeRoutes(true)
        val other = source().copy(localUserId = "other")
        engine.selectSource(other)
        assertFalse(engine.state.value.settings.enabled)
        assertFalse(engine.state.value.settings.includeRoutes)
        engine.sync()
        engine.selectSource(source())
        assertTrue(engine.state.value.settings.enabled)
        engine.syncAfterWatch(other)
        assertEquals(0, backend.writer.insertCalls)
        engine.sync()
        assertEquals(1, backend.writer.insertCalls)
        assertTrue(settings.saved.keys.all { it.matches(Regex("[0-9a-f]{64}")) })
        engine.setCategory(HealthConnectCategory.WORKOUTS, false)
        assertFalse(engine.state.value.settings.includeRoutes)
        engine.selectSource(null)
        assertFalse(engine.state.value.hasSource)
        engine.close()
    }

    @Test
    fun revokingConsentOrClosingDuringReadStopsWrites() = runTest {
        for (action in listOf("disable", "routes", "category", "revoke", "switch", "close")) {
            val gate = CompletableDeferred<Unit>()
            val records = OnePointRecords().apply { beforeRead = { gate.await() } }
            val backend = FakeBackend().apply { granted = setOf("write") }
            val engine = HealthConnectEngine(this, records, MemorySettings(), MemoryStore(), backend)
            engine.selectSource(source())
            engine.setEnabled(true)
            engine.setIncludeRoutes(true)
            val syncing = launch { engine.sync() }
            runCurrent()
            engine.refreshPermissions()
            engine.sync()
            assertEquals(HealthConnectSyncPhase.SYNCING, engine.state.value.phase)
            when (action) {
                "disable" -> engine.setEnabled(false)
                "routes" -> engine.setIncludeRoutes(false)
                "category" -> engine.setCategory(HealthConnectCategory.ACTIVITY, false)
                "switch" -> engine.selectSource(null)
                "close" -> engine.close()
                "revoke" -> { backend.granted = emptySet(); engine.refreshPermissions() }
            }
            gate.complete(Unit)
            syncing.join()
            assertEquals(0, backend.writer.insertCalls, action)
            engine.close()
        }
    }

    @Test
    fun disabledExportAndEmptySelectionsNeverReadOrWrite() = runTest {
        val backend = FakeBackend().apply { granted = setOf("write") }
        val records = OnePointRecords().apply { beforeRead = { fail("unexpected archive read") } }
        val engine = HealthConnectEngine(this, records, MemorySettings(), MemoryStore(), backend)
        engine.selectSource(source())
        engine.sync()
        assertTrue(engine.state.value.requiredPermissions.isEmpty())
        engine.setEnabled(true)
        HealthConnectCategory.entries.forEach { engine.setCategory(it, false) }
        engine.sync()
        assertEquals(0, backend.writer.insertCalls)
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
        val saved = mutableMapOf<String, HealthConnectSettings>()
        override suspend fun load(sourceKey: String) = saved[sourceKey] ?: HealthConnectSettings()
        override suspend fun save(sourceKey: String, settings: HealthConnectSettings) { saved[sourceKey] = settings }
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
        var beforeRead: suspend () -> Unit = {}
        override suspend fun sources(): List<HealthRecordSource> = error("Never enumerate other devices")
        override suspend fun records(kind: HealthRecordKind, query: HealthRecordQuery) = error("unused")
        override suspend fun points(query: HealthPointQuery): HealthPointPage {
            assertEquals(source(), query.source)
            beforeRead()
            return HealthPointPage(listOf(point(HealthPointType.DELTA_STEP, "12", 1000, 2000)), null)
        }
        override suspend fun sleepRecords(query: HealthSleepQuery) = HealthSleepPage(emptyList(), null)
        override suspend fun fitnessRecords(query: HealthFitnessRecordQuery) = HealthFitnessRecordPage(emptyList(), null)
        override suspend fun fitnessPoints(query: HealthFitnessPointQuery) = error("unused")
        override fun close() = Unit
    }
}
