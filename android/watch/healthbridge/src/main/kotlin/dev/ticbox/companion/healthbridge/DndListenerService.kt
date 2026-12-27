package dev.ticbox.companion.healthbridge

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import androidx.core.net.toUri
import android.os.CancellationSignal
import android.service.notification.Condition
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.ticbox.companion.protocol.*
import kotlinx.serialization.json.*

/** Own rule only. Never uses setInterruptionFilter(ALL), which would clear somebody else's DND. */
class DndListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val whitelist = event.path == ToolboxProtocol.DND_WHITELIST
        if (!whitelist && event.path != ToolboxProtocol.DND_PATH) return
        if (event.data.size > 64 * 1024) return
        val request = runCatching { ToolboxProtocol.json.parseToJsonElement(event.data.toString(Charsets.UTF_8)).jsonObject }.getOrNull() ?: return
        val id = request.text("requestId")?.takeIf { it.length in 1..128 } ?: return
        val revision = request.number("revision")?.takeIf { it > 0 } ?: return
        val active = if (whitelist) false else request.flag("active") ?: return
        val response = synchronized(LOCK) {
            buildJsonObject {
                put("requestId", id); put("revision", revision)
                try {
                    if (whitelist) {
                        updateWhitelist(event.sourceNodeId, revision, request.getValue("apps").jsonObject)
                        put("active", true)
                    } else put("active", apply(event.sourceNodeId, revision, active))
                }
                catch (error: Exception) { put("error", (error as? DndFailure)?.reason ?: "dnd_apply_failed") }
            }
        }
        Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, ToolboxProtocol.DND_RESULT, response.toString().toByteArray(Charsets.UTF_8))
    }
    // This route never changes Android policy or requests DND access. A separate
    // revision namespace prevents toggling Follow phone from invalidating a settings write.
    @SuppressLint("UseKtx") // The KTX helper discards the commit result needed before delivery.
    internal fun updateWhitelist(controller: String, revision: Long, apps: JsonObject,
        deliver: (ByteArray) -> Boolean = ::sendRules) {
        val input = encodeRules(apps)
        val prefs = getSharedPreferences("dnd-follow-rule", Context.MODE_PRIVATE)
        val key = "whitelist:$controller"
        if (revision <= prefs.getLong(key, 0)) throw DndFailure("dnd_superseded")
        check(prefs.edit().putLong(key, revision).commit())
        if (!deliver(input)) throw DndFailure("dnd_module_unavailable")
    }

    private fun sendRules(bytes: ByteArray): Boolean {
        val result = RootProcess.run(
            "CLASSPATH=/data/adb/modules/ticwatch_health_settings/module.dex /system/bin/app_process / " +
                "dev.ticbox.companion.healthmodule.NotificationAlertsControl whitelist",
            CancellationSignal(), 60_000, bytes)
        return !result.timedOut && result.exitCode == 0 && result.output.lineSequence().any { it.trim() == "whitelist_saved" }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("UseKtx") // Check synchronous commit failures before acknowledging or losing rule ownership.
    internal fun apply(controller: String, revision: Long, active: Boolean): Boolean {
        val prefs = getSharedPreferences("dnd-follow-rule", Context.MODE_PRIVATE)
        val revisionKey = "revision:$controller"
        if (revision < prefs.getLong(revisionKey, 0)) throw DndFailure("dnd_superseded")
        // Reserve the version before slow Magisk authorization; no older command may overtake it.
        check(prefs.edit().putLong(revisionKey, revision).commit())
        val manager = getSystemService(NotificationManager::class.java)
        var ruleId = prefs.getString("ruleId", null)
        if (!active && ruleId == null) return false
        if (!manager.isNotificationPolicyAccessGranted) {
            val result = RootProcess.run("cmd notification allow_dnd ${shellQuote(packageName)}", CancellationSignal(), 60_000)
            if (result.exitCode != 0 || result.timedOut || !manager.isNotificationPolicyAccessGranted) throw DndFailure("notification_policy_access_required")
        }
        var rule = ruleId?.let { manager.getAutomaticZenRule(it) }
        if (rule == null) {
            if (!active) { check(prefs.edit().remove("ruleId").commit()); return false }
            rule = AutomaticZenRule("Phone Do Not Disturb", null, ComponentName(this, BridgeSetupActivity::class.java),
                CONDITION, null, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
            ruleId = manager.addAutomaticZenRule(rule) ?: throw DndFailure("dnd_rule_creation_failed")
            check(prefs.edit().putString("ruleId", ruleId).commit())
        }
        rule.isEnabled = active
        if (!manager.updateAutomaticZenRule(ruleId!!, rule)) throw DndFailure("dnd_rule_update_failed")
        manager.setAutomaticZenRuleState(ruleId, Condition(CONDITION, "Follow phone Do Not Disturb", if (active) Condition.STATE_TRUE else Condition.STATE_FALSE))
        // Zen recomputation is asynchronous in NotificationManagerService. Allow it to settle
        // before acknowledging activation; OFF verifies only our rule and leaves manual DND alone.
        repeat(21) { attempt ->
            val observed = manager.getAutomaticZenRule(ruleId)?.isEnabled ?: false
            if (observed == active && (!active || manager.currentInterruptionFilter in setOf(
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS,
                    NotificationManager.INTERRUPTION_FILTER_NONE))) return observed
            if (attempt < 20) Thread.sleep(100)
        }
        throw DndFailure("watch_dnd_mismatch")
    }
    private class DndFailure(val reason: String) : Exception(reason)
    companion object { private val LOCK = Any(); private val CONDITION = "condition://dev.ticbox.companion/phone-dnd".toUri() }
}

// Fixed, bounded stdin protocol. The existing control socket only accepts flat JSON.
internal fun encodeRules(apps: JsonObject): ByteArray {
    require(apps.size <= 224)
    val valid = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")
    val rules = apps.entries.joinToString(",") { (name, value) ->
        require(name.length in 1..255 && valid.matches(name))
        val bits = value.jsonPrimitive
        require(!bits.isString && bits.int in 0..3)
        "$name=${bits.int}"
    }.toByteArray(Charsets.US_ASCII)
    return java.nio.ByteBuffer.allocate(4 + rules.size).putInt(rules.size).put(rules).array()
}
