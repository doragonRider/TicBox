package dev.ticbox.companion

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import dev.ticbox.companion.ui.PhoneApp
import dev.ticbox.companion.ui.PhoneAppsSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PackageChanges(val next: Int, val names: List<String>)

internal interface PhonePackages {
    val boot: Int
    val resourcesKey: String

    fun changes(since: Int): PackageChanges?

    fun all(): List<PhoneApp>

    fun find(name: String): PhoneApp?

    fun icon(name: String): Bitmap?
}

private const val ICON_SIZE = 96

private class AndroidPackages(private val context: Context) : PhonePackages {
    private val pm = context.packageManager
    private val flags = PackageManager.PackageInfoFlags.of(0)
    override val boot
        get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    override val resourcesKey
        get() =
            context.resources.configuration.run {
                "${locales.toLanguageTags()}:${densityDpi}:${uiMode and Configuration.UI_MODE_NIGHT_MASK}"
            }

    override fun changes(since: Int) =
        pm.getChangedPackages(since)?.let { PackageChanges(it.sequenceNumber, it.packageNames) }

    override fun all() = pm.getInstalledPackages(flags).mapNotNull(::describe)

    override fun find(name: String): PhoneApp? =
        try {
            describe(pm.getPackageInfo(name, flags))
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    private fun describe(info: android.content.pm.PackageInfo): PhoneApp? {
        if (info.packageName == context.packageName) return null
        val application = info.applicationInfo ?: return null
        return PhoneApp(
            packageName = info.packageName,
            label = application.loadLabel(pm).toString(),
            system =
                application.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            internet =
                pm.checkPermission(Manifest.permission.INTERNET, info.packageName) ==
                    PackageManager.PERMISSION_GRANTED,
            installedAt = info.firstInstallTime,
        )
    }

    override fun icon(name: String): Bitmap? {
        val drawable =
            try {
                pm.getApplicationIcon(name)
            } catch (_: PackageManager.NameNotFoundException) {
                return null
            }
        val bitmap = createBitmap(ICON_SIZE, ICON_SIZE)
        drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }
}

/** Shared by the two pickers. No package observer, background service or periodic work. */
class PackageManagerPhoneApps
internal constructor(private val packages: PhonePackages, directory: File) : PhoneAppsSource {
    constructor(
        context: Context
    ) : this(AndroidPackages(context), File(context.cacheDir, "phone-apps"))

    private val cache = PhoneAppCache(directory)
    private val refreshLock = Mutex()
    private val iconLock = Mutex()
    private val icons = LruCache<String, ImageBitmap>(128)
    private val installed = MutableStateFlow<List<PhoneApp>?>(null)
    override val apps = installed.asStateFlow()
    private var snapshot: AppSnapshot? = null

    override suspend fun refresh(force: Boolean) =
        withContext(Dispatchers.IO) {
            refreshLock.withLock {
                val old =
                    snapshot
                        ?: cache.read()?.also {
                            snapshot = it
                            installed.value = it.apps
                        }
                val boot = packages.boot
                val resources = packages.resourcesKey
                val next =
                    if (
                        force ||
                            old == null ||
                            boot < 0 ||
                            old.boot != boot ||
                            old.resources != resources
                    ) {
                        // Sample BEFORE enumeration. A concurrent install must be seen on the next
                        // check.
                        val cursor = packages.changes(0)?.next ?: 0
                        AppSnapshot(boot, resources, cursor, packages.all().map { it.versioned() })
                    } else {
                        val changes = packages.changes(old.cursor) ?: return@withLock
                        val rows = old.apps.associateByTo(LinkedHashMap()) { it.packageName }
                        for (name in changes.names.distinct()) {
                            val app = packages.find(name)
                            if (app == null) rows.remove(name) else rows[name] = app.versioned()
                        }
                        AppSnapshot(boot, resources, changes.next, rows.values.toList())
                    }
                snapshot = next
                installed.value = next.apps
                cache.write(next)
                iconLock.withLock {
                    val keep = next.apps.mapTo(HashSet()) { it.iconKey }
                    icons.snapshot().keys.filterNot(keep::contains).forEach(icons::remove)
                    cache.prune(keep)
                }
            }
        }

    // Use a new file name even for an in-place update with unchanged label/version.
    private fun PhoneApp.versioned() = copy(iconKey = UUID.randomUUID().toString())

    override suspend fun icon(app: PhoneApp): ImageBitmap? {
        icons.get(app.iconKey)?.let {
            return it
        }
        return withContext(Dispatchers.IO) {
            iconLock.withLock {
                icons.get(app.iconKey)?.let {
                    return@withLock it
                }
                if (installed.value?.contains(app) != true) return@withLock null
                val bitmap =
                    cache.readIcon(app.iconKey)
                        ?: packages.icon(app.packageName)?.also {
                            cache.writeIcon(app.iconKey, it)
                        }
                bitmap?.asImageBitmap()?.also { icons.put(app.iconKey, it) }
            }
        }
    }
}
