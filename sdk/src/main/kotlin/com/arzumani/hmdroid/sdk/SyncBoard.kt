package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.*
import java.time.Instant

/** What a photo app declares about following the board (§17). */
class PhotoSyncDeclaration private constructor(val path: String, private val rows: Map<String, Set<String>>, val corrections: Boolean) {
    fun allows(row: String, direction: String) = direction in rows[row].orEmpty()
    companion object {
        fun of(contract: AppContract): PhotoSyncDeclaration? {
            val value = contract.document["photo_sync"] as? JsonObject ?: return null
            val path = value.text("path") ?: throw ProtocolException("Missing photo sync path")
            contract.route(path)
            return PhotoSyncDeclaration(path, (value["rows"] as? JsonObject).orEmpty().mapValues { (_, directions) ->
                (directions as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
            }, (value["corrections"] as? JsonPrimitive)?.booleanOrNull == true)
        }
    }
}

/**
 * The account's one photo policy (§4). A row or value this client does not know refuses the whole board:
 * a device never acts on a policy it only partly understands.
 */
class SyncBoard(board: JsonObject) {
    val revision: Long
    val app: String?
    val sync: Boolean
    /** Free up space for items delivered at least this long ago; null while off. */
    val cleanupDays: Int?
    val keepFavourites: Boolean
    private val rows: Map<String, Pair<String, Instant?>>

    init {
        revision = (board["revision"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 } ?: throw ProtocolException("Invalid photo sync revision")
        sync = (board["sync"] as? JsonPrimitive)?.booleanOrNull ?: throw ProtocolException("Invalid photo sync state")
        app = board.text("app")?.takeIf { it.isNotEmpty() }
        val cleanup = board["cleanup"] as? JsonObject ?: throw ProtocolException("Invalid photo cleanup rule")
        keepFavourites = (cleanup["keep_favourites"] as? JsonPrimitive)?.booleanOrNull ?: throw ProtocolException("Invalid photo cleanup rule")
        cleanupDays = cleanup["after_days"]?.takeUnless { it == JsonNull }?.let {
            (it as? JsonPrimitive)?.intOrNull?.takeIf { days -> days in 1..3650 } ?: throw ProtocolException("Invalid photo cleanup age")
        }
        val values = board["rows"] as? JsonObject ?: throw ProtocolException("Missing photo sync rows")
        if (values.keys != ROWS || board.text("preset") !in PRESETS) throw UnknownPolicy()
        rows = values.mapValues { (_, row) ->
            val fields = row as? JsonObject ?: throw UnknownPolicy()
            val value = fields.text("value")
            val allowed = (fields["allowed"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull } ?: throw UnknownPolicy()
            if (value == null || "off" !in allowed || value !in allowed || !DIRECTIONS.containsAll(allowed)) throw UnknownPolicy()
            value to fields.text("since")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrElse { throw ProtocolException("Invalid photo sync activation") } }
        }
    }

    /** With sync off this is the upload-only client of before the board. */
    val uploadsNewItems: Boolean get() = !sync || app != null && rows.getValue("new_items").first == TO_HMFOTO

    /** When [row] began to act in [direction], or null while it does not. A change made before that is never acted on. */
    fun since(row: String, direction: String, declaration: PhotoSyncDeclaration?): Instant? {
        val (value, since) = rows.getValue(row)
        if (!sync || app != "hmfoto" || declaration?.allows(row, direction) != true || value != "both" && value != direction) return null
        return since ?: throw ProtocolException("Missing photo sync activation")
    }

    /** The rule for freeing space, or null while there is none. */
    val cleans: Boolean get() = sync && app == "hmfoto" && cleanupDays != null

    class UnknownPolicy : RuntimeException("Update HMC on this device to use these photo sync settings")
    companion object {
        const val TO_HMFOTO = "to_hmfoto"
        const val TO_DEVICE = "to_device"
        private val ROWS = setOf("new_items", "new_albums", "album_contents", "deleted_items", "deleted_albums")
        private val DIRECTIONS = setOf("off", TO_HMFOTO, TO_DEVICE, "both")
        private val PRESETS = setOf("equal", "hmfoto_primary", "device_primary", "custom")
    }
}

/** Null on an HMC from before the board, where uploads keep their old rule. A failed read is an error, never an old policy. */
fun HmcClient.readSyncBoard(): SyncBoard? {
    val version = apps().text("contract")?.let(ContractVersion::parse) ?: return null
    return if (version.major == 1 && version.minor < 66 || version.major < 1) null else SyncBoard(syncBoard())
}
