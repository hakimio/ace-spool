package com.acespool.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A small stand-in for the API, following the documented request and response shapes. */
class FakeServer : HttpTransport {
    val spools = LinkedHashMap<String, JSONObject>()
    val deleted = mutableListOf<String>()
    val calls = mutableListOf<String>()
    var next = 1
    var status = 200
    var duringPatch: () -> Unit = {}

    fun seed(code: String, grams: Int) {
        spools[code] = JSONObject(
            """{"short_code":"$code","brand":"Bambu Lab","material":"PLA","material_type":"Basic",
            "color":"Jade White","rgb":"#FFFFFF","notes":null,"location":"Shelf A","remaining_grams":$grams,
            "filament_id":101,"external_id":null,"other_tag_ids":[]}""",
        )
    }

    override fun send(method: String, url: String, key: String, body: String?): HttpReply {
        val path = url.removePrefix("http://x")
        calls += "$method $path"
        if (status != 200) return HttpReply(status, """{"error":{"code":"invalid_key","message":"no"}}""")
        return when {
            method == "GET" && path.startsWith("/my/spools") -> {
                val o = JSONObject().put("data", JSONArray(spools.values.map { JSONObject(it.toString()) }))
                    .put("as_of", "2026-11-18T10:00:00.000Z")
                if ("updated_since" in path) o.put("deleted", JSONArray(deleted))
                HttpReply(200, o.toString(), "982", "1000")
            }
            method == "POST" -> {
                val b = JSONObject(body!!)
                val code = "NEW${next++}"
                seed(code, b.getInt("remaining_grams"))
                spools[code]!!.put("external_id", b.getString("external_id"))
                    .put("other_tag_ids", b.getJSONArray("other_tag_ids"))
                HttpReply(201, JSONObject().put("created", true).put("spool", spools[code]).toString())
            }
            method == "PATCH" -> {
                duringPatch()
                val out = JSONArray()
                for (u in JSONArray(body!!).objects()) {
                    val s = spools[u.getString("short_code")]
                    if (s == null) {
                        out.put(JSONObject("""{"short_code":"?","error":{"code":"not_found","message":"Spool not found"}}"""))
                    } else {
                        for (k in u.keys()) s.put(k, u.get(k))
                        out.put(s)
                    }
                }
                HttpReply(200, JSONObject().put("data", out).toString())
            }
            method == "DELETE" -> HttpReply(204, "")
            path.startsWith("/filaments/101") -> HttpReply(200, FULL)
            else -> HttpReply(200, """{"data":[$SUMMARY],"page":1,"limit":50,"total":1,"total_is_estimate":false}""")
        }
    }

    companion object {
        const val SUMMARY = """{"id":101,"brand_key":"bambu-lab","brand_name":"Bambu Lab","material_key":"pla",
            "material":"PLA","material_type_key":"basic","material_type":"Basic","color":"Jade White","rgb":"#FFFFFF",
            "td_value":1.2,"discontinued":false,"url":"https://3dfilamentprofiles.com/filament/details/101"}"""
        val FULL = SUMMARY.dropLast(1) + ""","temp_min":190,"temp_max":230,"bed_temp_min":35,"bed_temp_max":45,
            "density":1240,"diameter":1750,"nominal_weight":1000,"spool_weight":250,"stores":[]}"""
    }
}

class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = FakeServer()
    private val api = ProfilesApi("k", "http://x", server)
    private val store by lazy { SpoolStore(File(tmp.root, "s.json")) }
    private fun spool(id: String = "a", online: Int? = 101) =
        Spool(id, "Bambu Lab", "PLA Basic", "Jade White", TagData(), 1000, onlineId = online)

    @Test fun mapsMaterialsToAceTypes() {
        for ((from, to) in mapOf(
            "PLA" to "PLA", "PLA Matte" to "PLA", "PLA-CF" to "PLA", "PLA+" to "PLA+", "PLA+/Pro Basic" to "PLA+",
            "PETG-CF" to "PETG", "ABS+" to "ABS", "TPU-95A" to "TPU", "ASA" to "ASA", "HTPLA+" to "HTPLA+",
        )) assertEquals(from, to, aceType(from))
    }

    @Test fun bundledCatalogueIsCompleteAndWritable() {
        val all = Catalog.load(File("src/main/assets/catalog.tsv").bufferedReader())
        assertTrue(all.size > 6000)
        for (f in all) assertEquals(f.toString(), emptyList<String>(), f.toTag().problems())
        assertTrue(all.any { it.matches(listOf("anycubic", "petg", "blue")) })
        assertEquals("AC", all.first { it.brand == "ANYCUBIC" }.toTag().brand)
    }

    @Test fun picksTheClosestAnycubicSku() {
        for ((want, sku) in mapOf(
            ("PLA" to 0x111111) to "AHPLBK-105", ("PLA Matte" to 0x111111) to "HYGBK-101",
            ("PLA Silk" to 0xC4C4C4) to "AHSCSL-102", ("PETG-CF" to 0x000010) to "AHPEBK-101",
            ("ASA" to 0xF8F8F8) to "HASWH-101", ("TPU-95A" to 0xF01010) to "HTPCR-101", ("PLA+" to 0x050505) to "AHPLPBK-102",
        )) assertEquals(want.toString(), sku, Skus.closest(want.first, want.second)?.sku)
        assertEquals("AHPEDB-101", Skus.closest("PETG", 0x0762C8, "Blue")?.sku) // the name beats a closer shade
        assertTrue(Skus.ranked("PETG", 0x0762C8).take(2).all { Hue.of(it.rgb!!) == Hue.BLUE })
        assertNull(Skus.closest("PVA", 0))
    }

    @Test fun skuHasTheColourOfTheFilament() {
        for ((want, sku) in mapOf(
            Triple("PLA+", 0x362111, "Coffee Brown") to "AHPLPBR-107", Triple("PLA", 0xC1101D, "Rapido Red") to "AHPLRR-105",
            Triple("PLA", 0xDDC49A, "Beige") to "AHPLLB-105",
            Triple("PETG", 0xECECE8, "Signal") to "AHPEBW-101", Triple("PETG", 0x343338, "Pitch Black") to "AHPEBK-101",
            Triple("PLA", 0xB1B3B4, "Silver") to "AHPLSL-105", Triple("PETG", 0x58C91B, "Green Transparent") to "AHPETL-101",
            Triple("TPU", 0xFFFFFF, "White") to "HTPMW-101",
        )) assertEquals(want.toString(), sku, Skus.closest(want.first, want.second, want.third)?.sku)
        assertEquals(Hue.BROWN, Hue.named("Coffee Brown"))
        assertNull(Hue.named("Red-Yellow-Blue Tri"))
        assertNull(Hue.named("Latte"))
    }

    @Test fun namesWhatIsOnATag() {
        val coffee = Filament("Sunlu", "PLA+", "Coffee Brown", 0x362111)
        val matte = Filament("Sunlu", "PLA Matte", "Night", 0x000000, nozzleMin = 200, nozzleMax = 210)
        val basic = Filament("Sunlu", "PLA", "Black", 0x000000)
        val all = listOf(coffee, matte, basic)
        assertEquals(coffee, Catalog.identify(coffee.toTag(), all))
        assertEquals("a tag with the old stand-in", coffee, Catalog.identify(coffee.toTag().copy(sku = "AHPLPBK-102"), all))
        assertEquals(matte, Catalog.identify(matte.toTag(), all))
        assertEquals("Coffee Brown", Catalog.identify(coffee.toTag(), listOf(coffee.copy(name = "2.0 Coffee Brown")) + all).name)
        assertEquals("", Catalog.identify(basic.toTag().copy(nozzleMin = 1), all).name) // could be either one
        assertEquals("", Catalog.identify(coffee.toTag().copy(rgb = 0x123456), all).name)
        val genuine = Catalog.identify(TagData(), all)
        assertEquals("Anycubic PLA Special Interstellar Violet", "${genuine.brand} ${genuine.material} ${genuine.name}")
    }

    @Test fun describesSkusWhateverTheirRevision() {
        assertEquals("PLA Special · Interstellar Violet", Skus.describe("HPL17-107")!!.label)
        assertEquals("PLA+", Skus.describe("AHPLPDB-106")!!.type)
        assertEquals("PLA", Skus.describe("AHPLPO-105")!!.type)
        assertEquals("ASA", Skus.describe("HASGF-106")!!.type) // colour not in the list, recognised by prefix
        assertNull(Skus.describe("MY-PLA-1"))
        assertNull(Skus.describe(""))
    }

    @Test fun sortsColoursIntoFamilies() {
        for ((rgb, hue) in mapOf(
            0x000000 to Hue.BLACK, 0xFFFFFF to Hue.WHITE, 0x808080 to Hue.GREY, 0xFF0000 to Hue.RED,
            0xF3E500 to Hue.YELLOW, 0x5B618F to Hue.BLUE, 0x009639 to Hue.GREEN, 0xFF8C00 to Hue.ORANGE,
            0x7B4A2B to Hue.BROWN, 0xFF69B4 to Hue.PINK, 0x800080 to Hue.PURPLE, 0x8A2BE2 to Hue.PURPLE,
        )) assertEquals("%06X".format(rgb), hue, Hue.of(rgb))
    }

    @Test fun storeSurvivesReload() {
        store.put(spool().copy(notes = "dry box", tagIds = listOf("04AA")))
        store.put(spool("b", null))
        store.syncedUntil = "then"
        val again = SpoolStore(File(tmp.root, "s.json"))
        assertEquals(store.all(), again.all())
        assertEquals("a", again.byTag("04AA")!!.id)
        assertEquals("then", again.syncedUntil)
    }

    @Test fun aTagBelongsToOneSpool() {
        store.put(spool("a").copy(tagIds = listOf("04AA")))
        store.put(spool("b"))
        store.linkTag("b", "04AA")
        assertEquals(emptyList<String>(), store.get("a")!!.tagIds)
        assertEquals("b", store.byTag("04AA")!!.id)
    }

    @Test fun readsSearchAndFilament() {
        val hit = api.search("jade white").items.single()
        assertEquals("GET /filaments?q=jade+white&page=1&limit=50", server.calls.last())
        assertFalse(hit.hasTemps)
        val f = api.filament(hit.onlineId!!)
        assertTrue(f.hasTemps)
        assertEquals(TagData("AHPLBW-105", "Bambu Lab", "PLA", 0xFFFFFF, 190, 230, 35, 45, 175, 330, 1000), f.toTag())
    }

    @Test fun firstSyncPullsAndUploads() {
        server.seed("ABC123", 740)
        store.put(spool("a"))
        store.put(spool("local-only", null))
        assertEquals(emptyList<String>(), Sync.run(store, api))
        assertEquals(3, store.all().size)
        assertEquals("NEW1", store.get("a")!!.shortCode)
        assertFalse(store.get("a")!!.dirty)
        assertNull(store.get("local-only")!!.shortCode)
        assertEquals(740, store.all().first { it.shortCode == "ABC123" }.remainingG)
        Sync.run(store, api)
        assertEquals("second sync creates nothing", 3, store.all().size)
        assertEquals(1, server.calls.count { it.startsWith("POST") })
    }

    @Test fun uploadWhoseReplyWasLostIsNotRepeated() {
        val s = store.put(spool("a"))
        api.addSpool(s) // the server has it, but the app never heard back
        Sync.run(store, api)
        assertEquals(1, server.calls.count { it.startsWith("POST") })
        assertEquals("NEW1", store.get("a")!!.shortCode)
        assertEquals(1, store.all().size)
    }

    @Test fun localEditsWinAndRemoteEditsArrive() {
        server.seed("ABC123", 740)
        server.seed("DEF456", 500)
        Sync.run(store, api)
        val mine = store.all().first { it.shortCode == "ABC123" }
        store.put(mine.copy(remainingG = 600))
        server.spools["DEF456"]!!.put("remaining_grams", 450)
        Sync.run(store, api)
        assertEquals(600, server.spools["ABC123"]!!.getInt("remaining_grams"))
        assertEquals(450, store.all().first { it.shortCode == "DEF456" }.remainingG)
        assertTrue(store.all().none { it.dirty })
    }

    @Test fun editMadeDuringUploadStaysPending() {
        server.seed("ABC123", 740)
        Sync.run(store, api)
        val s = store.put(store.all().single().copy(remainingG = 700))
        server.duringPatch = { store.put(s.copy(remainingG = 650)) }
        Sync.run(store, api)
        assertTrue(store.all().single().dirty)
        assertEquals(650, store.all().single().remainingG)
    }

    @Test fun deletionsOnTheSiteArriveButLocalSpoolsStay() {
        server.seed("ABC123", 740)
        server.seed("DEF456", 500)
        store.put(spool("local-only", null))
        Sync.run(store, api)
        server.spools.remove("ABC123")
        server.deleted += "ABC123"
        Sync.run(store, api)
        assertEquals(setOf("DEF456", null), store.all().map { it.shortCode }.toSet())
        server.spools.remove("DEF456")
        store.syncedUntil = null
        Sync.run(store, api)
        assertEquals(listOf("local-only"), store.all().map { it.id })
    }

    @Test fun badKeyIsExplainedAndChangesNothing() {
        store.put(spool("a"))
        server.status = 401
        val e = assertThrows(ApiException::class.java) { Sync.run(store, api) }
        assertTrue(e.message!!.contains("API key"))
        assertTrue(store.get("a")!!.dirty)
    }
}
