package app.moonrake.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Moonraker's objects vary with the printer's config and version, so they are read with tolerant
 * accessors instead of generated serializers: a missing or odd field becomes null, never a crash.
 */

val MoonJson: Json = Json { isLenient = false; ignoreUnknownKeys = true; allowSpecialFloatingPointValues = true }

fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): JsonArray? = this as? JsonArray

fun JsonElement?.num(): Double? {
    val p = this as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.doubleOrNull?.takeIf { it.isFinite() }
}

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
fun JsonObject.num(key: String): Double? = this[key].num()
fun JsonObject.int(key: String): Int? = this[key].num()?.toInt()
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.num()?.toLong() }
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

fun JsonArray.nums(): List<Double>? {
    val out = map { it.num() }
    return if (out.any { it == null }) null else out.filterNotNull()
}

/** A `[[x, y], ...]` style matrix. Null when any row is malformed. */
fun JsonArray.matrix(): List<List<Double>>? {
    val rows = map { it.arr()?.nums() }
    return if (rows.any { it == null }) null else rows.filterNotNull()
}
