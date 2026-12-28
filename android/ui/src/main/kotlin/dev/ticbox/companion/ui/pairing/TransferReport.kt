package dev.ticbox.companion.ui.pairing

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.ticbox.companion.api.PairingFailure
import dev.ticbox.companion.api.PairingFailureKind
import dev.ticbox.companion.api.SetupFailureKind
import dev.ticbox.companion.api.SetupSnapshot
import dev.ticbox.companion.api.SetupStep
import dev.ticbox.companion.api.TransferCause
import dev.ticbox.companion.api.TransferProblem
import dev.ticbox.companion.api.TransferStage
import dev.ticbox.companion.ui.BuildConfig
import dev.ticbox.companion.ui.PhoneVerification.Failure
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.designsystem.BannerTone
import dev.ticbox.companion.ui.designsystem.StatusBanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Failure.transferProblem() =
    when (this) {
        Failure.Cancelled -> TransferProblem(TransferStage.SIGN_IN, TransferCause.CANCELLED)
        Failure.TimedOut -> TransferProblem(TransferStage.SIGN_IN, TransferCause.TIMEOUT)
        Failure.Interrupted -> TransferProblem(TransferStage.SIGN_IN, TransferCause.INTERRUPTED)
        Failure.NoCredential -> TransferProblem(TransferStage.SIGN_IN, TransferCause.NO_CREDENTIAL)
        Failure.Provider -> TransferProblem(TransferStage.SIGN_IN, TransferCause.PROVIDER)
        Failure.Network -> TransferProblem(TransferStage.VERIFY, TransferCause.NETWORK)
        Failure.Invalid -> TransferProblem(TransferStage.VERIFY, TransferCause.INVALID)
        Failure.Save -> TransferProblem(TransferStage.SAVE, TransferCause.STORAGE)
    }

internal fun PairingFailure.problemForTransfer(): TransferProblem =
    transferProblem
        ?: when (reason) {
            "transfer_expired" -> TransferProblem(TransferStage.VERIFY, TransferCause.EXPIRED)
            "transfer_mode" -> TransferProblem(TransferStage.MODE, TransferCause.NOT_MIGRATING)
            "transfer_existing_pairing" ->
                TransferProblem(TransferStage.SELECT, TransferCause.EXISTING_PAIRING)
            "transfer_mismatch" -> TransferProblem(TransferStage.MATCH, TransferCause.MISMATCH)
            else ->
                TransferProblem(
                    TransferStage.CONNECT,
                    if (kind == PairingFailureKind.TIMEOUT) TransferCause.TIMEOUT
                    else TransferCause.UNKNOWN,
                )
        }

internal fun TransferProblem.explanation(fallback: Int) =
    when (cause) {
        TransferCause.EXPIRED -> R.string.pair_keep_expired
        TransferCause.EXISTING_PAIRING,
        TransferCause.SAME_NODE,
        TransferCause.OLD_NODE_MISSING,
        TransferCause.NOT_MIGRATING,
        TransferCause.PEER_CHANGED -> R.string.pair_keep_mode
        TransferCause.NO_ACCOUNT -> R.string.transfer_no_accounts
        TransferCause.MULTIPLE_ACCOUNTS -> R.string.transfer_multiple_accounts
        TransferCause.MISMATCH -> R.string.pair_keep_mismatch
        TransferCause.MALFORMED_REPLY,
        TransferCause.PROTOCOL -> R.string.transfer_invalid_reply
        TransferCause.WATCH_CANCELLED,
        TransferCause.WATCH_REJECTED,
        TransferCause.ASSOCIATION_ENDED -> R.string.transfer_rejected
        TransferCause.TIMEOUT -> R.string.pairing_failure_timeout
        TransferCause.BLUETOOTH_OFF -> R.string.recovery_waiting_bluetooth
        TransferCause.UNAVAILABLE -> R.string.pairing_failure_platform
        TransferCause.BUSY -> R.string.error_pairing_busy
        TransferCause.DISCONNECTED -> R.string.setup_failure_link
        else ->
            if (
                stage == TransferStage.INVENTORY ||
                    stage == TransferStage.CONFIRM ||
                    stage == TransferStage.RESUME
            )
                R.string.pair_keep_failed
            else fallback
    }

internal fun SetupSnapshot.switchProblem(): TransferProblem {
    val stage =
        if (currentStep == SetupStep.COMPLETE) TransferStage.FINISH else TransferStage.PREPARE
    val cause =
        when (failure?.kind) {
            SetupFailureKind.TIMEOUT -> TransferCause.TIMEOUT
            SetupFailureKind.REMOTE_REJECTED -> TransferCause.WATCH_CANCELLED
            SetupFailureKind.LINK_LOST,
            SetupFailureKind.CHANNEL_CLOSED -> TransferCause.DISCONNECTED
            SetupFailureKind.PROTOCOL -> TransferCause.PROTOCOL
            SetupFailureKind.DEPENDENCY,
            null -> TransferCause.NOT_READY
            SetupFailureKind.UNSUPPORTED_MODE -> TransferCause.UNSUPPORTED
            SetupFailureKind.UNEXPECTED -> TransferCause.UNKNOWN
        }
    return TransferProblem(stage, cause)
}

private val TransferStage.label: Int
    get() =
        when (this) {
            TransferStage.SIGN_IN -> R.string.transfer_stage_identity
            TransferStage.VERIFY -> R.string.transfer_stage_verify
            TransferStage.SAVE -> R.string.transfer_stage_store
            TransferStage.BLUETOOTH -> R.string.transfer_stage_permissions
            TransferStage.SELECT -> R.string.transfer_stage_select
            TransferStage.BOND -> R.string.transfer_stage_bond
            TransferStage.CONNECT -> R.string.transfer_stage_connect
            TransferStage.MODE -> R.string.transfer_stage_mode
            TransferStage.INVENTORY -> R.string.transfer_stage_inventory
            TransferStage.MATCH -> R.string.transfer_stage_match
            TransferStage.CONFIRM -> R.string.transfer_stage_confirm
            TransferStage.RESUME -> R.string.transfer_stage_resume
            TransferStage.PREPARE -> R.string.transfer_stage_prepare
            TransferStage.FINISH -> R.string.transfer_stage_finish
        }

/**
 * Deliberately cannot receive logs, exceptions, account records, device identities or raw failure
 * reasons.
 */
internal data class TransferReport(
    val problem: TransferProblem,
    val associationObserved: Boolean? = null,
    val bonded: Boolean? = null,
    val settingsPrepared: Boolean? = null,
) {
    fun render(version: String?, sdk: Int): String = buildString {
        val release =
            version?.takeIf {
                it.matches(Regex("""\d{1,3}\.\d{1,3}\.\d{1,3}(-(?:beta|rc)\.\d{1,3})?"""))
            } ?: "unknown"
        appendLine("TicBox transfer report v1")
        appendLine("app=$release")
        appendLine("android_api=$sdk")
        appendLine("code=${problem.code}")
        appendLine("stage=${problem.stage.name}")
        appendLine("cause=${problem.cause.name}")
        associationObserved?.let { appendLine("association_observed=$it") }
        bonded?.let { appendLine("bond_confirmed=$it") }
        settingsPrepared?.let { appendLine("settings_prepared=$it") }
    }
}

@Composable
internal fun TransferFailureBanner(
    report: TransferReport,
    message: Int,
    tone: BannerTone = BannerTone.Error,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var preview by rememberSaveable(report.problem.code) { mutableStateOf(false) }
    // Freeze exactly what was reviewed, even if a later failure arrives while the picker is open.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val body =
        remember(report) {
            report.render(BuildConfig.TICBOX_VERSION, Build.VERSION.SDK_INT)
        }
    fun notifyResult(ok: Boolean) {
        Toast.makeText(
                app,
                if (ok) R.string.transfer_report_saved else R.string.transfer_report_failed,
                Toast.LENGTH_SHORT,
            )
            .show()
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
            uri ->
            val content = pending
            pending = null
            if (uri != null && content != null) {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                                it.write(content.toByteArray())
                            }
                        }
                        notifyResult(true)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        notifyResult(false)
                    }
                }
            }
        }
    StatusBanner(
        stringResource(message),
        title = "${stringResource(report.problem.stage.label)} · ${report.problem.code}",
        tone = tone,
        actionLabel = stringResource(R.string.transfer_report_button),
        onAction = { preview = true },
    )
    if (preview) {
        AlertDialog(
            onDismissRequest = { preview = false },
            title = { Text(stringResource(R.string.transfer_report_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.transfer_report_note))
                    SelectionContainer {
                        Text(
                            body.trimEnd(),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { preview = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        preview = false
                        pending = body
                        try {
                            picker.launch("ticbox-${report.problem.code}.txt")
                        } catch (_: Exception) {
                            pending = null
                            notifyResult(false)
                        }
                    }
                ) {
                    Text(stringResource(R.string.transfer_report_save))
                }
            },
        )
    }
}
