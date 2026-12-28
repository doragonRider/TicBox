package dev.ticbox.companion.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ticbox.companion.api.TransferCause
import dev.ticbox.companion.api.TransferProblem
import dev.ticbox.companion.api.TransferStage
import dev.ticbox.companion.api.WatchAccountMatch
import dev.ticbox.companion.ui.LocalSystemActions
import dev.ticbox.companion.ui.PhoneAccount
import dev.ticbox.companion.ui.PhoneVerification
import dev.ticbox.companion.ui.PhoneVerification.Failure
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.designsystem.AppIcons
import dev.ticbox.companion.ui.designsystem.BannerTone
import dev.ticbox.companion.ui.designsystem.BusyBar
import dev.ticbox.companion.ui.designsystem.FadeSwitch
import dev.ticbox.companion.ui.designsystem.ListGroup
import dev.ticbox.companion.ui.designsystem.NavigationRow
import dev.ticbox.companion.ui.designsystem.Reveal
import dev.ticbox.companion.ui.designsystem.RevealValue
import dev.ticbox.companion.ui.designsystem.StatusBanner
import dev.ticbox.companion.ui.designsystem.SwitchRow
import dev.ticbox.companion.ui.designsystem.ValueRow
import dev.ticbox.companion.ui.pairing.TransferFailureBanner
import dev.ticbox.companion.ui.pairing.TransferReport
import dev.ticbox.companion.ui.pairing.transferProblem
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Only a saved record keeps the switch on across visits. Transfer proof stays page-local. */
@Composable
internal fun GoogleIdentityPanel(
    demo: Boolean,
    onTransfer: ((WatchAccountMatch) -> Unit)? = null,
    onVerificationStarted: () -> Unit = {},
) {
    val identity = if (demo) null else LocalSystemActions.current.googleIdentity
    val scope = rememberCoroutineScope()
    var pendingOptIn by remember { mutableStateOf(false) }
    var confirmingForget by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(identity != null) }
    var saved by remember { mutableStateOf<PhoneAccount?>(null) }
    val rememberAccount = saved != null || pendingOptIn
    var storageError by remember { mutableStateOf(false) }
    // Only restore the fact that a request was interrupted, never credentials or consent.
    var signingIn by rememberSaveable { mutableStateOf(false) }
    var result by remember {
        mutableStateOf<PhoneVerification?>(if (signingIn && !demo) Failure.Interrupted else null)
    }

    suspend fun accessStorage(forget: Boolean) {
        try {
            if (forget) identity?.forget()
            saved = if (forget) null else identity?.saved()
            if (forget) pendingOptIn = false
            storageError = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageError = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(identity) {
        signingIn = false
        accessStorage(false)
    }

    ListGroup(title = stringResource(R.string.identity_title)) {
        if (!demo) {
            SwitchRow(
                stringResource(R.string.identity_remember),
                checked = rememberAccount,
                onCheckedChange = { checked ->
                    if (!checked && saved != null) confirmingForget = true
                    else pendingOptIn = checked
                },
                summary = stringResource(R.string.identity_remember_detail),
                enabled = !busy,
            )
        }
        NavigationRow(
            stringResource(R.string.identity_verify),
            onClick = {
                if (!busy) {
                    busy = true
                    onVerificationStarted()
                    signingIn = !demo
                    (result as? PhoneVerification.Verified)?.watchAccount?.clear()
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
                                    identity != null ->
                                        identity.verify(
                                            rememberAccount,
                                            forTransfer = onTransfer != null,
                                        )
                                    else -> Failure.Provider
                                }
                            if (response is PhoneVerification.Verified && response.saved) {
                                saved = response.account
                                storageError = false
                                pendingOptIn = false
                            }
                            result = response
                        } finally {
                            signingIn = false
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
    if (!demo && onTransfer != null) {
        val verified = result as? PhoneVerification.Verified
        val account = verified?.watchAccount
        var expired by remember(account) { mutableStateOf(false) }
        LaunchedEffect(account) {
            if (account != null) {
                delay(WatchAccountMatch.LIFETIME_MILLIS)
                account.clear()
                expired = true
            }
        }
        Reveal(verified != null && account == null) {
            TransferFailureBanner(
                TransferReport(TransferProblem(TransferStage.VERIFY, TransferCause.UNSUPPORTED)),
                R.string.pair_keep_unsupported,
                BannerTone.Warning,
            )
        }
        Reveal(expired) {
            TransferFailureBanner(
                TransferReport(TransferProblem(TransferStage.VERIFY, TransferCause.EXPIRED)),
                R.string.pair_keep_expired,
                BannerTone.Warning,
            )
        }
        Reveal(account != null && !expired, spacing = 12.dp) {
            StatusBanner(stringResource(R.string.pair_keep_ready))
            Button(
                onClick = {
                    if (account != null && account.isFresh()) {
                        result = null
                        onTransfer(account)
                    } else expired = true
                },
                enabled = !busy && account != null && !expired,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.pair_keep_continue))
            }
        }
    }
    RevealValue(result as? Failure) {
        val tone = if (it == Failure.Cancelled) BannerTone.Info else BannerTone.Error
        if (onTransfer != null && !demo)
            TransferFailureBanner(TransferReport(it.transferProblem()), it.message, tone)
        else StatusBanner(stringResource(it.message), tone = tone)
    }
    Reveal(storageError) {
        StatusBanner(stringResource(R.string.identity_storage_error), tone = BannerTone.Error)
    }
    val showCard = saved != null || storageError
    Reveal(showCard) {
        // Keep the rows together until the whole card has finished collapsing.
        var displayed by remember { mutableStateOf(saved) }
        if (showCard) displayed = saved
        ListGroup {
            FadeSwitch(displayed, key = { it?.email to it?.verifiedAtMillis }) { account ->
                if (account != null) {
                    ValueRow(
                        account.email,
                        stringResource(
                            R.string.identity_saved,
                            DateFormat.getDateInstance().format(Date(account.verifiedAtMillis)),
                        ),
                        icon = AppIcons.Account,
                    )
                }
            }
            NavigationRow(
                stringResource(R.string.identity_forget),
                onClick = { confirmingForget = true },
                summary = stringResource(R.string.identity_forget_detail),
                icon = AppIcons.Delete,
                enabled = !busy && showCard,
                trailingIcon = null,
            )
        }
    }
    if (confirmingForget && showCard) {
        AlertDialog(
            onDismissRequest = { confirmingForget = false },
            title = { Text(stringResource(R.string.identity_forget)) },
            text = { Text(stringResource(R.string.identity_forget_detail)) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirmingForget = false
                        busy = true
                        (result as? PhoneVerification.Verified)?.watchAccount?.clear()
                        result = null
                        scope.launch { accessStorage(true) }
                    },
                ) {
                    Text(stringResource(R.string.action_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingForget = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private val Failure.message: Int
    get() =
        when (this) {
            Failure.Cancelled -> R.string.identity_incomplete
            Failure.TimedOut -> R.string.identity_timeout
            Failure.Interrupted -> R.string.identity_interrupted
            Failure.NoCredential -> R.string.identity_none
            Failure.Provider -> R.string.identity_provider_error
            Failure.Network -> R.string.identity_network_error
            Failure.Invalid -> R.string.identity_invalid
            Failure.Save -> R.string.identity_save_error
        }
