package dev.ticbox.companion.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class HealthConnectCategory { ACTIVITY, VITALS, SLEEP, WORKOUTS }

enum class HealthConnectAvailability { AVAILABLE, NOT_INSTALLED, UPDATE_REQUIRED, UNAVAILABLE }

enum class HealthConnectSyncPhase {
    DISABLED, IDLE, NEEDS_PERMISSION, SYNCING, COMPLETED, FAILED, UNAVAILABLE,
}

data class HealthConnectSettings(
    val enabled: Boolean = false,
    val categories: Set<HealthConnectCategory> = HealthConnectCategory.entries.toSet(),
    val includeRoutes: Boolean = false,
)

/** A run retains its initial settings even when the next sync is configured differently. */
class HealthConnectRun(val settings: HealthConnectSettings)

enum class HealthConnectChangeTiming { STOP_NOW, AFTER_SYNC }

data class HealthConnectState(
    val settings: HealthConnectSettings = HealthConnectSettings(),
    val initialized: Boolean = false,
    val running: HealthConnectRun? = null,
    val availability: HealthConnectAvailability = HealthConnectAvailability.UNAVAILABLE,
    val grantedPermissions: Set<String> = emptySet(),
    val requiredPermissions: Set<String> = emptySet(),
    val phase: HealthConnectSyncPhase = HealthConnectSyncPhase.DISABLED,
    val inserted: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    val rejected: Int = 0,
    val lastSyncAtMillis: Long? = null,
    val reason: String? = null,
)

/** Optional local Health Connect output. No cloud account, cloud write or background-read permission. */
interface HealthConnectClient {
    val state: StateFlow<HealthConnectState>

    suspend fun setEnabled(enabled: Boolean, timing: HealthConnectChangeTiming = HealthConnectChangeTiming.STOP_NOW)

    suspend fun setCategory(category: HealthConnectCategory, enabled: Boolean)

    suspend fun setIncludeRoutes(enabled: Boolean, timing: HealthConnectChangeTiming = HealthConnectChangeTiming.STOP_NOW)

    suspend fun refreshPermissions()

    suspend fun sync()

    companion object {
        val UNAVAILABLE: HealthConnectClient = object : HealthConnectClient {
            override val state = MutableStateFlow(HealthConnectState())
            override suspend fun setEnabled(enabled: Boolean, timing: HealthConnectChangeTiming) = Unit
            override suspend fun setCategory(category: HealthConnectCategory, enabled: Boolean) = Unit
            override suspend fun setIncludeRoutes(enabled: Boolean, timing: HealthConnectChangeTiming) = Unit
            override suspend fun refreshPermissions() = Unit
            override suspend fun sync() = Unit
        }
    }
}
