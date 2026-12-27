package dev.ticbox.companion.ui.device

import dev.ticbox.companion.api.DeviceCommandStatus
import dev.ticbox.companion.api.DeviceSettingsClient
import dev.ticbox.companion.ui.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal data class WatchLanguageResult(val message: Int, val tag: String? = null)

/** Main-thread coordinator. A read is never part of the pending write or a UI loading state. */
internal class WatchLanguageReadback(private val scope: CoroutineScope) {
    private val feedback = Channel<WatchLanguageResult>(Channel.CONFLATED)
    val results = feedback.receiveAsFlow()
    val applied = MutableStateFlow<String?>(null)
    private var read: Job? = null
    private var client: DeviceSettingsClient? = null
    private var sessionId = 0L
    private var generation = 0L
    private var writing = false

    fun enter(device: DeviceSettingsClient?, id: Long) {
        if (client !== device || sessionId != id) {
            generation++
            read?.cancel()
            applied.value = null
            writing = false
            client = device
            sessionId = id
        }
        if (device == null || writing || read?.isActive == true) return
        val version = generation
        read = scope.launch {
            val actual = watchLanguageTag(device.readWatchLanguage())
            if (generation == version && device.state.value.sessionId == id) applied.value = actual
        }
    }

    suspend fun select(device: DeviceSettingsClient, tag: String?) {
        read?.cancel()
        val version = ++generation
        val id = device.state.value.sessionId
        writing = true
        val result =
            try {
                device.setLanguageTags(tag)
            } finally {
                if (version == generation) writing = false
            }
        if (version != generation) return
        val target = watchLanguageTag(result.submittedLanguageTag)
        if (
            target == null ||
                device.state.value.sessionId != id ||
                (result.status != DeviceCommandStatus.PERSISTED_AND_SUBMITTED &&
                    result.status != DeviceCommandStatus.REMOTE_CONFIRMED)
        ) {
            applied.value = null
            feedback.trySend(WatchLanguageResult(R.string.preferences_language_unconfirmed))
            return
        }

        // A shared setting can arrive after the first read. Recheck a mismatch once.
        read = scope.launch {
            fun current() = version == generation && device.state.value.sessionId == id
            delay(800)
            if (!current()) return@launch
            var actual = watchLanguageTag(device.readWatchLanguage())
            if (actual != null && actual != target) {
                delay(1600)
                if (!current()) return@launch
                actual = watchLanguageTag(device.readWatchLanguage())
            }
            if (!current()) return@launch
            applied.value = actual
            val message =
                when (actual) {
                    null -> R.string.preferences_language_unconfirmed
                    target -> R.string.preferences_language_applied
                    else -> R.string.preferences_language_not_applied
                }
            feedback.trySend(WatchLanguageResult(message, actual))
        }
    }
}
