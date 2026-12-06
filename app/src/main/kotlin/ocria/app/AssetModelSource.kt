package ocria.app

import android.content.Context
import ocria.ModelSource
import java.io.File
import java.io.InputStream

/** Models packaged in the APK under `assets/<prefix>/`. */
class AssetModelSource(private val ctx: Context, private val prefix: String = "models") : ModelSource {

    override fun has(name: String): Boolean = runCatching {
        ctx.assets.open("$prefix/$name").close(); true
    }.getOrDefault(false)

    override fun read(name: String): ByteArray =
        ctx.assets.open("$prefix/$name").use { it.readBytes() }
}

/** Models copied to a directory (first-run cache, or a user-supplied model dir). */
class FileModelSource(private val dir: File) : ModelSource {
    override fun has(name: String): Boolean = File(dir, name).isFile
    override fun read(name: String): ByteArray = File(dir, name).readBytes()
}

internal fun InputStream.readAll(): ByteArray = use { it.readBytes() }
