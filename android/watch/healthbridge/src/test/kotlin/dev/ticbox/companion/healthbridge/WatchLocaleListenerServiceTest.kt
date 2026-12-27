package dev.ticbox.companion.healthbridge

import dev.ticbox.companion.protocol.WatchLocaleProtocol
import java.util.UUID
import kotlin.test.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class WatchLocaleListenerServiceTest {
    @Test @Config(sdk = [30, 33], qualifiers = "fr-rCA")
    fun responseContainsOnlyPrimarySystemLocaleAndRequestId() {
        val service = Robolectric.buildService(WatchLocaleListenerService::class.java).create().get()
        val id = UUID.randomUUID().toString()
        val bytes = assertNotNull(service.response(id.toByteArray()))
        assertEquals(id to "fr-CA", WatchLocaleProtocol.decode(bytes))
        assertNull(service.response(ByteArray(36)))
        assertNull(service.response(ByteArray(512)))
        assertNull(WatchLocaleProtocol.decode("$id\nbad tag".toByteArray()))
    }
}
