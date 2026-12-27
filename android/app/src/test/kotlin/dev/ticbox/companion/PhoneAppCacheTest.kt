package dev.ticbox.companion

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import dev.ticbox.companion.ui.PhoneApp
import java.io.File
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PhoneAppCacheTest {
    private val dir =
        File(RuntimeEnvironment.getApplication().cacheDir, UUID.randomUUID().toString())
    private val packages =
        object : PhonePackages {
            override var boot = 1
            override var resourcesKey = "en"
            val records = linkedMapOf("a" to PhoneApp("a", "A"), "b" to PhoneApp("b", "B"))
            val reads = mutableListOf<String>()
            val cursors = mutableListOf<Int>()
            var scans = 0
            var draws = 0
            var delta: PackageChanges? = PackageChanges(8, listOf("a"))
            var checkCache: () -> Unit = {}

            override fun all(): List<PhoneApp> {
                scans++
                return records.values.toList()
            }

            override fun changes(since: Int): PackageChanges? {
                checkCache()
                cursors += since
                return delta?.takeIf { it.next > since }
            }

            override fun find(name: String): PhoneApp? {
                reads += name
                return records[name]
            }

            override fun icon(name: String): Bitmap {
                draws++
                return createBitmap(96, 96)
            }
        }

    private fun source() = PackageManagerPhoneApps(packages, dir)

    @Test
    fun restartShowsCachedRowsBeforeQueryAndRestoresIcons() = runBlocking {
        val first = source()
        first.refresh()
        val before = assertNotNull(first.apps.value)
        assertNotNull(first.icon(before.first()))
        val next = source()
        packages.checkCache = { assertEquals(before, next.apps.value) }
        next.refresh()
        assertNotNull(next.icon(before.first()))
        assertEquals(listOf(0, 8), packages.cursors)
        assertEquals(1, packages.scans)
        assertEquals(1, packages.draws)
    }

    @Test
    fun updatesOnlyAffectedRowsAndKeepsTheNewCursorAcrossRestarts() = runBlocking {
        val picker = source()
        picker.refresh()
        val before = assertNotNull(picker.apps.value)
        before.forEach { assertNotNull(picker.icon(it)) }
        packages.delta = PackageChanges(12, listOf("a", "c", "a"))
        packages.records["a"] = PhoneApp("a", "Updated")
        packages.records["c"] = PhoneApp("c", "New")
        picker.refresh()
        val after = assertNotNull(picker.apps.value)
        assertNotEquals(before.first().iconKey, after.first().iconKey)
        assertEquals("Updated", after.first().label)
        assertEquals(before[1], after[1])
        assertNull(picker.icon(before.first()))
        after.forEach { assertNotNull(picker.icon(it)) }
        assertEquals(4, packages.draws)
        packages.delta = PackageChanges(14, listOf("b"))
        packages.records.remove("b")
        val restart = source()
        restart.refresh()
        assertEquals(listOf("a", "c"), restart.apps.value?.map { it.packageName })
        assertEquals(listOf("a", "c", "b"), packages.reads)
        assertEquals(listOf(0, 8, 12), packages.cursors)
        assertEquals(1, packages.scans)
        assertEquals(2, File(dir, "icons").listFiles()?.size)
    }

    @Test
    fun rebuildsAfterRebootConfigurationChangesCorruptionAndManualReload() = runBlocking {
        val picker = source()
        listOf(async { picker.refresh() }, async { picker.refresh() }).awaitAll()
        assertEquals(1, packages.scans)
        packages.boot++
        packages.delta = null
        picker.refresh()
        packages.resourcesKey = "zh"
        picker.refresh()
        picker.refresh(force = true)
        File(dir, "index-v1").writeText("broken")
        source().refresh()
        assertEquals(5, packages.scans)
        assertEquals(0, packages.cursors.last())
    }

    @Test
    fun failedCheckPreservesUsableRowsAndRetriesFromTheSameCursor() = runBlocking {
        source().refresh()
        val next = source()
        packages.checkCache = { error("offline") }
        assertFailsWith<IllegalStateException> { next.refresh() }
        assertEquals(2, next.apps.value?.size)
        packages.checkCache = {}
        next.refresh()
        assertEquals(8, packages.cursors.last())
    }
}
