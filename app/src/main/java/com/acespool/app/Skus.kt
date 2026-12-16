package com.acespool.app

/** An Anycubic product code. [rgb] is approximate. */
data class Sku(val sku: String, val series: String, val colour: String, val rgb: Int?) {
    val type: String get() = aceType(series)

    /** Goes by the name first, since [rgb] is rough: "Brown" is listed with a red. Null for multi-colour filament. */
    val hue: Hue? by lazy { if ("Dual" in series) null else Hue.named(colour) ?: rgb?.let(Hue::of) }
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
     * SKUs for [material], best match first. The colour family counts most, as the ACE may show the SKU's colour
     * instead of the tag's. Then come the same finish, the same colour name and the nearest shade.
     */
    fun ranked(material: String, rgb: Int, name: String = ""): List<Sku> {
        fun plain(s: String) = s.lowercase().replace("gray", "grey").trim()
        val type = aceType(material)
        val finish = FINISHES.firstOrNull { material.contains(it, ignoreCase = true) }
        val seeThrough = SEE_THROUGH.containsMatchIn("$material $name")
        val named = Hue.named(name)
        // Beige and skin tones count as orange or yellow by hue, but look nothing like it.
        val beige = isPale(rgb) && Hue.of(rgb).let { it == Hue.ORANGE || it == Hue.YELLOW }
        fun sameName(s: Sku) = plain(s.colour) == plain(name)
        fun offFamily(s: Sku, hue: Hue?) = hue != null && s.hue != hue && !sameName(s)
        fun offShade(s: Sku) = when {
            !beige -> offFamily(s, Hue.of(rgb))
            s.hue == Hue.BROWN -> false
            else -> !isPale(s.rgb!!) || Hue.of(s.rgb) !in listOf(Hue.WHITE, Hue.ORANGE, Hue.YELLOW)
        }
        fun offFinish(s: Sku) = when {
            finish != null -> finish !in s.series
            else -> FINISHES.any { it in s.series }
        }
        return all.filter { it.type == type }
            .sortedWith(
                compareBy(
                    { offFamily(it, named) }, { offShade(it) },
                    { SEE_THROUGH.containsMatchIn(it.colour) != seeThrough }, { offFinish(it) }, { !sameName(it) },
                    { distance(it.rgb!!, rgb) }, { "Refill" in it.series },
                ),
            )
    }

    private val SEE_THROUGH = Regex("trans|clear", RegexOption.IGNORE_CASE)

    private fun isPale(rgb: Int): Boolean {
        val parts = listOf(rgb shr 16 and 0xFF, rgb shr 8 and 0xFF, rgb and 0xFF)
        return parts.max() > 170 && parts.min() > parts.max() * 0.55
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
