package dev.ticbox.companion.engine.health

import dev.ticbox.companion.api.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    private val changes = Mutex()
    private val closed = AtomicBoolean()
    @Volatile private var active: Job? = null

    init {
        scope.launch { refreshPermissions() }
    }

    // Also called by commands in case a manual or automatic sync races service startup.
    private suspend fun loadLocked() {
        if (state.value.initialized) return
        val settings = try {
            settingsStore.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            log("settings_restore_failed", problem)
            HealthConnectSettings()
        }
        mutableState.value = HealthConnectState(settings = settings, initialized = true)
    }

    override suspend fun setEnabled(enabled: Boolean, timing: HealthConnectChangeTiming) = change(timing) {
        it.copy(enabled = enabled, includeRoutes = enabled && it.includeRoutes)
    }

    override suspend fun setCategory(category: HealthConnectCategory, enabled: Boolean) = change {
        val next = if (enabled) it.categories + category else it.categories - category
        it.copy(categories = next, includeRoutes = it.includeRoutes && HealthConnectCategory.WORKOUTS in next)
    }

    override suspend fun setIncludeRoutes(enabled: Boolean, timing: HealthConnectChangeTiming) = change(timing) {
        it.copy(includeRoutes = enabled && it.enabled && HealthConnectCategory.WORKOUTS in it.categories)
    }

    private suspend fun change(
        timing: HealthConnectChangeTiming = HealthConnectChangeTiming.STOP_NOW,
        update: (HealthConnectSettings) -> HealthConnectSettings,
    ) = changes.withLock {
        alive()
        loadLocked()
        val current = state.value
        val next = update(current.settings)
        if (next == current.settings) return@withLock
        val finish = current.running != null && timing == HealthConnectChangeTiming.AFTER_SYNC
        if (!finish) cancelExport()
        try {
            // Save immediately so a process restart never restores consent the user withdrew.
            settingsStore.save(next)
        } catch (problem: Exception) {
            cancelExport()
            mutableState.value = HealthConnectState(initialized = true, reason = "settings_save_failed")
            throw problem
        }
        mutableState.value = if (finish) current.copy(settings = next)
            else HealthConnectState(settings = next, initialized = true, lastSyncAtMillis = current.lastSyncAtMillis)
        refreshLocked()
    }

    override suspend fun refreshPermissions() = changes.withLock {
        if (closed.get()) return@withLock
        loadLocked()
        refreshLocked()
    }

    private suspend fun refreshLocked() {
        val current = state.value
        val availability = backend.availability
        val settings = current.running?.settings ?: current.settings
        val required = if (settings.enabled) backend.requiredPermissions(settings) else emptySet()
        val granted = if (required.isNotEmpty() && availability == HealthConnectAvailability.AVAILABLE)
            try { backend.grantedPermissions() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                log("permission_read_failed", problem)
                emptySet()
            } else emptySet()
        // Continuing the current run never overrides a system permission revocation.
        if (current.running != null && (availability != HealthConnectAvailability.AVAILABLE ||
                !granted.containsAll(required))) cancelExport()
        val running = current.running.takeIf { active != null }
        val effective = running?.settings ?: current.settings
        val permissions = when {
            effective == settings -> required
            effective.enabled -> backend.requiredPermissions(effective)
            else -> emptySet()
        }
        val next = phase(effective, availability, permissions, granted)
        mutableState.value = current.copy(
            availability = availability, grantedPermissions = granted, requiredPermissions = permissions,
            running = running,
            phase = when {
                running != null -> HealthConnectSyncPhase.SYNCING
                next == HealthConnectSyncPhase.IDLE && current.phase in setOf(
                    HealthConnectSyncPhase.COMPLETED, HealthConnectSyncPhase.FAILED) -> current.phase
                else -> next
            },
        )
    }

    override suspend fun sync() {
        val job = changes.withLock {
            if (closed.get() || active != null) return
            loadLocked()
            val settings = state.value.settings
            if (!settings.enabled || settings.categories.isEmpty()) return
            refreshLocked()
            val ready = state.value
            if (ready.availability != HealthConnectAvailability.AVAILABLE ||
                ready.requiredPermissions.isEmpty() || !ready.grantedPermissions.containsAll(ready.requiredPermissions)) return
            val run = HealthConnectRun(settings)
            mutableState.value = ready.copy(phase = HealthConnectSyncPhase.SYNCING, running = run,
                inserted = 0, updated = 0, skipped = 0, rejected = 0, reason = null)
            scope.launch(start = CoroutineStart.LAZY) { export(run) }.also { active = it }
        }
        job.join()
    }

    private suspend fun export(run: HealthConnectRun) {
        var summary = HealthConnectExportSummary()
        val failure = try {
            val exporter = HealthConnectExporter(exportStore, backend.writer())
            // One app-wide switch, but keep the watch in the identity of every record.
            val sources = records.sources().filterIsInstance<HealthRecordSource.LocalDevice>().distinct()
            var readable = false
            for (source in sources) {
                currentCoroutineContext().ensureActive()
                val result = exportSource(source, run.settings, exporter) ?: continue
                readable = true
                summary += result
            }
            check(readable) { "health_connect_source_unavailable" }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            log("sync_failed", problem)
            "sync_${problem.javaClass.simpleName}"
        }
        changes.withLock {
            val current = state.value
            if (current.running !== run || active == null || closed.get()) return
            active = null
            // Keep any settings saved while this run was finishing.
            mutableState.value = current.copy(
                running = null,
                phase = if (failure == null) HealthConnectSyncPhase.COMPLETED else HealthConnectSyncPhase.FAILED,
                inserted = summary.inserted, updated = summary.updated, skipped = summary.skipped,
                rejected = summary.rejected, reason = failure,
                lastSyncAtMillis = if (failure == null) clock() else current.lastSyncAtMillis,
            )
            if (failure != null || current.settings != run.settings) refreshLocked()
        }
    }

    private fun cancelExport() {
        active?.cancel()
        active = null
    }

    private suspend fun exportSource(
        source: HealthRecordSource.LocalDevice,
        settings: HealthConnectSettings,
        exporter: HealthConnectExporter,
    ): HealthConnectExportSummary? {
        var summary = HealthConnectExportSummary()
        var readable = false
        if (settings.categories.any { it == HealthConnectCategory.ACTIVITY || it == HealthConnectCategory.VITALS }) {
            var offset = 0
            do {
                currentCoroutineContext().ensureActive()
                val page = records.points(HealthPointQuery(source, offset = offset, limit = 200))
                if (page.status != HealthRecordReadStatus.AVAILABLE) break
                readable = true
                check(page.items.all { it.raw.source == source })
                summary += exporter.export(page.items.mapNotNull { HealthConnectConverter.point(it, settings.categories) })
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        if (HealthConnectCategory.SLEEP in settings.categories) {
            var offset = 0
            do {
                currentCoroutineContext().ensureActive()
                val page = records.sleepRecords(HealthSleepQuery(source, offset = offset, limit = 50))
                if (page.status != HealthRecordReadStatus.AVAILABLE) break
                readable = true
                check(page.items.all { it.raw.source == source })
                summary += exporter.export(page.items.mapNotNull { HealthConnectConverter.sleep(it, settings.categories) })
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        if (HealthConnectCategory.WORKOUTS in settings.categories) {
            var offset = 0
            do {
                currentCoroutineContext().ensureActive()
                val page = records.fitnessRecords(HealthFitnessRecordQuery(source, offset = offset, limit = 50))
                if (page.status != HealthRecordReadStatus.AVAILABLE) break
                readable = true
                val sessions = mutableListOf<HealthConnectExportRecord>()
                for (record in page.items) {
                    check(record.raw.source == source)
                    val points = if (settings.includeRoutes && record.id != null && !record.raw.deleted)
                        fitnessPoints(source, requireNotNull(record.id)) else emptyList()
                    val converted = HealthConnectConverter.exercise(record, points, settings.categories, settings.includeRoutes)
                        ?: continue
                    // Keep at most one full route in a provider request.
                    if (converted.route.isEmpty()) sessions += converted
                    else summary += exporter.export(listOf(converted))
                }
                summary += exporter.export(sessions)
                val next = page.nextOffset ?: break
                offset = next
            } while (true)
        }
        return summary.takeIf { readable }
    }

    private suspend fun fitnessPoints(
        source: HealthRecordSource.LocalDevice,
        recordId: Long,
    ): List<HealthFitnessPoint> {
        val result = mutableListOf<HealthFitnessPoint>()
        var offset = 0
        do {
            currentCoroutineContext().ensureActive()
            val page = records.fitnessPoints(HealthFitnessPointQuery(source, recordId, offset = offset, limit = 200))
            check(page.status == HealthRecordReadStatus.AVAILABLE)
            check(page.items.all { it.raw.source == source && it.recordId == recordId })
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

    override fun close() { closed.set(true); cancelExport() }
}
