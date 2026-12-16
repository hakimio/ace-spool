package com.acespool.app

/** An Anycubic product code. [rgb] is approximate. */
data class Sku(val sku: String, val series: String, val colour: String, val rgb: Int?) {
    val type: String get() = aceType(series)
    val label: String get() = listOf(series, colour).filter { it.isNotEmpty() }.joinToString(" · ")
}

/**
 * Known Anycubic SKUs. Experiments by the author of Anycubic-NFC-Tagger-QT5 suggest the ACE Pro goes by the
 * SKU and ignores ones it doesn't know, so every filament needs one, also those of other brands.
 */
object Skus {
    val all: List<Sku> by lazy {
        Skus::class.java.getResourceAsStream("/anycubic_skus.tsv")!!.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                val (sku, series, colour, rgb) = line.split('\t')
                Sku(sku, series, colour, rgb.toInt(16))
            }.toList()
        }
    }

    private val byBase by lazy { all.groupBy { base(it.sku) } }

    /** Longest first, so that AHPLP (PLA+) wins over AHPL. */
    private val PREFIXES = listOf(
        "AHPLP" to "PLA+", "AHPL" to "PLA Basic", "AHHS" to "PLA High Speed", "AHLS" to "PLA Marble",
        "AHSC" to "PLA Silk", "AHXK" to "PLA Galaxy", "AHPE" to "PETG", "HHS" to "PLA High Speed", "HSC" to "PLA Silk",
        "HJS" to "PLA Metal", "HYG" to "PLA Matte", "HFG" to "PLA Glow", "HPL" to "PLA Special",
        "HAS" to "ASA", "HAB" to "ABS", "HTP" to "TPU",
    )
    private val REVISION = Regex("-A?\\d+$")
    private val FINISHES = listOf("Silk", "Matte", "High Speed", "Marble", "Galaxy", "Metal", "Glow")

    private fun base(sku: String) = sku.replace(REVISION, "")

    /** What a SKU stands for, or null if it doesn't look like an Anycubic one. The revision suffix doesn't matter. */
    fun describe(sku: String): Sku? {
        if (!REVISION.containsMatchIn(sku)) return null
        val base = base(sku)
        byBase[base]?.let { same -> return (same.firstOrNull { it.sku == sku } ?: same.first()).copy(sku = sku) }
        val series = PREFIXES.firstOrNull { base.startsWith(it.first) }?.second ?: return null
        return Sku(sku, series, "", null)
    }

    /**
     * SKUs for [material], best match first: same finish if Anycubic makes it, then the same colour name,
     * then the nearest colour. The listed colours are rough, so a match within the colour family goes first.
     */
    fun ranked(material: String, rgb: Int, name: String = ""): List<Sku> {
        fun plain(s: String) = s.lowercase().replace("gray", "grey").trim()
        val type = aceType(material)
        val finish = FINISHES.firstOrNull { material.contains(it, ignoreCase = true) }
        fun offFinish(s: Sku) = when {
            finish != null -> finish !in s.series
            else -> FINISHES.any { it in s.series }
        }
        return all.filter { it.type == type }
            .sortedWith(
                compareBy(
                    { offFinish(it) }, { plain(it.colour) != plain(name) }, { Hue.of(it.rgb!!) != Hue.of(rgb) },
                    { distance(it.rgb!!, rgb) }, { "Refill" in it.series }, { it.colour == "Clear" },
                ),
            )
    }

    fun closest(material: String, rgb: Int, name: String = ""): Sku? = ranked(material, rgb, name).firstOrNull()

    /** Colour difference weighted roughly the way the eye sees it. */
    private fun distance(a: Int, b: Int): Int {
        val red = ((a shr 16 and 0xFF) + (b shr 16 and 0xFF)) / 2
        val dr = (a shr 16 and 0xFF) - (b shr 16 and 0xFF)
        val dg = (a shr 8 and 0xFF) - (b shr 8 and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return ((512 + red) * dr * dr shr 8) + 4 * dg * dg + ((767 - red) * db * db shr 8)
    }
}
