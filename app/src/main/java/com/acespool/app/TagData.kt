package com.acespool.app

/** First and last page this app will ever write. Everything else (UID, lock, config) is off limits. */
const val FIRST_USER_PAGE = 0x04
const val LAST_USER_PAGE = 0x27
const val PAGE_SIZE = 4

val KNOWN_TYPES = listOf("PLA", "PLA+", "PETG", "ABS", "ASA", "TPU")

/** The filament description stored on an Anycubic ACE tag. Defaults are those of a genuine PLA tag. */
data class TagData(
    val sku: String = "HPL17-107",
    val brand: String = "AC",
    val type: String = "PLA",
    val rgb: Int = 0x5B618F,
    val nozzleMin: Int = 190,
    val nozzleMax: Int = 230,
    val bedMin: Int = 55,
    val bedMax: Int = 65,
    /** Hundredths of a millimetre. */
    val diameter: Int = 175,
    val lengthM: Int = 330,
    val weightG: Int = 1000,
) {
    val hex: String get() = "#%06X".format(rgb and 0xFFFFFF)
    val diameterMm: String get() = "%d.%02d".format(diameter / 100, diameter % 100)

    /** Problems that make this data impossible to store, or plainly wrong. Empty when it can be written. */
    fun problems(): List<String> = buildList {
        for ((name, value) in listOf("SKU" to sku, "Brand" to brand, "Type" to type)) {
            if (value.length > TEXT_BYTES) add("$name is longer than $TEXT_BYTES characters")
            if (value.any { it !in ' '..'~' }) add("$name can only contain plain letters, digits and symbols")
        }
        if (type.isBlank()) add("Type is empty")
        for ((name, value) in listOf(
            "Nozzle min" to nozzleMin, "Nozzle max" to nozzleMax, "Bed min" to bedMin, "Bed max" to bedMax,
            "Diameter" to diameter, "Length" to lengthM, "Weight" to weightG,
        )) if (value !in 0..0xFFFF) add("$name is out of range")
        if (nozzleMin > nozzleMax) add("Nozzle min is higher than max")
        if (bedMin > bedMax) add("Bed min is higher than max")
        if (diameter == 0) add("Diameter is empty")
    }

    /** Bytes for pages [FIRST_USER_PAGE]..[LAST_USER_PAGE]; unused bytes are zero. */
    fun encode(): ByteArray {
        require(problems().isEmpty()) { problems().joinToString() }
        val out = ByteArray((LAST_USER_PAGE - FIRST_USER_PAGE + 1) * PAGE_SIZE)
        fun at(page: Int) = (page - FIRST_USER_PAGE) * PAGE_SIZE
        fun text(page: Int, s: String) = s.toByteArray(Charsets.US_ASCII).copyInto(out, at(page))
        fun u16(page: Int, offset: Int, v: Int) {
            out[at(page) + offset] = v.toByte()
            out[at(page) + offset + 1] = (v shr 8).toByte()
        }
        HEADER.copyInto(out, at(0x04))
        text(0x05, sku)
        text(0x0A, brand)
        text(0x0F, type)
        byteArrayOf(0xFF.toByte(), rgb.toByte(), (rgb shr 8).toByte(), (rgb shr 16).toByte()).copyInto(out, at(0x14))
        PAGE_17.copyInto(out, at(0x17))
        u16(0x18, 0, nozzleMin); u16(0x18, 2, nozzleMax)
        u16(0x1D, 0, bedMin); u16(0x1D, 2, bedMax)
        u16(0x1E, 0, diameter); u16(0x1E, 2, lengthM)
        u16(0x1F, 0, weightG)
        return out
    }

    companion object {
        const val TEXT_BYTES = 16
        val HEADER = byteArrayOf(0x7B, 0x00, 0x65, 0x00)
        val PAGE_17 = byteArrayOf(0x32, 0x00, 0xC8.toByte(), 0x00)

        /** Decodes a page list that starts at page 0. Null if it is too short or holds no ACE data. */
        fun decode(pages: List<ByteArray>): TagData? {
            if (pages.size <= 0x1F || pages[0x04][0] != HEADER[0]) return null
            fun text(page: Int) = (page until page + 4).flatMap { pages[it].asList() }
                .takeWhile { it != 0.toByte() }
                .joinToString("") { (it.toInt() and 0xFF).toChar().let { c -> if (c in ' '..'~') "$c" else "?" } }
            fun b(page: Int, i: Int) = pages[page][i].toInt() and 0xFF
            fun u16(page: Int, i: Int) = b(page, i) or (b(page, i + 1) shl 8)
            return TagData(
                sku = text(0x05), brand = text(0x0A), type = text(0x0F),
                rgb = (b(0x14, 3) shl 16) or (b(0x14, 2) shl 8) or b(0x14, 1),
                nozzleMin = u16(0x18, 0), nozzleMax = u16(0x18, 2),
                bedMin = u16(0x1D, 0), bedMax = u16(0x1D, 2),
                diameter = u16(0x1E, 0), lengthM = u16(0x1E, 2), weightG = u16(0x1F, 0),
            )
        }

        /** Reasons an ACE may not recognise this tag, judged by how genuine tags look. */
        fun compatibilityNotes(pages: List<ByteArray>): List<String> = buildList {
            val data = decode(pages) ?: return@buildList
            if (!pages[0x04].contentEquals(HEADER)) {
                add("Header is ${pages[0x04].toHex()}; genuine tags have ${HEADER.toHex()}.")
            }
            if (Skus.describe(data.sku) == null) {
                add(if (data.sku.isEmpty()) "There is no SKU. The ACE seems to need an Anycubic one."
                else "\"${data.sku}\" is not a known Anycubic SKU, which the ACE seems to need.")
            }
            if (data.type !in KNOWN_TYPES) {
                add("Type \"${data.type}\" is not one of ${KNOWN_TYPES.joinToString()}.")
            }
        }
    }
}

fun ByteArray.toHex(separator: String = " ") = joinToString(separator) { "%02X".format(it) }

object Dump {
    /** One line per page: `[04] 7B 00 65 00 |{.e.|` */
    fun format(pages: List<ByteArray>): String = pages.withIndex().joinToString("\n") { (i, p) ->
        val ascii = p.joinToString("") { b -> b.toInt().toChar().let { if (it in ' '..'~') "$it" else "." } }
        "[%02X] %s |%s|".format(i, p.toHex(), ascii)
    }

    private val PAGE = Regex("""\[([0-9A-Fa-f]{2})]\s*([0-9A-Fa-f]{2}(?:[ :][0-9A-Fa-f]{2}){3})(?![0-9A-Fa-f])""")

    /** Reads a dump back. Pages that are not listed are taken as zero. Null if the text holds no ACE pages. */
    fun parse(text: String): List<ByteArray>? {
        val found = PAGE.findAll(text).associate { m ->
            m.groupValues[1].toInt(16) to
                m.groupValues[2].split(' ', ':').map { it.toInt(16).toByte() }.toByteArray()
        }
        if (FIRST_USER_PAGE !in found) return null
        return List(maxOf(found.keys.max(), LAST_USER_PAGE) + 1) { found[it] ?: ByteArray(PAGE_SIZE) }
    }
}
