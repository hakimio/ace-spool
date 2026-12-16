package com.acespool.app

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

class HttpReply(val status: Int, val body: String, val quotaLeft: String? = null, val quotaLimit: String? = null)

fun interface HttpTransport {
    fun send(method: String, url: String, key: String, body: String?): HttpReply
}

object UrlTransport : HttpTransport {
    override fun send(method: String, url: String, key: String, body: String?): HttpReply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.instanceFollowRedirects = false // never carry the key to another address
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "AceSpool-Android/${BuildConfig.VERSION_NAME}")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = c.responseCode
            val stream = if (status < 400) c.inputStream else c.errorStream
            val text = stream?.use { it.readBytes().decodeToString() } ?: ""
            return HttpReply(
                status, text, c.getHeaderField("X-RateLimit-Remaining"), c.getHeaderField("X-RateLimit-Limit"),
            )
        } finally {
            c.disconnect()
        }
    }
}

class ApiException(val code: String, message: String) : IOException(message)

/** Client for https://3dfilamentprofiles.com/docs/api. Calls block, so keep them off the main thread. */
class ProfilesApi(
    private val key: String,
    private val base: String,
    private val http: HttpTransport = UrlTransport,
    private val onQuota: (left: String, limit: String) -> Unit = { _, _ -> },
) {
    class Page(val items: List<Filament>, val more: Boolean)
    class SpoolList(val spools: List<JSONObject>, val deleted: List<String>, val asOf: String?)

    fun search(query: String, page: Int = 1): Page = parsed {
        val o = JSONObject(call("GET", "/filaments?q=${enc(query.take(100))}&page=$page&limit=$PAGE_LIMIT"))
        val items = o.getJSONArray("data").objects().map(::filament)
        Page(items, items.size == PAGE_LIMIT && page < MAX_PAGE)
    }

    fun filament(id: Int): Filament = parsed { filament(JSONObject(call("GET", "/filaments/$id"))) }

    fun spools(since: String?): SpoolList = parsed {
        val o = JSONObject(call("GET", "/my/spools" + if (since != null) "?updated_since=${enc(since)}" else ""))
        SpoolList(o.getJSONArray("data").objects(), o.optJSONArray("deleted").strings(), o.text("as_of"))
    }

    /** Returns the new spool's short code. */
    fun addSpool(s: Spool): String = parsed {
        val body = JSONObject().put("filament_id", s.onlineId)
            .put("remaining_grams", s.remainingG.coerceIn(0, 10_000))
            .put("external_id", s.id).put("other_tag_ids", JSONArray(s.tagIds))
        if (s.notes.isNotBlank()) body.put("notes", s.notes.take(500))
        JSONObject(call("POST", "/my/spools", body.toString())).getJSONObject("spool").getString("short_code")
    }

    /** Updates up to 50 spools. Returns an error message, or null, for each one in order. */
    fun updateSpools(spools: List<Spool>): List<String?> = parsed {
        val body = JSONArray()
        for (s in spools) body.put(
            JSONObject().put("short_code", s.shortCode)
                .put("remaining_grams", s.remainingG.coerceIn(0, 10_000))
                .put("notes", if (s.notes.isBlank()) JSONObject.NULL else s.notes.take(500))
                .put("other_tag_ids", JSONArray(s.tagIds)),
        )
        JSONObject(call("PATCH", "/my/spools", body.toString())).getJSONArray("data").objects()
            .map { it.optJSONObject("error")?.optString("message", "Update failed") }
    }

    fun deleteSpool(shortCode: String) {
        try {
            call("DELETE", "/my/spools/${enc(shortCode)}")
        } catch (e: ApiException) {
            if (e.code != "not_found") throw e // already gone is what we wanted
        }
    }

    private fun <T> parsed(block: () -> T): T = try {
        block()
    } catch (_: JSONException) {
        throw IOException("3D Filament Profiles sent an answer this app doesn't understand.")
    }

    private fun call(method: String, path: String, body: String? = null): String {
        val r = http.send(method, base + path, key, body)
        if (r.quotaLeft != null && r.quotaLimit != null) onQuota(r.quotaLeft, r.quotaLimit)
        if (r.status in 200..299) return r.body
        val error = try {
            JSONObject(r.body).optJSONObject("error")
        } catch (_: JSONException) {
            null
        }
        throw ApiException(
            error?.optString("code").orEmpty(),
            when (r.status) {
                401 -> "3D Filament Profiles did not accept your API key. Check it under Account."
                402 -> "Your 3D Filament Profiles account has no active API access."
                429 -> "3D Filament Profiles request limit reached. Try again later."
                else -> error?.optString("message")?.ifBlank { null }
                    ?: "3D Filament Profiles answered with error ${r.status}."
            },
        )
    }

    private fun filament(o: JSONObject): Filament {
        fun int(k: String) = if (o.isNull(k)) null else o.getDouble(k).toInt()
        return Filament(
            brand = o.getString("brand_name"),
            material = materialOf(o),
            name = o.text("color").orEmpty(),
            rgb = parseRgb(o.text("rgb")),
            weightG = int("nominal_weight") ?: 1000,
            nozzleMin = int("temp_min"), nozzleMax = int("temp_max"),
            bedMin = int("bed_temp_min"), bedMax = int("bed_temp_max"),
            diameter = int("diameter")?.let { it / 10 }?.takeIf { it > 0 } ?: 175,
            onlineId = o.getInt("id"),
            url = o.text("url"),
        )
    }

    companion object {
        const val PAGE_LIMIT = 50
        const val MAX_PAGE = 20
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        fun parseRgb(s: String?) = s?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)
        fun materialOf(o: JSONObject) =
            listOfNotNull(o.getString("material"), o.text("material_type")).joinToString(" ")
    }
}

/** Two-way sync between [SpoolStore] and the user's account. */
object Sync {
    private val PER_SPOOL =
        setOf("tag_conflict", "filament_not_found", "invalid_request", "location_conflict", "invalid_location")

    /** Returns problems with individual spools. Throws when the account can't be reached at all. */
    @Synchronized
    fun run(store: SpoolStore, api: ProfilesApi): List<String> {
        pull(store, api)
        return push(store, api)
    }

    private fun pull(store: SpoolStore, api: ProfilesApi) {
        val since = store.syncedUntil
        val remote = api.spools(since)
        val known = store.all()
        val byCode = known.filter { it.shortCode != null }.associateBy { it.shortCode!! }
        val byId = known.associateBy { it.id }
        for (o in remote.spools) {
            // A spool whose upload got through but whose answer was lost is found by the id we sent with it.
            val local = byCode[o.getString("short_code")]
                ?: o.text("external_id")?.let { byId[it] }?.takeIf { it.shortCode == null }
            if (local != null) store.amend(local.id) { merge(it, o) } else store.add(fromRemote(o, byId.keys))
        }
        // An incremental answer lists deletions; a full one simply lacks the spool.
        val gone = if (since != null) remote.deleted.toSet()
        else byCode.keys - remote.spools.map { it.getString("short_code") }.toSet()
        store.remove(store.all().filter { it.shortCode in gone }.map { it.id })
        if (remote.asOf != null) store.syncedUntil = remote.asOf
    }

    private fun push(store: SpoolStore, api: ProfilesApi): List<String> {
        val problems = ArrayList<String>()
        // Oldest change first: a tag must leave one spool before it can join another.
        val dirty = store.all().filter { it.dirty && it.onlineId != null }.sortedBy { it.changedAt }
        for (batch in dirty.filter { it.shortCode != null }.chunked(50)) {
            api.updateSpools(batch).forEachIndexed { i, error ->
                if (error == null) markClean(store, batch[i]) else problems += "${batch[i].title}: $error"
            }
        }
        for (s in dirty.filter { it.shortCode == null }) {
            try {
                val code = api.addSpool(s)
                store.amend(s.id) { it.copy(shortCode = code) }
                markClean(store, s)
            } catch (e: ApiException) {
                if (e.code !in PER_SPOOL) throw e
                problems += "${s.title}: ${e.message}"
            }
        }
        return problems
    }

    /** Keeps the spool dirty if the user changed it again while the request was under way. */
    private fun markClean(store: SpoolStore, sent: Spool) =
        store.amend(sent.id) { if (it.changedAt == sent.changedAt) it.copy(dirty = false) else it }

    private fun merge(local: Spool, o: JSONObject): Spool {
        val linked = local.copy(shortCode = o.getString("short_code"), onlineId = o.getInt("filament_id"))
        if (local.dirty) return linked // the user's own change wins and is sent next
        return linked.copy(
            remainingG = o.getInt("remaining_grams"),
            notes = o.text("notes").orEmpty(),
            tagIds = tagIds(o),
        )
    }

    private fun tagIds(o: JSONObject) = o.optJSONArray("other_tag_ids").strings().map { it.uppercase() }

    private fun fromRemote(o: JSONObject, taken: Set<String>): Spool {
        val f = Filament(
            brand = o.getString("brand"), material = ProfilesApi.materialOf(o),
            name = o.text("color").orEmpty(), rgb = ProfilesApi.parseRgb(o.text("rgb")),
        )
        return Spool(
            // Spools this app created keep their id, for example after a reinstall.
            id = o.text("external_id")?.takeIf { it.length == 36 && it !in taken } ?: UUID.randomUUID().toString(),
            brand = f.brand, material = f.material, name = f.name, tag = f.toTag(),
            remainingG = o.getInt("remaining_grams"), notes = o.text("notes").orEmpty(), tagIds = tagIds(o),
            onlineId = o.getInt("filament_id"), shortCode = o.getString("short_code"), hasDetails = false,
        )
    }
}
