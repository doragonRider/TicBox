package dev.ticbox.companion

import android.app.LocaleManager
import android.os.LocaleList
import dev.ticbox.companion.ui.AppLanguage
import dev.ticbox.companion.ui.common.contentLocale
import dev.ticbox.companion.ui.common.formatDecimal
import java.util.Locale
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Only supported languages are packaged (localeFilters), so an unsupported system language falls
 * back to English for both app text and library text such as Material dialogs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocaleHostTest {
    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private val datePickerTitle = androidx.compose.material3.R.string.m3c_date_picker_title
    private val healthTab = dev.ticbox.companion.ui.R.string.tab_health

    @Test
    fun languageChoicesRoundTripThroughAndroidSettings() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(LocaleManager::class.java)
        val original = manager.applicationLocales
        val preferences = AndroidAppPreferences(app)
        try {
            for (language in AppLanguage.entries) {
                preferences.setLanguage(language)
                assertEquals(language.languageTag, manager.applicationLocales.toLanguageTags())
                assertEquals(language, AndroidAppPreferences(app).language.value)
            }
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            preferences.refreshLanguage()
            assertEquals(AppLanguage.SYSTEM, preferences.language.value)
        } finally {
            manager.applicationLocales = original
        }
    }

    @Test
    @Config(qualifiers = "nl-rNL")
    fun unsupportedSystemShowsEnglishEverywhere() {
        assertEquals("Health", text(healthTab))
        assertEquals("Select date", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun germanIsUsedForAppAndLibraryText() {
        assertEquals("Gesundheit", text(healthTab))
        assertEquals("Datum auswählen", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun germanWeekWithOneRecordedDayUsesPluralForThePeriod() {
        val resources = RuntimeEnvironment.getApplication().resources
        val days = dev.ticbox.companion.ui.R.plurals.health_days_recorded
        assertEquals("1 von 7 Tagen aufgezeichnet", resources.getQuantityString(days, 1, 1, 7))
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun japaneseIsUsedForAppAndLibraryText() {
        assertEquals("健康", text(healthTab))
        assertEquals("日付の選択", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "fr-rFR")
    fun frenchIsUsedForAppAndLibraryText() {
        assertEquals("Santé", text(healthTab))
        assertEquals("Sélectionner une date", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "es-rES")
    fun spanishIsUsedForAppAndLibraryText() {
        assertEquals("Salud", text(healthTab))
        assertEquals("Seleccionar fecha", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "pt-rBR")
    fun brazilianPortugueseIsUsedForAppAndLibraryText() {
        val locale = RuntimeEnvironment.getApplication().resources.configuration.locales[0]
        assertEquals("1.234,5", formatDecimal(1234.5, contentLocale(locale)))
        assertEquals("Saúde", text(healthTab))
        assertEquals("Selecionar data", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "it-rIT")
    fun italianIsUsedForAppAndLibraryText() {
        assertEquals("Salute", text(healthTab))
        assertEquals("Seleziona data", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "ko-rKR")
    fun koreanIsUsedForAppAndLibraryText() {
        assertEquals("건강", text(healthTab))
        assertEquals("날짜 선택", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "ru-rRU")
    fun russianUsesLocalizedControlsAndStepCounts() {
        assertEquals("Здоровье", text(healthTab))
        assertEquals("Выберите дату", text(datePickerTitle))
        val resources = RuntimeEnvironment.getApplication().resources
        val steps = dev.ticbox.companion.ui.R.plurals.value_steps
        fun count(n: Int) = resources.getQuantityString(steps, n, n.toString())
        assertEquals("0 шагов", count(0))
        assertEquals("1 шаг", count(1))
        assertEquals("2 шага", count(2))
        assertEquals("5 шагов", count(5))
        assertEquals("11 шагов", count(11))
        assertEquals("14 шагов", count(14))
        assertEquals("21 шаг", count(21))
        assertEquals("22 шага", count(22))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun simplifiedChineseIsUsedForAppAndLibraryText() {
        assertEquals("健康", text(healthTab))
        assertEquals("选择日期", text(datePickerTitle))
    }

    @Test
    @Config(qualifiers = "zh-rTW")
    fun traditionalChineseHasItsOwnTranslation() {
        assertEquals("健康", text(healthTab))
        assertEquals("設定", text(dev.ticbox.companion.ui.R.string.tab_settings))
    }

    @Test
    fun germanLanguageAndFormattingAreRecognized() {
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromTag("de-DE"))
        assertEquals(Locale.GERMANY, contentLocale(Locale.GERMANY))
    }
}
