package ocria

import java.io.File

/** Where the seven graphs and their charsets come from (a directory, or APK assets). */
interface ModelSource {
    fun has(name: String): Boolean
    fun read(name: String): ByteArray
}

class DirModelSource(private val dir: File) : ModelSource {
    init {
        require(dir.isDirectory) { "model dir missing: $dir" }
    }

    override fun has(name: String): Boolean = File(dir, name).isFile
    override fun read(name: String): ByteArray = File(dir, name).readBytes()
}
