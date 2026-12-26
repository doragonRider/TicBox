package dev.ticbox.companion.platform.health

import android.content.Context
import dev.ticbox.companion.api.HealthConnectCategory
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.engine.health.HealthConnectSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidHealthConnectSettingsStore(context: Context) : HealthConnectSettingsStore {
    private val app = context.applicationContext
    private fun preferences(sourceKey: String) =
        app.getSharedPreferences("health-connect-$sourceKey", Context.MODE_PRIVATE)

    override suspend fun load(sourceKey: String): HealthConnectSettings = withContext(Dispatchers.IO) {
        val preferences = preferences(sourceKey)
        val categories = preferences.getStringSet(CATEGORIES, null)
            ?.mapNotNull { value -> HealthConnectCategory.entries.firstOrNull { it.name == value } }?.toSet()
            ?: HealthConnectCategory.entries.toSet()
        HealthConnectSettings(
            enabled = preferences.getBoolean(ENABLED, false),
            categories = categories,
            includeRoutes = preferences.getBoolean(INCLUDE_ROUTES, false),
        )
    }

    override suspend fun save(sourceKey: String, settings: HealthConnectSettings) = withContext(Dispatchers.IO) {
        check(preferences(sourceKey).edit()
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
