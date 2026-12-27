package dev.ticbox.companion.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ticbox.companion.api.HealthConnectAvailability
import dev.ticbox.companion.api.HealthConnectCategory
import dev.ticbox.companion.api.HealthConnectChangeTiming
import dev.ticbox.companion.api.HealthConnectState
import dev.ticbox.companion.api.HealthConnectSyncPhase
import dev.ticbox.companion.ui.CompanionDependencies
import dev.ticbox.companion.ui.LocalSystemActions
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.common.SessionViewModel
import dev.ticbox.companion.ui.common.currentLocale
import dev.ticbox.companion.ui.common.formatDateTime
import dev.ticbox.companion.ui.companionViewModel
import dev.ticbox.companion.ui.designsystem.AppIcons
import dev.ticbox.companion.ui.designsystem.BusyBar
import dev.ticbox.companion.ui.designsystem.FootnoteText
import dev.ticbox.companion.ui.designsystem.ListGroup
import dev.ticbox.companion.ui.designsystem.PageColumn
import dev.ticbox.companion.ui.designsystem.PageScaffold
import dev.ticbox.companion.ui.designsystem.SwitchRow
import kotlinx.coroutines.flow.StateFlow

class HealthConnectViewModel(dependencies: CompanionDependencies) : SessionViewModel(dependencies) {
    val state: StateFlow<HealthConnectState?> =
        sessionState(
            current = { it.services.healthConnect.state.value },
            updates = { it.services.healthConnect.state },
        )

    fun setEnabled(
        enabled: Boolean,
        timing: HealthConnectChangeTiming = HealthConnectChangeTiming.STOP_NOW,
    ) =
        command("enabled") { session ->
            session.services.healthConnect.setEnabled(enabled, timing)
            null
        }

    fun setCategory(category: HealthConnectCategory, enabled: Boolean) =
        command(category) { session ->
            session.services.healthConnect.setCategory(category, enabled)
            null
        }

    fun setIncludeRoutes(
        enabled: Boolean,
        timing: HealthConnectChangeTiming = HealthConnectChangeTiming.STOP_NOW,
    ) =
        command("routes") { session ->
            session.services.healthConnect.setIncludeRoutes(enabled, timing)
            null
        }

    fun sync() =
        command("sync") { session ->
            session.services.healthConnect.sync()
            null
        }

    fun refreshPermissions() =
        command("permissions") { session ->
            session.services.healthConnect.refreshPermissions()
            null
        }
}

private enum class TurnOff(val message: Int) {
    EXPORT(R.string.health_connect_disable_export),
    ROUTES(R.string.health_connect_disable_routes),
}

@Composable
fun HealthConnectScreen(onBack: () -> Unit) {
    val viewModel = companionViewModel { HealthConnectViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val system = LocalSystemActions.current
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshPermissions()
        onPauseOrDispose {}
    }
    // Keep the switches controlled by the service. A prompt belongs to one specific run.
    var confirming by remember(state?.running) { mutableStateOf<TurnOff?>(null) }
    confirming?.let { option ->
        fun apply(timing: HealthConnectChangeTiming) {
            confirming = null
            when (option) {
                TurnOff.EXPORT -> viewModel.setEnabled(false, timing)
                TurnOff.ROUTES -> viewModel.setIncludeRoutes(false, timing)
            }
        }
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.health_connect_sync_active)) },
            text = { Text(stringResource(option.message)) },
            confirmButton = {
                TextButton(onClick = { apply(HealthConnectChangeTiming.STOP_NOW) }) {
                    Text(stringResource(R.string.health_connect_stop_sync))
                }
            },
            dismissButton = {
                TextButton(onClick = { apply(HealthConnectChangeTiming.AFTER_SYNC) }) {
                    Text(stringResource(R.string.health_connect_continue_sync))
                }
            },
        )
    }
    PageScaffold(stringResource(R.string.health_connect_title), onBack = onBack) { padding ->
        PageColumn(padding) {
            val current = state
            if (current == null || !current.initialized) {
                Text(stringResource(R.string.health_connect_unavailable))
                return@PageColumn
            }
            val running = current.running
            val pendingChange = running != null && running.settings != current.settings
            FootnoteText(stringResource(R.string.health_connect_intro))
            Text(
                availabilityText(current.availability),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SwitchRow(
                stringResource(R.string.health_connect_enabled),
                checked = current.settings.enabled,
                onCheckedChange = { enabled ->
                    when {
                        !enabled && running != null -> confirming = TurnOff.EXPORT
                        pendingChange ->
                            viewModel.setEnabled(enabled, HealthConnectChangeTiming.AFTER_SYNC)
                        else -> viewModel.setEnabled(enabled)
                    }
                },
                summary = stringResource(R.string.health_connect_enabled_summary),
                icon = AppIcons.Link,
                enabled = "enabled" !in pending,
            )
            if (pendingChange && !current.settings.enabled) {
                FootnoteText(stringResource(R.string.health_connect_pending_change))
            }
            if (current.phase == HealthConnectSyncPhase.NEEDS_PERMISSION) {
                Button(
                    onClick = system::requestHealthConnectPermissions,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = "permissions" !in pending,
                ) {
                    Text(stringResource(R.string.health_connect_grant))
                }
            }
            ListGroup(title = stringResource(R.string.health_connect_categories)) {
                HealthConnectCategory.entries.forEach { category ->
                    SwitchRow(
                        stringResource(category.title),
                        checked = category in current.settings.categories,
                        onCheckedChange = { enabled -> viewModel.setCategory(category, enabled) },
                        summary = stringResource(category.summary),
                        enabled = category !in pending,
                    )
                }
            }
            SwitchRow(
                stringResource(R.string.health_connect_routes),
                checked = current.settings.includeRoutes,
                onCheckedChange = { enabled ->
                    when {
                        !enabled && running?.settings?.includeRoutes == true ->
                            confirming = TurnOff.ROUTES
                        pendingChange ->
                            viewModel.setIncludeRoutes(
                                enabled,
                                HealthConnectChangeTiming.AFTER_SYNC,
                            )
                        else -> viewModel.setIncludeRoutes(enabled)
                    }
                },
                summary = stringResource(R.string.health_connect_routes_summary),
                icon = AppIcons.Location,
                enabled =
                    current.settings.enabled &&
                        HealthConnectCategory.WORKOUTS in current.settings.categories &&
                        "routes" !in pending,
            )
            if (pendingChange && current.settings.enabled) {
                FootnoteText(stringResource(R.string.health_connect_pending_change))
            }
            if (current.settings.enabled && current.settings.categories.isEmpty()) {
                FootnoteText(stringResource(R.string.health_connect_choose_category))
            }
            BusyBar(current.phase == HealthConnectSyncPhase.SYNCING)
            Button(
                onClick = viewModel::sync,
                modifier = Modifier.fillMaxWidth(),
                enabled =
                    current.settings.enabled &&
                        current.settings.categories.isNotEmpty() &&
                        current.availability == HealthConnectAvailability.AVAILABLE &&
                        current.requiredPermissions.isNotEmpty() &&
                        current.grantedPermissions.containsAll(current.requiredPermissions) &&
                        current.phase != HealthConnectSyncPhase.SYNCING &&
                        "sync" !in pending,
            ) {
                Text(stringResource(R.string.health_connect_sync))
            }
            if (current.phase == HealthConnectSyncPhase.COMPLETED) {
                Text(
                    stringResource(
                        R.string.health_connect_result,
                        current.inserted,
                        current.updated,
                        current.skipped,
                    )
                )
            }
            if (current.rejected > 0) {
                Text(stringResource(R.string.health_connect_rejected, current.rejected))
            }
            current.lastSyncAtMillis?.let {
                Text(
                    stringResource(
                        R.string.health_connect_last_sync,
                        formatDateTime(it, currentLocale()),
                    )
                )
            }
            current.reason?.let { Text(stringResource(R.string.health_connect_failed, it)) }
            FootnoteText(stringResource(R.string.health_connect_storage))
            FootnoteText(stringResource(R.string.health_connect_note))
        }
    }
}

@Composable
private fun availabilityText(availability: HealthConnectAvailability): String =
    stringResource(
        when (availability) {
            HealthConnectAvailability.AVAILABLE -> R.string.health_connect_available
            HealthConnectAvailability.NOT_INSTALLED -> R.string.health_connect_not_installed
            HealthConnectAvailability.UPDATE_REQUIRED -> R.string.health_connect_update_required
            HealthConnectAvailability.UNAVAILABLE -> R.string.health_connect_unavailable
        }
    )

private val HealthConnectCategory.title: Int
    get() =
        when (this) {
            HealthConnectCategory.ACTIVITY -> R.string.health_connect_activity
            HealthConnectCategory.VITALS -> R.string.health_connect_vitals
            HealthConnectCategory.SLEEP -> R.string.health_connect_sleep
            HealthConnectCategory.WORKOUTS -> R.string.health_connect_workouts
        }

private val HealthConnectCategory.summary: Int
    get() =
        when (this) {
            HealthConnectCategory.ACTIVITY -> R.string.health_connect_activity_summary
            HealthConnectCategory.VITALS -> R.string.health_connect_vitals_summary
            HealthConnectCategory.SLEEP -> R.string.health_connect_sleep_summary
            HealthConnectCategory.WORKOUTS -> R.string.health_connect_workouts_summary
        }

// The system can open this page without a watch, a bound service or any permissions.
@Composable
fun HealthConnectPrivacyScreen(onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.health_connect_privacy), onBack = onBack) { padding ->
        PageColumn(padding) {
            Text(stringResource(R.string.health_connect_intro))
            Text(stringResource(R.string.health_connect_enabled_summary))
            Text(stringResource(R.string.health_connect_storage))
            HealthConnectCategory.entries.forEach { category ->
                Text(stringResource(category.title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(category.summary))
            }
            Text(
                stringResource(R.string.health_connect_routes),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.health_connect_routes_summary))
            Text(stringResource(R.string.health_connect_note))
        }
    }
}
