package dev.ticbox.companion.engine

import dev.ticbox.companion.api.NotConnectedException
import dev.ticbox.companion.api.PeerAddress
import dev.ticbox.companion.protocol.SetupProtocol
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The watch can switch back to ordinary CONNECT before SetupWizard exits. Remember only
 * unfinished switches, never an account, credential or a previous session's acknowledgement.
 * The Android host supplies a private, non-backed-up directory. Tests can run in memory.
 */
class PhoneSwitchJournal(private val directory: File? = null) {
    private val memory = mutableSetOf<String>()

    internal suspend fun open(peer: PeerAddress, local: String, remote: String, starting: Boolean): PhoneSwitch? {
        val key = MessageDigest.getInstance("SHA-256")
            .digest("${peer.value}:${local.length}:$local$remote".toByteArray()).joinToString("") { "%02x".format(it) }
        val file = directory?.let { File(it, key) }
        if (file == null) {
            synchronized(memory) {
                if (starting) memory.add(key)
                if (key !in memory) return null
            }
        } else {
            val pending = withContext(Dispatchers.IO) {
                if (starting) {
                    file.parentFile!!.mkdirs()
                    file.createNewFile()
                }
                file.isFile
            }
            if (!pending) {
                if (starting) throw IOException("Cannot record pending phone switch")
                return null
            }
        }
        return PhoneSwitch {
            if (file == null) synchronized(memory) { memory.remove(key) }
            else withContext(Dispatchers.IO) {
                if (!file.delete() && file.exists()) throw IOException("Cannot clear pending phone switch")
            }
        }
    }
}

/** One physical session. A local write, GMS account confirmation or channel COMPLETE cannot signal success. */
internal class PhoneSwitch(private val clear: suspend () -> Unit) {
    private val result = CompletableDeferred<Boolean>()
    private val writer = Mutex()
    @Volatile private var awaitingWatch = false

    fun disconnected() { result.completeExceptionally(NotConnectedException()) }

    fun observe(path: String, payload: ByteArray) {
        when (path) {
            SetupProtocol.WATCH_SETUP_COMPLETE -> if (awaitingWatch && payload.isEmpty()) result.complete(true)
            SetupProtocol.SETUP_CANCELLED -> result.complete(false)
        }
    }

    suspend fun finish(send: suspend (arm: () -> Unit) -> Unit): Boolean = writer.withLock {
        try {
            if (!result.isCompleted) send { awaitingWatch = true }
            val confirmed = result.await()
            clear()
            confirmed
        } finally {
            awaitingWatch = false
        }
    }
}
