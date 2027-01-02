package fm1.core

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A locally picked `.fwsc` attached to a hub/saved record that has no downloadable package of its own. */
@Serializable
data class LocalFirmwareFile(
    val id: String,
    val fileName: String,
    val storedName: String,
    val size: Long,
    val sha256: String,
    val product: String,
    val addedAt: Long,
)

/**
 * Files picked on this phone and attached to firmware records (link-only or external-install entries,
 * or ones without a package). The bytes live in [dir]/&lt;id&gt;.fwsc, the index in index.json (atomic swap).
 * A file is only accepted when it is a real FM-1 `.fwsc` package.
 */
class LocalFirmwareStore(private val dir: File) {
    private val indexFile get() = File(dir, "index.json")

    private fun load(): Map<String, LocalFirmwareFile> =
        runCatching { Json.decodeFromString<Map<String, LocalFirmwareFile>>(indexFile.readText()) }.getOrDefault(emptyMap())

    private fun save(m: Map<String, LocalFirmwareFile>) {
        dir.mkdirs()
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(Json.encodeToString(m))
        if (!tmp.renameTo(indexFile)) { indexFile.writeText(Json.encodeToString(m)); tmp.delete() }
    }

    fun all(): Map<String, LocalFirmwareFile> = load()

    fun get(id: String): LocalFirmwareFile? = load()[id]

    /** Stores [bytes] picked as [fileName] for record [id]; validates the name, size and package identity. */
    fun attach(id: String, fileName: String, bytes: ByteArray, now: Long): LocalFirmwareFile {
        require(id.isNotBlank()) { "Не указана прошивка для файла" }
        require(fileName.endsWith(".fwsc", ignoreCase = true)) { "Это не файл прошивки (.fwsc)" }
        require(bytes.isNotEmpty()) { "Файл пустой" }
        require(bytes.size <= MAX_FIRMWARE_BYTES) { "Файл слишком большой (больше ${MAX_FIRMWARE_BYTES / 1024 / 1024} МБ)" }
        val pkg = runCatching { FirmwarePackage.parse(bytes) }.getOrNull() ?: throw IllegalArgumentException("В файле нет корректной прошивки FM-1")
        dir.mkdirs()
        val name = safeName(id) + ".fwsc"
        val old = load()[id]
        val target = File(dir, name)
        val tmp = File(dir, name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) { target.writeBytes(bytes); tmp.delete() }
        old?.storedName?.takeIf { it != name }?.let { File(dir, it).delete() }
        val f = LocalFirmwareFile(
            id = id,
            fileName = fileName.substringAfterLast('/').take(120),
            storedName = name,
            size = bytes.size.toLong(),
            sha256 = sha256Hex(bytes),
            product = pkg.product,
            addedAt = now,
        )
        save(load() + (id to f))
        return f
    }

    /** The stored file for [id], or null when it was deleted on disk. */
    fun file(id: String): File? = load()[id]?.let { f -> File(dir, f.storedName).takeIf { it.isFile } }

    /** Removes the attached file (the index entry and the bytes). */
    fun detach(id: String) {
        val m = load()
        m[id]?.let { File(dir, it.storedName).delete() }
        save(m - id)
    }

    private fun safeName(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
}