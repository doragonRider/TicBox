package dev.ticbox.companion.protocol

import java.util.Locale
import java.util.UUID

/** Optional, read-only Local Bridge messages, separate from the OEM's one-way supported_locales. */
object WatchLocaleProtocol {
    const val QUERY = "/ticbox_locale/current"
    const val RESULT = "/ticbox_locale/result"
    private const val ID_SIZE = 36
    private const val MAX_TAG = 128

    fun reply(query: ByteArray, locale: Locale): ByteArray? {
        if (query.size != ID_SIZE) return null
        val id = query.toString(Charsets.US_ASCII)
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return null
        val tag = locale.toLanguageTag()
        if (locale.language.isEmpty() || tag.length > MAX_TAG) return null
        return "$id\n$tag".toByteArray(Charsets.US_ASCII)
    }

    fun decode(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size !in (ID_SIZE + 3)..(ID_SIZE + 1 + MAX_TAG) || bytes[ID_SIZE] != 10.toByte()) return null
        val text = bytes.toString(Charsets.US_ASCII)
        val locale = runCatching { Locale.Builder().setLanguageTag(text.substring(ID_SIZE + 1)).build() }.getOrNull()
            ?: return null
        if (locale.language.isEmpty()) return null
        return text.substring(0, ID_SIZE) to locale.toLanguageTag()
    }
}
