package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface HealthConnectSettingsStore {
    suspend fun load(): HealthConnectSettings
    suspend fun save(settings: HealthConnectSettings)
}

interface HealthConnectBackend {
    val availability: HealthConnectAvailability
    suspend fun grantedPermissions(): Set<String>
    fun requiredPermissions(settings: HealthConnectSettings): Set<String>
    fun writer(): HealthConnectWriter
}

class HealthConnectEngine(
    private val scope: CoroutineScope,
    private val records: HealthRecordsClient,
    private val settingsStore: HealthConnectSettingsStore,
    private val exportStore: HealthConnectExportStore,
    private val backend: HealthConnectBackend,
    private val diagnostics: DiagnosticSink = DiagnosticSink.NONE,
    private val clock: () -> Long = System::currentTimeMillis,
) : HealthConnectClient, AutoCloseable {
    private val mutableState = MutableStateFlow(HealthConnectState())
    override val state: StateFlow<HealthConnectState> = mutableState.asStateFlow()
    private val syncLock = Mutex()
    private val closed = AtomicBoolean()

    init {
        scope.launch {
            val settings = try { settingsStore.load() } catch (problem: Exception) {
                log("settings_restore_failed", problem)
                HealthConnectSettings()
            }
            mutableState.value = mutableState.value.copy(settings = settings)
            refreshPermissions()
        }
    }

    override suspend fun setEnabled(enabled: Boolean) = change { it.copy(enabled = enabled) }

    override suspend fun setCategory(category: HealthConnectCategory, enabled: Boolean) = change {
        it.copy(categories = if (enabled) it.categories + category else it.categories - category)
    }

    override suspend fun setIncludeRoutes(enabled: Boolean) = change { it.copy(includeRoutes = enabled) }

    private suspend fun change(update: (HealthConnectSettings) -> HealthConnectSettings) {
        alive()
        val current = mutableState.value.settings
        val next = update(current)
        if (next == current) return
        settingsStore.save(next)
        mutableState.value = mutableState.value.copy(settings = next)
        refreshPermissions()
    }

    override suspend fun refreshPermissions() {
        alive()
        val settings = mutableState.value.settings
        val required = backend.requiredPermissions(settings)
        val granted = if (backend.availability == HealthConnectAvailability.AVAILABLE)
            try { backend.grantedPermissions() } catch (problem: Exception) {
                log("permission_read_failed", problem)
                emptySet()
            } else emptySet()
        mutableState.value = mutableState.value.copy(
            availability = backend.availability,
            grantedPermissions = granted,
            requiredPermissions = required,
            phase = phase(settings, backend.availability, required, granted),
            reason = null,
        )
    }

    override suspend fun sync() {
        alive()
        refreshPermissions()
        val current = mutableState.value
        when (current.phase) {
            HealthConnectSyncPhase.DISABLED -> return
            HealthConnectSyncPhase.NEEDS_PERMISSION -> return
            HealthConnectSyncPhase.UNAVAILABLE -> return
            HealthConnectSyncPhase.SYNCING -> return
            else -> Unit
        }
        if (!syncLock.tryLock()) return
        mutableState.value = current.copy(phase = HealthConnectSyncPhase.SYNCING,
            inserted = 0, updated = 0, skipped = 0, reason = null)
        try {
            val exporter = HealthConnectExporter(exportStore, backend.writer())
            val settings = current.settings
            var summary = HealthConnectExportSummary()
            for (source in records.sources().filterIsInstance<HealthRecordSource.LocalDevice>()) {
                summary += exportSource(source, settings, exporter)
            }
            mutableState.value = mutableState.value.copy(phase = HealthConnectSyncPhase.COMPLETED,
                inserted = summary.inserted, updated = summary.updated, skipped = summary.skipped,
                lastSyncAtMillis = clock())
        } catch (cancelled: CancellationException) {
            mutableState.value = mutableState.value.copy(phase = HealthConnectSyncPhase.IDLE, reason = "cancelled")
            throw cancelled
        } catch (problem: Exception) {
            log("sync_failed", problem)
            mutableState.value = mutableState.value.copy(phase = HealthConnectSyncPhase.FAILED,
                reason = "sync_${problem.javaClass.simpleName}")
        } finally {
            syncLock.unlock()
        }
    }

    private suspend fun exportSource(
        source: HealthRecordSource.LocalDevice,
        settings: HealthConnectSettings,
        exporter: HealthConnectExporter,
    ): HealthConnectExportSummary {
        var summary = HealthConnectExportSummary()
        if (settings.categories.any { it == HealthConnectCategory.ACTIVITY || it == HealthConnectCategory.VITALS }) {
            var offset = 0
            do {
                val page = records.points(HealthPointQuery(source, offset = offset, limit = 200))
                summary += exporter.export(page.items.mapNotNull { HealthConnectConverter.point(it, settings.categories) })
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        if (HealthConnectCategory.SLEEP in settings.categories) {
            var offset = 0
            do {
                val page = records.sleepRecords(HealthSleepQuery(source, offset = offset, limit = 50))
                summary += exporter.export(page.items.mapNotNull { HealthConnectConverter.sleep(it, settings.categories) })
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        if (HealthConnectCategory.WORKOUTS in settings.categories) {
            var offset = 0
            do {
                val page = records.fitnessRecords(HealthFitnessRecordQuery(source, offset = offset, limit = 50))
                val converted = page.items.mapNotNull { record ->
                    val points = if (settings.includeRoutes) record.id?.let { fitnessPoints(source, it) } ?: emptyList()
                    else emptyList()
                    HealthConnectConverter.exercise(record, points, settings.categories, settings.includeRoutes)
                }
                summary += exporter.export(converted)
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        return summary
    }

    private suspend fun fitnessPoints(
        source: HealthRecordSource.LocalDevice,
        recordId: Long,
    ): List<HealthFitnessPoint> {
        val result = mutableListOf<HealthFitnessPoint>()
        var offset = 0
        do {
            val page = records.fitnessPoints(HealthFitnessPointQuery(source, recordId, offset = offset, limit = 200))
            result += page.items
            val next = page.nextOffset ?: break
            offset = next
        } while (true)
        return result
    }

    private fun phase(
        settings: HealthConnectSettings,
        availability: HealthConnectAvailability,
        required: Set<String>,
        granted: Set<String>,
    ): HealthConnectSyncPhase = when {
        !settings.enabled -> HealthConnectSyncPhase.DISABLED
        availability != HealthConnectAvailability.AVAILABLE -> HealthConnectSyncPhase.UNAVAILABLE
        !granted.containsAll(required) -> HealthConnectSyncPhase.NEEDS_PERMISSION
        else -> HealthConnectSyncPhase.IDLE
    }

    private fun log(event: String, problem: Exception) {
        runCatching {
            diagnostics.record(ProtocolDiagnostic("health_connect", event, DiagnosticSeverity.WARNING,
                details = mapOf("exception" to problem.javaClass.simpleName)))
        }
    }

    private fun alive() { check(!closed.get()) { "health_connect_closed" } }

    override fun close() { closed.set(true) }
}
