package dev.ticbox.companion.ui

import dev.ticbox.companion.ui.common.contentLocale
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

class StringResourcesTest {
    private val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    private val languages = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }

    @Test
    fun languagePickersMatchThePackagedLocales() {
        val config = parser.parse(File("../app/src/main/res/xml/locales_config.xml"))
        val locales = config.getElementsByTagName("locale")
        val tags =
            (0 until locales.length).map {
                (locales.item(it) as Element).getAttribute("android:name")
            }
        assertEquals(languages.map { it.languageTag }, tags)
        languages.forEach {
            assertEquals(it, AppLanguage.fromTag(it.languageTag))
        }
        listOf(
                "en-US",
                "de-DE",
                "ja-JP",
                "fr-FR",
                "es-ES",
                "pt-BR",
                "it-IT",
                "ko-KR",
                "ru-RU",
                "zh-CN",
                "zh-TW",
            )
            .forEach { tag ->
                val regional = Locale.forLanguageTag(tag)
                assertEquals(regional, contentLocale(regional))
            }
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromTag("ru-KZ"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromTag("de-AT"))
        assertEquals(AppLanguage.TRADITIONAL_CHINESE, AppLanguage.fromTag("zh-HK"))
        assertEquals(AppLanguage.SIMPLIFIED_CHINESE, AppLanguage.fromTag("zh-Hans-TW"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("nl-NL"))
        assertEquals(Locale.US, contentLocale(Locale.forLanguageTag("nl-NL")))
    }

    private fun folder(tag: String) =
        when (tag) {
            "en" -> "values"
            "zh-Hans" -> "values-zh"
            "zh-Hant" -> "values-b+zh+Hant"
            else -> "values-" + tag.replace("-", "-r")
        }

    private fun load(dir: File, language: String): Map<String, List<String>> {
        val entries = mutableMapOf<String, List<String>>()
        val quantities =
            when (language) {
                "zh-Hans",
                "zh-Hant",
                "ja",
                "ko" -> setOf("other")
                "ru" -> setOf("one", "few", "many", "other")
                "fr",
                "es",
                "pt-BR",
                "it" -> setOf("one", "many", "other")
                else -> setOf("one", "other")
            }
        for (file in dir.listFiles().orEmpty().filter { it.extension == "xml" }) {
            val nodes = parser.parse(file).documentElement.childNodes
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as? Element ?: continue
                if (node.tagName !in setOf("string", "plurals")) continue
                if (node.getAttribute("translatable") == "false") {
                    assertEquals("en", language, "Non-translatable resource in $file")
                    continue
                }
                val key = node.tagName + "/" + node.getAttribute("name")
                val texts =
                    if (node.tagName == "string") listOf(node.textContent)
                    else {
                        val items = node.getElementsByTagName("item")
                        val forms = (0 until items.length).map { items.item(it) as Element }
                        assertEquals(
                            quantities,
                            forms.map { it.getAttribute("quantity") }.toSet(),
                            "$file: $key",
                        )
                        forms.map { it.textContent }
                    }
                for (text in texts) {
                    assertTrue(text.isNotBlank() && text == text.trim(), "$file: $key")
                    if (file.name == "strings.xml" && dir.parentFile == File("src/main/res")) {
                        assertTrue(
                            "\\n" !in text && "\n" !in text,
                            "$file: $key contains a line break",
                        )
                    }
                }
                assertTrue(entries.put(key, texts) == null, "Duplicate $key in $dir")
            }
        }
        return entries
    }

    private fun arguments(text: String) =
        Regex("%(?:%|\\d+\\$[0-9.]*[a-zA-Z])").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun allLanguagesDefineTheSameKeysAndArguments() {
        val roots =
            listOf(
                "src/main/res",
                "../core/platform/src/main/res",
                "../demo/src/main/res",
                "../watch/healthbridge/src/main/res",
                "../watch/healthbridge/src/debug/res",
            )
        for (root in roots) {
            val base = load(File(root, "values"), "en")
            assertTrue(base.isNotEmpty())
            for (language in languages) {
                val dir = File(root, folder(language.languageTag))
                val translated = load(dir, language.languageTag)
                assertTrue(
                    base.keys == translated.keys,
                    "Missing in $dir: ${base.keys - translated.keys}, extra: ${translated.keys - base.keys}",
                )
                for ((key, texts) in translated) {
                    val expected = arguments(base.getValue(key).last())
                    texts.forEach { assertEquals(expected, arguments(it), "$dir: $key") }
                }
            }
        }
    }
}
