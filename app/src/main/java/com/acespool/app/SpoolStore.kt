package com.acespool.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** A spool the user owns. [shortCode] is set once it exists in their 3dfilamentprofiles.com account. */
data class Spool(
    val id: String,
    val brand: String,
    val material: String,
    val name: String,
    val tag: TagData,
    val remainingG: Int,
    val notes: String = "",
    /** UIDs of the tags on this spool, as plain upper-case hex. */
    val tagIds: List<String> = emptyList(),
    val onlineId: Int? = null,
    val shortCode: String? = null,
    /** False while the temperatures are only a guess from the type. */
    val hasDetails: Boolean = true,
    /** Has changes that the account does not know about yet. */
    val dirty: Boolean = false,
    val changedAt: Long = 0,
) {
    val title get() = listOf(brand, name).filter { it.isNotBlank() }.joinToString(" ").ifBlank { tag.type }

    fun matches(words: List<String>) =
        "$brand $material $name $notes ${tag.sku} ${tag.hex} ${shortCode ?: ""}".lowercase()
            .let { text -> words.all { it in text } }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("brand", brand).put("material", material).put("name", name)
        .put("remaining", remainingG).put("notes", notes).put("tagIds", JSONArray(tagIds))
        .put("onlineId", onlineId).put("shortCode", shortCode)
        .put("hasDetails", hasDetails).put("dirty", dirty).put("changedAt", changedAt)
        .put("sku", tag.sku).put("tagBrand", tag.brand).put("type", tag.type).put("rgb", tag.rgb)
        .put("nozzleMin", tag.nozzleMin).put("nozzleMax", tag.nozzleMax)
        .put("bedMin", tag.bedMin).put("bedMax", tag.bedMax)
        .put("diameter", tag.diameter).put("length", tag.lengthM).put("weight", tag.weightG)

    companion object {
        fun fromJson(o: JSONObject) = Spool(
            id = o.getString("id"), brand = o.getString("brand"), material = o.getString("material"),
            name = o.getString("name"), remainingG = o.getInt("remaining"), notes = o.optString("notes"),
            tagIds = o.optJSONArray("tagIds").strings(),
            onlineId = if (o.isNull("onlineId")) null else o.getInt("onlineId"),
            shortCode = o.text("shortCode"),
            hasDetails = o.optBoolean("hasDetails", true),
            dirty = o.optBoolean("dirty"), changedAt = o.optLong("changedAt"),
            tag = TagData(
                o.getString("sku"), o.getString("tagBrand"), o.getString("type"), o.getInt("rgb"),
                o.getInt("nozzleMin"), o.getInt("nozzleMax"), o.getInt("bedMin"), o.getInt("bedMax"),
                o.getInt("diameter"), o.getInt("length"), o.getInt("weight"),
            ),
        )
    }
}

fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONObject.text(key: String): String? = if (isNull(key)) null else getString(key).ifBlank { null }

/** My spools, kept in one JSON file. Safe to use from any thread. */
class SpoolStore(private val file: File) {
    private val backup = File(file.path + ".bak")
    private val spools = LinkedHashMap<String, Spool>()
    private var clock = 0L
    private var marker: String? = null

    /** Where the next incremental sync starts; null asks for a full one. */
    var syncedUntil: String?
        @Synchronized get() = marker
        @Synchronized set(value) {
            marker = value
            save()
        }

    init {
        // The backup only exists if the app died halfway through saving.
        val source = if (file.exists()) file else backup
        if (source.exists()) {
            val o = JSONObject(source.readText())
            for (s in o.getJSONArray("spools").objects().map(Spool::fromJson)) spools[s.id] = s
            clock = spools.values.maxOfOrNull { it.changedAt } ?: 0
            marker = o.text("syncedUntil")
        }
    }

    /** Most recently changed first. */
    @Synchronized fun all(): List<Spool> = spools.values.sortedByDescending { it.changedAt }

    @Synchronized fun get(id: String): Spool? = spools[id]

    @Synchronized fun byTag(uid: String): Spool? = spools.values.firstOrNull { uid in it.tagIds }

    /** Stores a change made by the user. */
    @Synchronized fun put(spool: Spool): Spool {
        val s = spool.copy(dirty = spool.onlineId != null, changedAt = tick())
        spools[s.id] = s
        save()
        return s
    }

    /** Edits the stored copy without marking it as changed by the user. */
    @Synchronized fun amend(id: String, change: (Spool) -> Spool) {
        spools[id] = change(spools[id] ?: return)
        save()
    }

    /** Stores a spool that came from the account. */
    @Synchronized fun add(spool: Spool) {
        spools[spool.id] = spool.copy(changedAt = tick())
        save()
    }

    @Synchronized fun remove(ids: Collection<String>) {
        if (spools.keys.removeAll(ids.toSet())) save()
    }

    /** A physical tag sits on one spool, so linking it here takes it off any other. */
    @Synchronized fun linkTag(id: String, uid: String) {
        val target = spools[id] ?: return
        for (other in spools.values.filter { it.id != id && uid in it.tagIds }) {
            put(other.copy(tagIds = other.tagIds - uid))
        }
        if (uid !in target.tagIds) put(target.copy(tagIds = target.tagIds + uid))
    }

    private fun tick(): Long {
        clock = maxOf(clock + 1, System.currentTimeMillis())
        return clock
    }

    private fun save() {
        val json = JSONObject().put("syncedUntil", marker)
            .put("spools", JSONArray().also { a -> spools.values.forEach { a.put(it.toJson()) } })
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        if (file.exists()) {
            backup.delete()
            file.renameTo(backup)
        }
        if (!tmp.renameTo(file)) throw IOException("Could not save ${file.name}")
        backup.delete()
    }
}
