package app.moonrake.core.files

import app.moonrake.core.model.arr
import app.moonrake.core.model.int
import app.moonrake.core.model.long
import app.moonrake.core.model.num
import app.moonrake.core.model.str
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class Thumbnail(val width: Int, val height: Int, val path: String)

/** Slicer metadata of a G-code file. Everything except the path may be missing. */
data class FileMeta(
    /** Path below the gcodes folder, as used by Moonraker. */
    val path: String,
    val size: Long = 0,
    val modified: Double = 0.0,
    val slicer: String? = null,
    val estimatedTime: Double? = null,
    val layerHeight: Double? = null,
    val firstLayerHeight: Double? = null,
    val objectHeight: Double? = null,
    val layerCount: Int? = null,
    val filamentTotal: Double? = null,
    val filamentWeight: Double? = null,
    val filamentName: String? = null,
    val filamentType: String? = null,
    val nozzleTemp: Double? = null,
    val bedTemp: Double? = null,
    val gcodeStart: Long? = null,
    val gcodeEnd: Long? = null,
    val lastPrinted: Double? = null,
    val thumbnails: List<Thumbnail> = emptyList(),
) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/', "")

    /** The smallest thumbnail at least [px] wide, or else the largest there is. */
    fun thumbnail(px: Int): Thumbnail? =
        thumbnails.filter { it.width >= px }.minByOrNull { it.width } ?: thumbnails.maxByOrNull { it.width }

    /** Thumbnail paths are relative to the folder of the G-code file. */
    fun thumbnailPath(px: Int): String? = thumbnail(px)?.let { if (folder.isEmpty()) it.path else "$folder/${it.path}" }
}

data class Folder(val path: String, val modified: Double) {
    val name: String get() = path.substringAfterLast('/')
}

data class Listing(val folders: List<Folder>, val files: List<FileMeta>, val freeBytes: Long?)

enum class FileSort(val label: String) { Newest("Newest"), Name("Name"), Size("Size"), Time("Print time") }

object Files {
    const val ROOT = "gcodes"
    private val EXTENSIONS = setOf("gcode", "g", "gco", "ufp", "nc", "bgcode")

    fun printable(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    fun meta(o: JsonObject, path: String): FileMeta = FileMeta(
        path = path,
        size = o.long("size") ?: 0,
        modified = o.num("modified") ?: 0.0,
        slicer = o.str("slicer")?.let { s -> listOfNotNull(s, o.str("slicer_version")).joinToString(" ") },
        estimatedTime = o.num("estimated_time")?.takeIf { it > 0 },
        layerHeight = o.num("layer_height"),
        firstLayerHeight = o.num("first_layer_height"),
        objectHeight = o.num("object_height"),
        layerCount = o.int("layer_count"),
        filamentTotal = o.num("filament_total")?.takeIf { it > 0 },
        filamentWeight = o.num("filament_weight_total")?.takeIf { it > 0 },
        filamentName = o.str("filament_name")?.takeIf { it.isNotBlank() },
        filamentType = o.str("filament_type")?.takeIf { it.isNotBlank() },
        nozzleTemp = o.num("first_layer_extr_temp")?.takeIf { it > 0 },
        bedTemp = o.num("first_layer_bed_temp")?.takeIf { it > 0 },
        gcodeStart = o.long("gcode_start_byte"),
        gcodeEnd = o.long("gcode_end_byte"),
        lastPrinted = o.num("print_start_time")?.takeIf { it > 0 },
        thumbnails = o.arr("thumbnails").orEmpty().mapNotNull { e ->
            val t = e as? JsonObject ?: return@mapNotNull null
            Thumbnail(t.int("width") ?: return@mapNotNull null, t.int("height") ?: 0, t.str("relative_path") ?: return@mapNotNull null)
        },
    )

    /** Result of server.files.get_directory with extended=true. [folder] is relative to the gcodes root. */
    fun listing(result: JsonElement, folder: String): Listing {
        val o = result as? JsonObject ?: return Listing(emptyList(), emptyList(), null)
        fun join(name: String) = if (folder.isEmpty()) name else "$folder/$name"
        return Listing(
            folders = o.arr("dirs").orEmpty().mapNotNull { e ->
                val d = e as? JsonObject ?: return@mapNotNull null
                val name = d.str("dirname") ?: return@mapNotNull null
                if (name.startsWith(".")) null else Folder(join(name), d.num("modified") ?: 0.0)
            },
            files = o.arr("files").orEmpty().mapNotNull { e ->
                val f = e as? JsonObject ?: return@mapNotNull null
                val name = f.str("filename") ?: return@mapNotNull null
                if (printable(name)) meta(f, join(name)) else null
            },
            freeBytes = (o["disk_usage"] as? JsonObject)?.long("free"),
        )
    }

    /** Result of server.files.list: every file below the root, without slicer metadata. */
    fun all(result: JsonElement): List<FileMeta> = result.arr().orEmpty().mapNotNull { e ->
        val f = e as? JsonObject ?: return@mapNotNull null
        val path = f.str("path") ?: f.str("filename") ?: return@mapNotNull null
        if (printable(path) && !path.split('/').any { it.startsWith(".") }) meta(f, path) else null
    }

    fun sort(files: List<FileMeta>, by: FileSort): List<FileMeta> = when (by) {
        FileSort.Newest -> files.sortedByDescending { it.modified }
        FileSort.Name -> files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        FileSort.Size -> files.sortedByDescending { it.size }
        FileSort.Time -> files.sortedByDescending { it.estimatedTime ?: -1.0 }
    }

    /** Every word must appear somewhere in the path. */
    fun search(files: List<FileMeta>, query: String): List<FileMeta> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (words.isEmpty()) files else files.filter { f -> f.path.lowercase().let { p -> words.all { it in p } } }
    }
}
