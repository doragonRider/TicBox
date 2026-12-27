package dev.ticbox.companion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import dev.ticbox.companion.ui.PhoneApp
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal data class AppSnapshot(
    val boot: Int,
    val resources: String,
    val cursor: Int,
    val apps: List<PhoneApp>,
)

/** Disposable private cache. The package cursor and the rows it describes commit together. */
internal class PhoneAppCache(private val directory: File) {
    private val index = AtomicFile(File(directory, "index-v1"))
    private val icons = File(directory, "icons")

    fun read(): AppSnapshot? = runCatching {
        index.openRead().buffered().use { stream ->
            val input = DataInputStream(stream)
            val boot = input.readInt()
            val resources = input.readUTF()
            val cursor = input.readInt().also { require(it >= 0) }
            val count = input.readInt().also { require(it in 0..100_000) }
            val apps =
                List(count) {
                    PhoneApp(
                        input.readUTF(),
                        input.readUTF(),
                        input.readBoolean(),
                        input.readBoolean(),
                        input.readLong(),
                        UUID.fromString(input.readUTF()).toString(),
                    )
                }
            require(input.read() == -1 && apps.distinctBy { it.packageName }.size == count)
            AppSnapshot(boot, resources, cursor, apps)
        }
    }
        .getOrNull()

    fun write(snapshot: AppSnapshot) {
        index.save { stream ->
            val output = DataOutputStream(stream.buffered())
            output.writeInt(snapshot.boot)
            output.writeUTF(snapshot.resources)
            output.writeInt(snapshot.cursor)
            output.writeInt(snapshot.apps.size)
            for (app in snapshot.apps) {
                output.writeUTF(app.packageName)
                output.writeUTF(app.label)
                output.writeBoolean(app.system)
                output.writeBoolean(app.internet)
                output.writeLong(app.installedAt)
                output.writeUTF(app.iconKey)
            }
            output.flush()
        }
    }

    fun readIcon(key: String): Bitmap? {
        val file = File(icons, key)
        if (!file.isFile) return null
        return BitmapFactory.decodeFile(file.path)
    }

    fun writeIcon(key: String, bitmap: Bitmap) {
        AtomicFile(File(icons, key)).save {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    fun prune(keep: Set<String>) {
        icons.listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    private inline fun AtomicFile.save(write: (FileOutputStream) -> Unit) {
        val stream =
            try {
                startWrite()
            } catch (_: java.io.IOException) {
                return
            }
        try {
            write(stream)
            finishWrite(stream)
        } catch (_: Exception) {
            // Storage pressure or cache eviction must not suppress a good in-memory result.
            failWrite(stream)
        }
    }
}
