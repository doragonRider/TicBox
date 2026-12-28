package dev.ticbox.companion.engine

import dev.ticbox.companion.api.WatchAccountMatch
import dev.ticbox.companion.protocol.DecodedStruct
import dev.ticbox.companion.protocol.MigrationProtocol
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Only an empty removal list can be sent. Ordinary pairing requires an empty inventory.
 * An explicit keep request instead requires one independently verified, exact match.
 */
internal class MigrationAccountNegotiation(
    private val account: WatchAccountMatch?,
    private val queryIntervalMillis: Long,
    private val send: suspend (ByteArray) -> Unit,
    private val receive: suspend () -> List<DecodedStruct>,
    private val diagnostic: (String, Map<String, String>) -> Unit,
) {
    suspend fun awaitConfirmation() = coroutineScope {
        val accountsReceived = CompletableDeferred<Unit>()
        // Keep one reader alive. Cancelling a timed Bluetooth read would close its socket.
        // Query retries run separately, serialized by the session writer, until a response arrives.
        val query = launch {
            repeat(4) { attempt ->
                if (accountsReceived.isCompleted) return@launch
                send(MigrationProtocol.accountOperation(MigrationProtocol.GET_ACCOUNTS))
                diagnostic("accounts_query_written", mapOf("attempt" to (attempt + 1).toString()))
                if (withTimeoutOrNull(queryIntervalMillis) { accountsReceived.await(); true } == true) return@launch
            }
            throw IOException("Watch transfer account query received no response")
        }
        var emptyDecisionWritten = false
        while (true) {
            var confirmed = false
            // Every envelope in this read was already received before a decision caused by
            // this batch can be written. A coalesced operation 2 + operation 4 therefore cannot
            // confirm the decision that processing operation 2 is about to send.
            val decisionWrittenBeforeRead = emptyDecisionWritten
            var decisionNeeded = false
            for (envelope in receive()) {
                checkSessionControl(envelope)
                val control = MigrationProtocol.decode(envelope) ?: continue
                when (control.type) {
                    MigrationProtocol.ACCOUNT_MATCHING -> {
                        val matching = control.accountMatching
                        if (matching == null) {
                            if (account != null) throw MigrationProtocolException("transfer_mismatch")
                            continue
                        }
                        if (account != null && (matching.errorMessage != null || envelope.notices.isNotEmpty() ||
                            control.unknownFields.isNotEmpty() || matching.unknownFields.isNotEmpty())) {
                            throw MigrationProtocolException("transfer_mismatch")
                        }
                        when (matching.operation) {
                            MigrationProtocol.ACCOUNTS_RESPONSE -> {
                                accountsReceived.complete(Unit)
                                if (matching.unknownFields.any { it.number == 2 }) throw MigrationProtocolException(
                                    "Watch transfer account inventory could not be read; no account decision was sent",
                                )
                                diagnostic("accounts_observed", mapOf("accountCount" to matching.accounts.size.toString()))
                                if (account == null) {
                                    if (matching.accounts.isNotEmpty()) throw MigrationProtocolException(
                                        "Watch transfer with Google accounts requires account matching; no accounts were removed",
                                    )
                                } else {
                                    val record = matching.accounts.singleOrNull()
                                    if (!account.isFresh()) throw MigrationProtocolException("transfer_expired")
                                    if (record == null || record.unknownFields.isNotEmpty() ||
                                        !account.matches(record["accountId"] as? String, record["accountName"] as? String)) {
                                        throw MigrationProtocolException("transfer_mismatch")
                                    }
                                }
                                decisionNeeded = !emptyDecisionWritten
                            }
                            MigrationProtocol.REMOVE_ACCOUNTS_CONFIRM -> {
                                if (account != null && matching.accounts.isNotEmpty()) throw MigrationProtocolException("transfer_mismatch")
                                if (decisionWrittenBeforeRead) confirmed = true
                                else diagnostic("unsolicited_confirmation_ignored", emptyMap())
                            }
                            else -> {
                                if (account != null) throw MigrationProtocolException("transfer_mismatch")
                                diagnostic("account_operation_ignored", mapOf("operation" to matching.operation.toString()))
                            }
                        }
                    }
                    else -> diagnostic("control_ignored", mapOf("type" to control.type.toString()))
                }
            }
            // Validate the entire read (including any subsequent cancellation or conflicting
            // inventory) before responding. This operation never encodes account records.
            if (decisionNeeded) {
                send(MigrationProtocol.accountOperation(MigrationProtocol.REMOVE_ACCOUNTS))
                emptyDecisionWritten = true
                diagnostic("empty_account_decision_written", mapOf("removalCount" to "0"))
            }
            if (confirmed) {
                query.join()
                diagnostic("empty_account_decision_confirmed", mapOf("nextStep" to "resume_current_stream"))
                break
            }
        }
    }
}

/** Control failures still apply after the account matcher has handed the stream to business code. */
internal fun checkSessionControl(envelope: DecodedStruct) {
    val control = MigrationProtocol.decode(envelope) ?: return
    when (control.type) {
        MigrationProtocol.TERMINATE_ASSOCIATION -> throw AssociationTerminatedException()
        MigrationProtocol.MIGRATION_FAILED, MigrationProtocol.MIGRATION_CANCELLED -> throw MigrationProtocolException(
            "Watch transfer was stopped by the watch (control ${control.type})",
        )
        MigrationProtocol.ACCOUNT_MATCHING -> {
            val operation = control.accountMatching?.operation
            when (operation) {
                MigrationProtocol.CANCEL, MigrationProtocol.REMOTE_ERROR -> throw MigrationProtocolException(
                    "Watch rejected transfer account negotiation (operation $operation)",
                )
            }
        }
    }
}

internal class AssociationTerminatedException : IOException("Watch terminated this peer association")
internal class MigrationProtocolException(message: String) : IOException(message)
