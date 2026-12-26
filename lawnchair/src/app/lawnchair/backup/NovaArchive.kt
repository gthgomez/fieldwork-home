package app.lawnchair.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Only fixed staging paths are writable. Check the central directory, lengths and CRCs. */
internal object NovaArchive {
    private const val MIB = 1_048_576
    private const val MAX_ARCHIVE = 64 * MIB
    private val limits = mapOf("nova.db" to 32 * MIB, "nova.xml" to MIB)

    fun extract(
        input: InputStream,
        directory: File,
        move: (File, File) -> Boolean = File::renameTo,
    ) {
        val archive = File(directory, "source.zip")
        archive.outputStream().use { input.copyBounded(it, MAX_ARCHIVE) }
        ZipFile(archive).use { zip ->
            require(zip.size() in 2..4096)
            val pending = limits.toMutableMap()
            for (entry in zip.entries()) {
                val name = entry.name
                require(!name.startsWith('/') && '\\' !in name && ".." !in name.split('/'))
                if (name !in limits) continue
                val limit = requireNotNull(pending.remove(name))
                require(!entry.isDirectory && entry.size in 1L..limit.toLong())
                val temp = File(directory, "$name.part")
                val crc = temp.outputStream().use { out ->
                    zip.getInputStream(entry).use { it.copyBounded(out, limit) }
                }
                require(temp.length() == entry.size && crc == entry.crc)
                check(move(temp, File(directory, name))) { "Could not stage Nova file" }
            }
            require(pending.isEmpty())
        }
    }

    private fun InputStream.copyBounded(out: OutputStream, limit: Int): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val crc = CRC32()
        var total = 0
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(count > 0)
            total += count
            require(total <= limit)
            out.write(buffer, 0, count)
            crc.update(buffer, 0, count)
        }
        return crc.value
    }
}
