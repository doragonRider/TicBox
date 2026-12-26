package dev.ticbox.companion.platform.health

import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import dev.ticbox.companion.api.HealthConnectCategory
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.engine.health.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35])
class AndroidHealthConnectTest {
    private val app = RuntimeEnvironment.getApplication()
    private val base = HealthConnectExportRecord("source", "key", HealthConnectExportKind.EXERCISE, 1000, 2000)

    @Test fun requestsOnlySelectedWritesAndSeparatelyEnabledRoutes() {
        val backend = AndroidHealthConnectBackend(app)
        val workouts = HealthConnectSettings(true, setOf(HealthConnectCategory.WORKOUTS))
        val write = "android.permission.health.WRITE_"
        assertTrue(backend.requiredPermissions(HealthConnectSettings()).isEmpty())
        assertEquals(setOf(write + "EXERCISE"), backend.requiredPermissions(workouts))
        assertEquals(setOf(write + "EXERCISE", write + "EXERCISE_ROUTE"),
            backend.requiredPermissions(workouts.copy(includeRoutes = true)))
        val all = backend.requiredPermissions(HealthConnectSettings(enabled = true))
        assertEquals(11, all.size)
        assertTrue(write + "ACTIVE_CALORIES_BURNED" in all)
        assertFalse(write + "TOTAL_CALORIES_BURNED" in all)
        assertTrue(all.all { it.startsWith(write) })
        assertFalse(all.contains(write + "EXERCISE_ROUTE"))
        assertEquals(setOf(write + "SLEEP"), backend.requiredPermissions(
            HealthConnectSettings(true, setOf(HealthConnectCategory.SLEEP), includeRoutes = true)))
    }

    @Test fun sdkAcceptsEveryRecordTypeAndPreservesClientAndProviderIds() {
        for (kind in HealthConnectExportKind.entries) {
            val record = base.copy(kind = kind, count = 50, value = 10.0,
                samples = listOf(HealthConnectSample(1000, 70.0)),
                stages = listOf(HealthConnectStage(1000, 2000, HealthConnectSleepStage.LIGHT)))
            val item = HealthConnectWriteItem(record, "stable", null, 1)
            val sdk = healthConnectRecord(item)
            assertEquals("stable", sdk.metadata.clientRecordId)
            assertEquals(1L, sdk.metadata.clientRecordVersion)
            assertEquals("provider", healthConnectRecord(item.copy(healthConnectId = "provider")).metadata.id)
            if (sdk is HeartRateRecord) assertEquals(70, sdk.samples.single().beatsPerMinute)
        }
    }

    @Test fun sportTypesMatchTheWatchCatalogAndRoutesAreOptional() {
        for ((code, type) in mapOf(
            5L to ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
            64L to ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT,
            132L to ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
            133L to ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
            135L to ExerciseSessionRecord.EXERCISE_TYPE_HIKING,
            139L to ExerciseSessionRecord.EXERCISE_TYPE_BOXING,
            999L to ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT,
        )) {
            val item = HealthConnectWriteItem(base.copy(sportCode = code), "id", null, 1)
            val session = healthConnectRecord(item) as ExerciseSessionRecord
            assertEquals(type, session.exerciseType)
            assertIs<ExerciseRouteResult.NoData>(session.exerciseRouteResult)
            val route = listOf(HealthConnectLocation(1000, 10.0, 20.0))
            val routed = healthConnectRecord(item.copy(record = item.record.copy(route = route))) as ExerciseSessionRecord
            assertIs<ExerciseRouteResult.Data>(routed.exerciseRouteResult)
        }
    }

    @Test fun settingsAndExportIndexStayIsolatedAcrossRestarts() = runBlocking {
        val preferences = AndroidHealthConnectSettingsStore(app)
        val settings = HealthConnectSettings(enabled = true, includeRoutes = true)
        preferences.save("first", settings)
        assertEquals(settings, AndroidHealthConnectSettingsStore(app).load("first"))
        assertEquals(HealthConnectSettings(), preferences.load("second"))
        AndroidHealthConnectExportStore(app).use {
            it.save("first", base.kind, "key", "digest", "id", 1)
        }
        AndroidHealthConnectExportStore(app).use {
            assertNull(it.find("second", base.kind, "key"))
            assertEquals(ExistingHealthConnectExport("digest", "id", 1), it.find("first", base.kind, "key"))
        }
    }
}
