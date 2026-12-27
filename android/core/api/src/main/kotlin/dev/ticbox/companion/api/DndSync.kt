package dev.ticbox.companion.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class DndSyncMode { OFF, FOLLOW_PHONE }
data class DndSyncState(
    val mode: DndSyncMode = DndSyncMode.OFF,
    val phoneDnd: Boolean? = null,
    val watchRuleActive: Boolean? = null,
    val connected: Boolean = false,
    val pending: Boolean = false,
    val error: String? = null,
)
enum class WhitelistStatus { IDLE, WAITING, SENDING, FAILED, APPLIED }

interface DndSyncClient : AutoCloseable {
    val whitelistStatus: StateFlow<WhitelistStatus> get() = idleWhitelist
    val state: StateFlow<DndSyncState>
    suspend fun setMode(mode: DndSyncMode)
    suspend fun refresh()
    suspend fun refreshWhitelist() = Unit
    companion object {
        val UNAVAILABLE = object : DndSyncClient {
            override val state = MutableStateFlow(DndSyncState())
            override suspend fun setMode(mode: DndSyncMode) { throw ToolboxException("dnd_sync_unavailable") }
            override suspend fun refresh() = Unit
            override fun close() = Unit
        }
    }
}

private val idleWhitelist = MutableStateFlow(WhitelistStatus.IDLE)
