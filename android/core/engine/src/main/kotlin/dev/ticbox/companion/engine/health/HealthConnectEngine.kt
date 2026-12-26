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
    suspend fun load(sourceKey: String): HealthConnectSettings
    suspend fun save(sourceKey: String, settings: HealthConnectSettings)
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
    private var selected: HealthRecordSource.LocalDevice? = null
    @Volatile private var active: Job? = null

    // The archive may include other profiles and watches. Consent belongs to one source.
    suspend fun selectSource(source: HealthRecordSource.LocalDevice?) = changes.withLock {
        if (selected == source || closed.get()) return@withLock
        cancelExport()
        selected = source
        mutableState.value = HealthConnectState()
        if (source == null) return@withLock
        val settings = try {
            settingsStore.load(HealthConnectConverter.sourceKey(source))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            log("settings_restore_failed", problem)
            HealthConnectSettings()
        }
        mutableState.value = HealthConnectState(settings = settings, hasSource = true)
        scope.launch { refreshPermissions() }
        Unit
    }

    override suspend fun setEnabled(enabled: Boolean) = change {
        it.copy(enabled = enabled, includeRoutes = enabled && it.includeRoutes)
    }

    override suspend fun setCategory(category: HealthConnectCategory, enabled: Boolean) = change {
        val next = if (enabled) it.categories + category else it.categories - category
        it.copy(categories = next, includeRoutes = it.includeRoutes && HealthConnectCategory.WORKOUTS in next)
    }

    override suspend fun setIncludeRoutes(enabled: Boolean) = change {
        it.copy(includeRoutes = enabled && it.enabled && HealthConnectCategory.WORKOUTS in it.categories)
    }

    private suspend fun change(update: (HealthConnectSettings) -> HealthConnectSettings) = changes.withLock {
        alive()
        val source = selected ?: return@withLock
        val current = mutableState.value.settings
        val next = update(current)
        if (next == current) return@withLock
        cancelExport()
        try {
            settingsStore.save(HealthConnectConverter.sourceKey(source), next)
        } catch (problem: Exception) {
            mutableState.value = HealthConnectState(hasSource = true, reason = "settings_save_failed")
            throw problem
        }
        mutableState.value = HealthConnectState(settings = next, hasSource = true)
        refreshLocked()
    }

    override suspend fun refreshPermissions() = changes.withLock {
        if (!closed.get() && selected != null) refreshLocked()
    }

    private suspend fun refreshLocked() {
        val current = mutableState.value
        val settings = current.settings
        val availability = backend.availability
        val required = if (settings.enabled) backend.requiredPermissions(settings) else emptySet()
        val granted = if (required.isNotEmpty() && availability == HealthConnectAvailability.AVAILABLE)
            try { backend.grantedPermissions() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                log("permission_read_failed", problem)
                emptySet()
            } else emptySet()
        val next = phase(settings, availability, required, granted)
        if (next != HealthConnectSyncPhase.IDLE) cancelExport()
        mutableState.value = current.copy(
            availability = availability, grantedPermissions = granted, requiredPermissions = required,
            phase = if (next == HealthConnectSyncPhase.IDLE && current.phase in setOf(
                    HealthConnectSyncPhase.SYNCING, HealthConnectSyncPhase.COMPLETED, HealthConnectSyncPhase.FAILED,
                )) current.phase else next,
        )
    }

    override suspend fun sync() = syncAfterWatch(null)

    suspend fun syncAfterWatch(expected: HealthRecordSource.LocalDevice?) {
        val job = changes.withLock {
            if (closed.get() || active != null) return
            val source = selected ?: return
            if (expected != null && expected != source) return
            val settings = mutableState.value.settings
            if (!settings.enabled || settings.categories.isEmpty()) return
            refreshLocked()
            val ready = mutableState.value
            if (ready.availability != HealthConnectAvailability.AVAILABLE ||
                ready.requiredPermissions.isEmpty() || !ready.grantedPermissions.containsAll(ready.requiredPermissions)) return
            mutableState.value = ready.copy(phase = HealthConnectSyncPhase.SYNCING,
                inserted = 0, updated = 0, skipped = 0, reason = null)
            scope.launch(start = CoroutineStart.LAZY) {
                val result = try {
                    val summary = exportSource(source, settings, HealthConnectExporter(exportStore, backend.writer()))
                    ready.copy(phase = HealthConnectSyncPhase.COMPLETED,
                        inserted = summary.inserted, updated = summary.updated, skipped = summary.skipped,
                        lastSyncAtMillis = clock(), reason = null)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (problem: Exception) {
                    log("sync_failed", problem)
                    ready.copy(phase = HealthConnectSyncPhase.FAILED, reason = "sync_${problem.javaClass.simpleName}")
                }
                changes.withLock {
                    if (active === currentCoroutineContext()[Job] && !closed.get()) {
                        active = null
                        mutableState.value = result
                        if (result.phase == HealthConnectSyncPhase.FAILED) refreshLocked()
                    }
                }
            }.also { active = it }
        }
        job.join()
    }

    private fun cancelExport() {
        active?.cancel()
        active = null
    }

    private suspend fun exportSource(
        source: HealthRecordSource.LocalDevice,
        settings: HealthConnectSettings,
        exporter: HealthConnectExporter,
    ): HealthConnectExportSummary {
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
        check(readable) { "health_connect_source_unavailable" }
        return summary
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
