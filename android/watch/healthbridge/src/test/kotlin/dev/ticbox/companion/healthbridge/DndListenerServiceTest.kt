package dev.ticbox.companion.healthbridge

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.net.Uri
import org.junit.Test
import kotlinx.serialization.json.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DndListenerServiceTest {
    @Test fun offDoesNotRequestRootWhenThisInstallationNeverOwnedARule() {
        val service = Robolectric.buildService(DndListenerService::class.java).create().get()
        assertFalse(service.apply("phone", 1, false))
        assertFalse(service.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
        assertNull(service.getSharedPreferences("dnd-follow-rule", 0).getString("ruleId", null))
    }
    @Test fun ownRuleCanBeReleasedWhileManualAndOtherAppsRulesStayEnabled() {
        val service = Robolectric.buildService(DndListenerService::class.java).create().get()
        val manager = service.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationPolicyAccessGranted(true)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val other = manager.addAutomaticZenRule(AutomaticZenRule("Existing schedule", null, ComponentName(service, BridgeSetupActivity::class.java),
            Uri.parse("condition://other/schedule"), null, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true))
        assertTrue(service.apply("phone", 2, true))
        val own = manager.automaticZenRules.keys.single { it != other }
        assertFalse(service.apply("phone", 3, false))
        assertFalse(manager.getAutomaticZenRule(own)!!.isEnabled)
        assertTrue(manager.getAutomaticZenRule(other!!)!!.isEnabled)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, manager.currentInterruptionFilter)
        assertFails { service.apply("phone", 2, true) }
        assertFalse(manager.getAutomaticZenRule(own)!!.isEnabled)
    }

    @Test fun privateWhitelistRouteValidatesRulesAndNeverChangesDnd() {
        val service = Robolectric.buildService(DndListenerService::class.java).create().get()
        val rules = buildJsonObject { put("com.chat", 3); put("other", 0) }
        val seen = mutableListOf<String>()
        fun apply(revision: Long, apps: JsonObject) {
            service.updateWhitelist("phone", revision, apps) { frame ->
                val body = java.nio.ByteBuffer.wrap(frame)
                assertEquals(frame.size - 4, body.int)
                seen += frame.copyOfRange(4, frame.size).decodeToString()
                true
            }
        }
        apply(3, rules)
        assertFails { apply(2, rules) }
        assertFails { apply(4, buildJsonObject { put("com.chat", 4) }) }
        assertFails { apply(4, buildJsonObject { put("bad;name", 1) }) }
        assertFails { apply(4, buildJsonObject { put("x", "1") }) }
        apply(4, buildJsonObject {})
        assertEquals(listOf("com.chat=3,other=0",""), seen)
        assertFalse(service.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
    }
}
