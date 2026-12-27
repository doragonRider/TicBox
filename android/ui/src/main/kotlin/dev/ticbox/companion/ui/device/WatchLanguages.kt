package dev.ticbox.companion.ui.device

import java.text.Collator
import java.util.Locale

// Stock dace TMDB.240925.002/379 SystemLocales, without en-XA. Include the setup
// picker's nl-BE and normalize legacy iw-IL. Independent of TicBox's APK translations.
internal val watchLanguageTags =
    listOf(
        "ar-AE",
        "as-IN",
        "az-AZ",
        "bg-BG",
        "bn-IN",
        "ca-ES",
        "cs-CZ",
        "da-DK",
        "de-DE",
        "el-GR",
        "en-GB",
        "en-IE",
        "en-US",
        "es-419",
        "es-ES",
        "es-US",
        "et-EE",
        "eu-ES",
        "fa-IR",
        "fi-FI",
        "fr-CA",
        "fr-FR",
        "gl-ES",
        "gu-IN",
        "he-IL",
        "hi-IN",
        "hr-HR",
        "hu-HU",
        "hy-AM",
        "id-ID",
        "is-IS",
        "it-IT",
        "ja-JP",
        "ka-GE",
        "kk-KZ",
        "km-KH",
        "kn-IN",
        "ko-KR",
        "ky-KG",
        "lt-LT",
        "lv-LV",
        "mk-MK",
        "ml-IN",
        "mn-MN",
        "mr-IN",
        "ms-MY",
        "my-MM",
        "nb-NO",
        "ne-NP",
        "nl-BE",
        "nl-NL",
        "or-IN",
        "pa-IN",
        "pl-PL",
        "pt-BR",
        "pt-PT",
        "ro-RO",
        "ru-RU",
        "si-LK",
        "sk-SK",
        "sl-SI",
        "sq-AL",
        "sr-RS",
        "sv-SE",
        "ta-IN",
        "te-IN",
        "th-TH",
        "tr-CY",
        "uk-UA",
        "ur-IN",
        "uz-UZ",
        "vi-VN",
        "zh-CN",
        "zh-HK",
        "zh-TW",
    )

internal data class WatchLanguage(val tag: String, val nativeName: String, val localName: String) {
    fun matches(query: String): Boolean =
        tag.contains(query, ignoreCase = true) ||
            nativeName.contains(query, ignoreCase = true) ||
            localName.contains(query, ignoreCase = true)
}

internal fun watchLanguages(display: Locale): List<WatchLanguage> {
    val collator = Collator.getInstance(display)
    return watchLanguageTags
        .map { tag ->
            val locale = Locale.forLanguageTag(tag)
            val nativeName =
                when (tag) {
                    "zh-CN" -> "中文（简体）"
                    "zh-HK" -> "中文（繁體，香港）"
                    "zh-TW" -> "中文（繁體，台灣）"
                    else -> locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
                }
            WatchLanguage(
                tag,
                nativeName,
                locale.getDisplayName(display).replaceFirstChar { it.titlecase(display) },
            )
        }
        .sortedWith(compareBy(collator) { it.localName })
}

// Never guess a region from the language alone. A watch following the phone can report
// a tag outside this catalog, or a script-qualified form such as zh-Hant-TW.
internal fun watchLanguageTag(tag: String?): String? {
    val raw = tag?.substringBefore(',') ?: return null
    val locale = Locale.forLanguageTag(raw).stripExtensions()
    val normalized = locale.toLanguageTag()
    if (normalized == "und") return raw
    if (locale.language == "zh" && locale.variant.isEmpty()) {
        if (locale.script == "Hans" && locale.country == "CN") return "zh-CN"
        if (locale.script == "Hant" && locale.country in setOf("HK", "TW"))
            return "zh-${locale.country}"
    }
    return normalized
}
