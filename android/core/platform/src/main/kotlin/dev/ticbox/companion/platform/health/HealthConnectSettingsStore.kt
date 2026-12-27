package dev.ticbox.companion.platform.health

import android.content.Context
import dev.ticbox.companion.api.HealthConnectCategory
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.engine.health.HealthConnectSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidHealthConnectSettingsStore(context: Context) : HealthConnectSettingsStore {
    // A per-watch opt-in must never silently grant access to the rest of the archive.
    private val preferences = context.applicationContext.getSharedPreferences("health-connect-app", Context.MODE_PRIVATE)

    override suspend fun load(): HealthConnectSettings = withContext(Dispatchers.IO) {
        val categories = preferences.getStringSet(CATEGORIES, null)
            ?.mapNotNull { value -> HealthConnectCategory.entries.firstOrNull { it.name == value } }?.toSet()
            ?: HealthConnectCategory.entries.toSet()
        HealthConnectSettings(
            enabled = preferences.getBoolean(ENABLED, false),
            categories = categories,
            includeRoutes = preferences.getBoolean(INCLUDE_ROUTES, false),
        )
    }

    override suspend fun save(settings: HealthConnectSettings) = withContext(Dispatchers.IO) {
        check(preferences.edit()
            .putBoolean(ENABLED, settings.enabled)
            .putStringSet(CATEGORIES, settings.categories.mapTo(mutableSetOf(), HealthConnectCategory::name))
            .putBoolean(INCLUDE_ROUTES, settings.includeRoutes)
            .commit()) { "health_connect_settings_write_failed" }
    }

    private companion object {
        const val ENABLED = "enabled"
        const val CATEGORIES = "categories"
        const val INCLUDE_ROUTES = "includeRoutes"
    }
}
