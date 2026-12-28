package dev.ticbox.companion.ui.settings

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.ticbox.companion.ui.LocalSystemActions
import dev.ticbox.companion.ui.PhoneAccount
import dev.ticbox.companion.ui.PhoneVerification
import dev.ticbox.companion.ui.PhoneVerification.Failure
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.designsystem.AppIcons
import dev.ticbox.companion.ui.designsystem.BannerTone
import dev.ticbox.companion.ui.designsystem.BusyBar
import dev.ticbox.companion.ui.designsystem.ListGroup
import dev.ticbox.companion.ui.designsystem.NavigationRow
import dev.ticbox.companion.ui.designsystem.Reveal
import dev.ticbox.companion.ui.designsystem.RevealValue
import dev.ticbox.companion.ui.designsystem.StatusBanner
import dev.ticbox.companion.ui.designsystem.ValueRow
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Scoped to the page. Neither the result nor the opt-in survives recreation. */
@Composable
internal fun GoogleIdentityPanel(demo: Boolean) {
    val identity = if (demo) null else LocalSystemActions.current.googleIdentity
    val scope = rememberCoroutineScope()
    var rememberAccount by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(identity != null) }
    var saved by remember { mutableStateOf<PhoneAccount?>(null) }
    var storageError by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PhoneVerification?>(null) }

    suspend fun accessStorage(forget: Boolean) {
        try {
            if (forget) identity?.forget()
            saved = if (forget) null else identity?.saved()
            storageError = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageError = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(identity) { accessStorage(false) }

    ListGroup(title = stringResource(R.string.identity_title)) {
        if (!demo) {
            ListItem(
                modifier =
                    Modifier.toggleable(rememberAccount, enabled = !busy, role = Role.Checkbox) {
                        rememberAccount = it
                    },
                leadingContent = {
                    Checkbox(rememberAccount, onCheckedChange = null, enabled = !busy)
                },
                headlineContent = { Text(stringResource(R.string.identity_remember)) },
                supportingContent = { Text(stringResource(R.string.identity_remember_detail)) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
        NavigationRow(
            stringResource(R.string.identity_verify),
            onClick = {
                if (!busy) {
                    busy = true
                    result = null
                    scope.launch {
                        try {
                            val response =
                                when {
                                    demo ->
                                        PhoneVerification.Verified(
                                            PhoneAccount("alex@example.com", 0),
                                            false,
                                        )
                                    identity != null -> identity.verify(rememberAccount)
                                    else -> Failure.Provider
                                }
                            if (response is PhoneVerification.Verified && response.saved) {
                                saved = response.account
                                storageError = false
                                rememberAccount = false
                            }
                            result = response
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            summary =
                stringResource(if (demo) R.string.identity_demo else R.string.identity_consent),
            icon = AppIcons.Login,
            enabled = !busy,
            trailingIcon = null,
        )
    }
    BusyBar(busy)
    RevealValue(result as? PhoneVerification.Verified) { verified ->
        StatusBanner(
            if (verified.saved) stringResource(R.string.identity_verified_saved)
            else verified.account.email,
            title =
                when {
                    demo -> stringResource(R.string.identity_sample)
                    verified.saved -> null
                    else -> stringResource(R.string.identity_verified)
                },
            tone = if (demo) BannerTone.Info else BannerTone.Success,
        )
    }
    RevealValue((result as? Failure)?.message) {
        StatusBanner(stringResource(it), tone = BannerTone.Error)
    }
    Reveal(storageError) {
        StatusBanner(stringResource(R.string.identity_storage_error), tone = BannerTone.Error)
    }
    Reveal(saved != null || storageError) {
        ListGroup {
            RevealValue(saved) { account ->
                ValueRow(
                    account.email,
                    stringResource(
                        R.string.identity_saved,
                        DateFormat.getDateInstance().format(Date(account.verifiedAtMillis)),
                    ),
                    icon = AppIcons.Account,
                )
            }
            NavigationRow(
                stringResource(R.string.identity_forget),
                onClick = {
                    if (!busy) {
                        busy = true
                        result = null
                        scope.launch { accessStorage(true) }
                    }
                },
                summary = stringResource(R.string.identity_forget_detail),
                icon = AppIcons.Delete,
                enabled = !busy,
                trailingIcon = null,
            )
        }
    }
}

private val Failure.message: Int?
    get() =
        when (this) {
            Failure.Cancelled -> null
            Failure.NoAccount -> R.string.identity_none
            Failure.Provider -> R.string.identity_provider_error
            Failure.Network -> R.string.identity_network_error
            Failure.Invalid -> R.string.identity_invalid
            Failure.Save -> R.string.identity_save_error
        }
