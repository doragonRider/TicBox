package dev.ticbox.companion.ui.notifications

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import dev.ticbox.companion.api.DndWhitelist
import dev.ticbox.companion.api.NotificationAlertMode
import dev.ticbox.companion.api.NotificationAppAlertSettings
import dev.ticbox.companion.api.WhitelistStatus
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.companionViewModel
import dev.ticbox.companion.ui.designsystem.ActionIcon
import dev.ticbox.companion.ui.designsystem.AppIcons
import dev.ticbox.companion.ui.designsystem.BannerTone
import dev.ticbox.companion.ui.designsystem.BusyBar
import dev.ticbox.companion.ui.designsystem.FadeSwitch
import dev.ticbox.companion.ui.designsystem.FootnoteText
import dev.ticbox.companion.ui.designsystem.GrowingGaps
import dev.ticbox.companion.ui.designsystem.ListGroup
import dev.ticbox.companion.ui.designsystem.PageScaffold
import dev.ticbox.companion.ui.designsystem.Reveal
import dev.ticbox.companion.ui.designsystem.RevealValue
import dev.ticbox.companion.ui.designsystem.SectionTitle
import dev.ticbox.companion.ui.designsystem.StatusBanner
import dev.ticbox.companion.ui.designsystem.SwitchRow
import dev.ticbox.companion.ui.device.DndSyncSection
import dev.ticbox.companion.ui.navigation.NotificationsRoute
import dev.ticbox.companion.ui.navigation.WatchModuleRoute

@Composable
fun DndScreen(onBack: () -> Unit, navigate: (Any) -> Unit) {
    val vm = companionViewModel {
        NotificationsViewModel(it, createSavedStateHandle(), forDnd = true)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val status by vm.whitelistStatus.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var filters by rememberSaveable { mutableStateOf(false) }
    val current = state
    val needsRead = current?.alerts?.needsRead == true
    LaunchedEffect(needsRead) { if (needsRead) vm.readAlerts() }
    val showApps = current?.settings?.let { it.dndWhitelist.enabled && it.enabled } == true
    if (showApps) RefreshPhoneApps(vm)
    PageScaffold(
        stringResource(R.string.dnd_page),
        onBack = onBack,
        actions = {
            AnimatedVisibility(
                visible = showApps,
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally(),
            ) {
                ActionIcon(
                    AppIcons.Filter,
                    stringResource(R.string.notifications_filter),
                    { filters = true },
                )
            }
        },
    ) { padding ->
        AppPageList(
            padding,
            current?.apps,
            if (showApps) current?.visible.orEmpty() else emptyList(),
            expanded,
            spacing = 8.dp,
            keyPrefix = "dnd_",
        ) {
            item("sync") { DndSyncSection(navigate) }
            if (current == null) return@AppPageList
            val settings = current.settings
            val whitelist = settings.dndWhitelist
            val full = whitelist.apps.size >= DndWhitelist.LIMIT
            val locked =
                when {
                    !settings.enabled -> R.string.dnd_whitelist_notifications_off
                    !settings.soundEnabled && !settings.vibrationEnabled ->
                        R.string.dnd_whitelist_both_off
                    !settings.soundEnabled -> R.string.dnd_whitelist_sound_off
                    !settings.vibrationEnabled -> R.string.dnd_whitelist_vibration_off
                    else -> null
                }
            item("whitelist") {
                Column(Modifier.padding(top = 12.dp), verticalArrangement = GrowingGaps(8.dp)) {
                    ListGroup {
                        SwitchRow(
                            stringResource(R.string.dnd_whitelist),
                            checked = whitelist.enabled,
                            enabled =
                                "whitelist" !in pending &&
                                    (current.alerts.applied || whitelist.enabled),
                            onCheckedChange = vm::whitelist,
                            modifier = Modifier.testTag("dnd_whitelist"),
                        )
                        FootnoteText(
                            stringResource(R.string.dnd_whitelist_note),
                            Modifier.padding(bottom = 12.dp),
                        )
                    }
                    Reveal(!current.alerts.applied) {
                        StatusBanner(
                            stringResource(R.string.dnd_whitelist_setup),
                            actionLabel = stringResource(R.string.module_title),
                            onAction = { navigate(WatchModuleRoute) },
                        )
                    }
                    FadeSwitch(status) { sync ->
                        when (sync) {
                            WhitelistStatus.WAITING ->
                                FootnoteText(stringResource(R.string.dnd_status_waiting_for_watch))
                            WhitelistStatus.SENDING ->
                                FootnoteText(stringResource(R.string.dnd_whitelist_sync))
                            WhitelistStatus.FAILED ->
                                StatusBanner(
                                    stringResource(R.string.dnd_whitelist_failed),
                                    tone = BannerTone.Warning,
                                    actionLabel = stringResource(R.string.action_try_again),
                                    onAction = vm::retryWhitelist,
                                )
                            else -> Unit
                        }
                    }
                    RevealValue(locked.takeIf { whitelist.enabled }) { message ->
                        FadeSwitch(message) {
                            StatusBanner(
                                stringResource(it),
                                actionLabel = stringResource(R.string.notifications_title),
                                onAction = { navigate(NotificationsRoute) },
                            )
                        }
                    }
                    Reveal(showApps, spacing = 8.dp) {
                        FadeSwitch(settings.dndRules().size) { count ->
                            SectionTitle(
                                stringResource(R.string.dnd_whitelist_apps, count),
                                Modifier.padding(top = 12.dp),
                            )
                        }
                        AppSearch(current, vm)
                        Reveal(full) { FootnoteText(stringResource(R.string.dnd_whitelist_limit)) }
                        BusyBar(current.apps is InstalledApps.Loading)
                        Reveal(current.apps is InstalledApps.Failed) {
                            StatusBanner(
                                stringResource(R.string.notifications_apps_failed),
                                tone = BannerTone.Error,
                                actionLabel = stringResource(R.string.action_try_again),
                                onAction = vm::reloadApps,
                            )
                        }
                        Reveal(current.apps is InstalledApps.Loaded && current.visible.isEmpty()) {
                            FootnoteText(stringResource(R.string.notifications_no_match))
                        }
                    }
                }
            }
            if (showApps)
                items(current.visible, key = { "dnd_" + it.packageName }) { app ->
                    val name = app.packageName
                    val mask = whitelist.apps[name]
                    val selected = mask != null
                    AppRow(
                        app,
                        selected,
                        enabled = "app:$name" !in pending && (selected || !full),
                        loadIcon = vm::icon,
                        alerts =
                            mask?.let {
                                AppAlertControls(
                                    settings =
                                        NotificationAppAlertSettings(
                                            sound = it.mode(DndWhitelist.SOUND),
                                            vibration = it.mode(DndWhitelist.VIBRATE),
                                        ),
                                    soundOn = settings.soundEnabled,
                                    vibrationOn = settings.vibrationEnabled,
                                    expanded = expanded == name,
                                    onExpandedChange = { open -> expanded = name.takeIf { open } },
                                    onSound = { mode ->
                                        vm.whitelistAlert(name, DndWhitelist.SOUND, mode)
                                    },
                                    onVibration = { mode ->
                                        vm.whitelistAlert(name, DndWhitelist.VIBRATE, mode)
                                    },
                                    whitelist = true,
                                )
                            },
                    ) { checked ->
                        vm.whitelistApp(name, checked)
                        if (checked || expanded == name) expanded = name.takeIf { checked }
                    }
                }
        }
    }
    if (filters && current != null) {
        NotificationFilterSheet(
            current.settings.mode,
            current.filters,
            modeEnabled = false,
            onMode = {},
            onFilters = vm::updateFilters,
            onDismiss = { filters = false },
            showMode = false,
        )
    }
}

private fun Int.mode(bit: Int) =
    if (this and bit != 0) NotificationAlertMode.ALWAYS else NotificationAlertMode.NEVER
