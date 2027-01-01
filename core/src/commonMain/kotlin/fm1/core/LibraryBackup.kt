package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Counts of what a backup holds, for a short line in the UI. */
data class BackupSummary(
    val cells: Int,
    val wish: Int,
    val fav: Int,
    val tried: Int,
    val queue: Int,
    val history: Int,
    val settings: Int,
    val updatedAt: Long,
)

/**
 * One file that holds everything a user can lose when the phone is wiped: the library
 * (marks, notes, tags, queue, history) and the handful of app settings worth carrying.
 * It is written to a private GitHub Gist or exported through the system file picker.
 */
@Serializable
data class LibraryBackup(
    val format: Int = FORMAT,
    val app: String = APP,
    val kind: String = KIND,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val device: String = "",
    val library: Library = Library(),
    val settings: Map<String, Cell> = emptyMap(),
) {
    /** Both backups together. Cells and settings keep the newest value per key; merging twice changes nothing. */
    fun merge(o: LibraryBackup): LibraryBackup {
        val keys = settings.keys + o.settings.keys
        val mergedSettings = keys.associateWith { k ->
            listOfNotNull(settings[k], o.settings[k]).maxWith(compareBy({ it.at }, { it.v }))
        }
        val oldest = listOf(createdAt, o.createdAt).filter { it > 0 }.minOrNull() ?: 0L
        val newest = maxOf(updatedAt, o.updatedAt)
        val who = when {
            updatedAt > o.updatedAt -> device
            updatedAt < o.updatedAt -> o.device
            else -> maxOf(device, o.device)
        }
        return LibraryBackup(
            format = maxOf(format, o.format),
            app = APP,
            kind = KIND,
            createdAt = oldest,
            updatedAt = newest,
            device = who,
            library = library.merge(o.library),
            settings = mergedSettings,
        )
    }

    fun summary(): BackupSummary {
        val marks = library.cells.keys.map { library.mark(it) }
        return BackupSummary(
            cells = library.cells.size,
            wish = marks.count { it.wish },
            fav = marks.count { it.fav },
            tried = marks.count { it.tried },
            queue = marks.count { it.queue != null },
            history = library.history.size,
            settings = settings.size,
            updatedAt = updatedAt,
        )
    }

    fun toJson(): String {
        val text = json.encodeToString(this)
        require(text.encodeToByteArray().size <= MAX_BYTES) { "The backup is larger than ${MAX_BYTES / 1024} KB" }
        return text
    }

    companion object {
        const val FORMAT = 1
        const val APP = "fm1-crate"
        const val KIND = "library"
        const val MAX_BYTES = 512 * 1024
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** Throws when [text] is not a backup this version can read: wrong app/kind, newer format, or too large. */
        fun fromJson(text: String): LibraryBackup {
            require(text.encodeToByteArray().size <= MAX_BYTES) { "The backup file is larger than ${MAX_BYTES / 1024} KB" }
            val obj = runCatching { Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                ?: throw IllegalArgumentException("That is not an fm1-assistant library backup")
            for (k in listOf("format", "app", "kind", "library")) require(k in obj) { "That is not an fm1-assistant library backup" }
            val b = json.decodeFromString<LibraryBackup>(text)
            require(b.app == APP && b.kind == KIND) { "That is not an fm1-assistant library backup" }
            require(b.format <= FORMAT) { "This backup was made by a newer version of the app" }
            require(b.library.format <= Library.FORMAT) { "This backup was made by a newer version of the app" }
            return b
        }
    }
}

/** A fresh backup of the current library and settings. [createdAt] stays the first backup time when known. */
fun buildLibraryBackup(
    library: Library,
    settings: Map<String, Cell>,
    device: String,
    now: Long,
    createdAt: Long = 0,
): LibraryBackup = LibraryBackup(
    format = LibraryBackup.FORMAT,
    app = LibraryBackup.APP,
    kind = LibraryBackup.KIND,
    createdAt = if (createdAt > 0) createdAt else now,
    updatedAt = now,
    device = device,
    library = library,
    settings = settings,
)