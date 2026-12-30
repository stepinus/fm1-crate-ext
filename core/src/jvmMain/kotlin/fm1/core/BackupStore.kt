package fm1.core

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Stores verified full-flash backups under `root/<uuid>/image.bin` + `backup.json`.
 * Images are written to `.part` files and only renamed into place after the bytes are flushed,
 * so an interrupted backup can never appear in [list].
 */
class BackupStore(val root: File, private val available: (File) -> Long = { it.usableSpace }) {
    private val idPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    private fun directory(id: String): File {
        require(idPattern.matches(id)) { "Backup id is invalid" }
        return File(root, id)
    }

    private fun durable(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }

    /**
     * Saves a full 1 MiB image atomically. [firmwareName] and [product] come from the unit/probe.
     * Returns the persisted metadata; throws without leaving a visible backup on any failure.
     */
    fun save(
        bytes: ByteArray,
        firmwareName: String,
        product: String,
        createdAt: Long,
        flashId: Long,
        chipKey: Int,
        uid: String?,
    ): BackupMeta {
        require(bytes.size == RomImage.SIZE) { "Backup image must be ${RomImage.SIZE} bytes" }
        val meta = BackupMeta(
            id = UUID.randomUUID().toString(),
            firmwareName = firmwareName.trim().ifEmpty { product.ifBlank { "FM-1 firmware" } },
            product = product.trim(),
            createdAt = createdAt,
            sha256 = sha256Hex(bytes),
            flashId = flashId,
            chipKey = chipKey,
            uid = uid,
            size = bytes.size,
        )
        BackupJson.validate(meta)
        val dir = directory(meta.id)
        check(root.isDirectory || root.mkdirs()) { "Backup • cannot create storage" }
        check(available(root) >= bytes.size + 65_536L) { "Backup • insufficient free space" }
        check(dir.mkdir()) { "Backup • cannot create directory" }
        val image = File(dir, IMAGE_NAME)
        val manifest = File(dir, MANIFEST_NAME)
        try {
            val imagePart = File(dir, "$IMAGE_NAME.part")
            durable(imagePart, bytes)
            check(imagePart.renameTo(image)) { "Backup • cannot finalise image" }
            val manifestPart = File(dir, "$MANIFEST_NAME.part")
            durable(manifestPart, BackupJson.encode(meta).toByteArray(Charsets.UTF_8))
            check(manifestPart.renameTo(manifest)) { "Backup • cannot finalise metadata" }
            check(list().singleOrNull { it.id == meta.id } == meta) { "Backup • manifest read-back failed" }
            check(load(meta).contentEquals(bytes)) { "Backup • image read-back failed" }
            return meta
        } catch (failure: Throwable) {
            runCatching { dir.deleteRecursively() }
            throw failure
        }
    }

    /** All complete, valid backups, newest first. Incomplete/corrupt directories are ignored. */
    fun list(): List<BackupMeta> = root.listFiles().orEmpty()
        .filter { it.isDirectory }
        .mapNotNull { dir -> runCatching { readMeta(dir) }.getOrNull() }
        .sortedWith(compareByDescending<BackupMeta> { it.createdAt }.thenByDescending { it.id })

    private fun readMeta(dir: File): BackupMeta {
        val manifest = File(dir, MANIFEST_NAME)
        require(manifest.length() in 1..16384) { "Backup metadata missing" }
        val meta = BackupJson.decode(manifest.readText(Charsets.UTF_8))
        require(meta.id == dir.name) { "Backup directory does not match metadata" }
        val image = File(dir, IMAGE_NAME)
        require(image.isFile && image.length() == meta.size.toLong()) { "Backup image is missing or wrong size" }
        return meta
    }

    /** Loads and verifies an image against its metadata; refuses corrupt or changed data. */
    fun load(meta: BackupMeta): ByteArray {
        BackupJson.validate(meta)
        val dir = directory(meta.id)
        val image = File(dir, IMAGE_NAME)
        require(image.isFile && image.length() == meta.size.toLong()) { "Backup image is missing or wrong size" }
        val bytes = image.readBytes()
        require(sha256Hex(bytes) == meta.sha256.lowercase()) { "Backup image SHA-256 differs from metadata" }
        return bytes
    }

    /** Re-reads metadata from disk before a destructive restore and verifies the image. */
    fun loadForWrite(meta: BackupMeta): ByteArray {
        val current = list().singleOrNull { it.id == meta.id } ?: error("Backup is missing or corrupt")
        check(current == meta) { "Backup metadata changed" }
        return load(current)
    }

    companion object {
        const val IMAGE_NAME = "image.bin"
        const val MANIFEST_NAME = "backup.json"
    }
}