package dev.ticbox.companion.healthbridge

import android.app.LocaleManager
import android.os.Build
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.ticbox.companion.protocol.WatchLocaleProtocol

/** Only reads the system's primary locale. No shell, root, health data or periodic work. */
class WatchLocaleListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchLocaleProtocol.QUERY) return
        val bytes = response(event.data) ?: return
        Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, WatchLocaleProtocol.RESULT, bytes)
    }

    internal fun response(query: ByteArray): ByteArray? {
        val locales = if (Build.VERSION.SDK_INT >= 33) getSystemService(LocaleManager::class.java).systemLocales
            else android.content.res.Resources.getSystem().configuration.locales
        return WatchLocaleProtocol.reply(query, locales[0] ?: return null)
    }
}
