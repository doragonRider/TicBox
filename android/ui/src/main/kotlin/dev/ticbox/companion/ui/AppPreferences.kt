package dev.ticbox.companion.ui

import androidx.annotation.StringRes
import dev.ticbox.companion.ui.toolbox.RemoteScreenSettings
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * The launcher icon. Android only lets an app choose between icons it ships, so each one is a
 * launcher entry of its own, of which one is enabled.
 */
enum class AppIconStyle {
    WARM_WHITE,
    NAVY,
    MIST,
}

data class AppearanceSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Wallpaper-based Material You colors; off uses the app's own palette. */
    val dynamicColor: Boolean = true,
    val appIcon: AppIconStyle = AppIconStyle.WARM_WHITE,
)

/** The app selects a language. The independent watch setting sends a concrete regional tag. */
enum class AppLanguage(
    val languageTag: String,
    @param:StringRes val label: Int,
    val watchTag: String?,
    @param:StringRes val watchLabel: Int = label,
) {
    SYSTEM("", R.string.language_system, null, R.string.preferences_follow_phone),
    ENGLISH("en", R.string.language_english, "en-US", R.string.preferences_language_en),
    GERMAN("de", R.string.language_german, "de-DE"),
    JAPANESE("ja", R.string.language_japanese, "ja-JP"),
    FRENCH("fr", R.string.language_french, "fr-FR"),
    SPANISH("es", R.string.language_spanish, "es-ES"),
    BRAZILIAN_PORTUGUESE("pt-BR", R.string.language_brazilian_portuguese, "pt-BR"),
    ITALIAN("it", R.string.language_italian, "it-IT"),
    KOREAN("ko", R.string.language_korean, "ko-KR"),
    SIMPLIFIED_CHINESE("zh-Hans", R.string.language_simplified_chinese, "zh-CN"),
    TRADITIONAL_CHINESE("zh-Hant", R.string.language_traditional_chinese, "zh-TW");

    companion object {
        private val byLanguage =
            entries
                .filter { it != SYSTEM }
                .associateBy {
                    Locale.forLanguageTag(it.languageTag).language
                }

        fun fromTag(tag: String?): AppLanguage =
            if (tag.isNullOrBlank()) SYSTEM else fromLocale(Locale.forLanguageTag(tag))

        fun fromLocale(locale: Locale): AppLanguage =
            if (locale.language == "zh") {
                when {
                    locale.script == "Hans" -> SIMPLIFIED_CHINESE
                    locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO") ->
                        TRADITIONAL_CHINESE
                    else -> SIMPLIFIED_CHINESE
                }
            } else byLanguage[locale.language] ?: SYSTEM
    }
}

/** App-level preferences. Language changes go through Android's per-app language setting. */
interface AppPreferences {
    val remoteScreen: StateFlow<RemoteScreenSettings>

    fun setRemoteScreen(settings: RemoteScreenSettings)

    val appearance: StateFlow<AppearanceSettings>
    val language: StateFlow<AppLanguage>

    /** The daily step goal chosen in this app. Null to use the watch's own goal. */
    val stepGoal: StateFlow<Int?>

    fun setThemeMode(mode: ThemeMode)

    fun setDynamicColor(enabled: Boolean)

    fun setAppIcon(icon: AppIconStyle)

    fun setLanguage(language: AppLanguage)

    fun setStepGoal(goal: Int?)

    /** Whether Health leaves out metrics this watch has never recorded. */
    val hideEmptyHealthMetrics: StateFlow<Boolean>

    fun setHideEmptyHealthMetrics(hide: Boolean)

    /**
     * Whether the watch last said it applies per-app sound and vibration, so Notifications can look
     * right offline, and never asks the watch for root on behalf of someone who didn't set this up.
     */
    val notificationAlertsApplied: StateFlow<Boolean>

    fun setNotificationAlertsApplied(applied: Boolean)
}
