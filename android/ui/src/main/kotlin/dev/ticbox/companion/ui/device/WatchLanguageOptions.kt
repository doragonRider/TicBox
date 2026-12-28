package dev.ticbox.companion.ui.device

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.common.currentLocale
import dev.ticbox.companion.ui.designsystem.ActionIcon
import dev.ticbox.companion.ui.designsystem.AppBottomSheet
import dev.ticbox.companion.ui.designsystem.AppIcon
import dev.ticbox.companion.ui.designsystem.AppIcons
import dev.ticbox.companion.ui.designsystem.FadeSwitch
import dev.ticbox.companion.ui.designsystem.ListGroup
import dev.ticbox.companion.ui.designsystem.RadioRow
import java.util.Locale

private val shortcuts =
    listOf(
        null to R.string.preferences_follow_phone,
        "en-US" to R.string.language_english,
        "zh-CN" to R.string.language_simplified_chinese,
    )

@Composable
internal fun WatchLanguageOptions(
    applied: String?,
    current: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    val locale = currentLocale()
    val languages = remember(locale) { watchLanguages(locale) }
    val selected = watchLanguageTag(current)
    val other = selected?.takeUnless { tag -> shortcuts.any { it.first == tag } }
    var showMore by rememberSaveable { mutableStateOf(false) }
    ListGroup(Modifier.selectableGroup(), title = stringResource(R.string.preferences_language)) {
        shortcuts.forEach { (tag, label) ->
            RadioRow(
                stringResource(label),
                selected = selected == tag,
                onClick = { onSelect(tag) },
                enabled = enabled,
            )
        }
        RadioRow(
            stringResource(R.string.preferences_more_languages),
            selected = other != null,
            onClick = { showMore = true },
            modifier = Modifier.animateContentSize(),
            summary = other?.let { tag -> languages.find { it.tag == tag }?.nativeName ?: tag },
            enabled = enabled,
            trailingIcon = AppIcons.ExpandMore,
        )
    }
    if (showMore) {
        LanguageSheet(languages, selected, applied, enabled, onSelect) { showMore = false }
    }
}

@Composable
private fun LanguageSheet(
    languages: List<WatchLanguage>,
    selected: String?,
    applied: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query, languages) { languages.filter { it.matches(query.trim()) } }
    // Only anchor on first open. A delayed reply must never move a row under the user's finger.
    val list =
        rememberLazyListState(
            initialFirstVisibleItemIndex =
                languages.indexOfFirst { it.tag == (applied ?: selected) }.coerceAtLeast(0)
        )
    val locale = currentLocale()
    val status =
        applied
            ?.let { tag ->
                stringResource(
                    R.string.preferences_current_language,
                    languages.find { it.tag == tag }?.localName
                        ?: Locale.forLanguageTag(tag).getDisplayName(locale),
                )
            }
            .orEmpty()
    var closing by remember { mutableStateOf(false) }
    // A swipe or fling that reaches the top belongs to the list until it settles.
    // Only a new drag, starting at rest at the top, can move the sheet.
    var allowDrag by remember(list) { mutableStateOf(false) }
    LaunchedEffect(list) {
        snapshotFlow {
            when {
                list.canScrollBackward -> false
                list.isScrollInProgress -> null
                else -> true
            }
        }
            .collect { if (it != null) allowDrag = it }
    }
    AppBottomSheet(onDismiss, closing = closing, gesturesEnabled = allowDrag) {
        Column(Modifier.fillMaxHeight(0.92f).fillMaxWidth()) {
            Row(
                Modifier.padding(start = 24.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.preferences_language),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                ActionIcon(
                    AppIcons.Close,
                    stringResource(R.string.action_cancel),
                    { closing = true },
                )
            }
            FadeSwitch(status, Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
                Text(
                    it,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    list.requestScrollToItem(0)
                },
                placeholder = {
                    Text(
                        stringResource(R.string.preferences_search_languages),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { AppIcon(AppIcons.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty())
                        ActionIcon(
                            AppIcons.Close,
                            stringResource(R.string.action_clear),
                            {
                                query = ""
                                list.requestScrollToItem(0)
                            },
                        )
                },
                singleLine = true,
                shape = CircleShape,
                modifier =
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        .fillMaxWidth()
                        .testTag("language_search"),
            )
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().selectableGroup().testTag("watch_languages"),
                state = list,
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (matches.isEmpty())
                    item("empty") {
                        Text(
                            stringResource(R.string.preferences_language_no_match),
                            Modifier.animateItem().padding(24.dp),
                        )
                    }
                items(matches, key = { it.tag }) { language ->
                    LanguageRow(
                        language,
                        selected == language.tag,
                        applied == language.tag,
                        enabled,
                        Modifier.animateItem(),
                        { tag ->
                            if (!closing) {
                                closing = true
                                onSelect(tag)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(
    language: WatchLanguage,
    selected: Boolean,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onSelect: (String) -> Unit,
) {
    val color by
        animateColorAsState(
            if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            label = "current_language",
        )
    val alpha by animateFloatAsState(if (active) 1f else 0f, label = "current_watch")
    ListItem(
        headlineContent = { Text(language.nativeName) },
        supportingContent =
            if (language.localName != language.nativeName) {
                { Text(language.localName) }
            } else null,
        leadingContent = { RadioButton(selected, onClick = null, enabled = enabled) },
        trailingContent = {
            AppIcon(
                AppIcons.Watch,
                if (active)
                    stringResource(R.string.preferences_current_language, language.localName)
                else null,
                Modifier.alpha(alpha),
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        colors = ListItemDefaults.colors(containerColor = color),
        modifier =
            modifier
                .testTag("watch_language_${language.tag}")
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = { onSelect(language.tag) },
                ),
    )
}
