package com.acespool.app

import java.io.BufferedReader

data class Temps(val nozzleMin: Int, val nozzleMax: Int, val bedMin: Int, val bedMax: Int)

/** Starting points per type, used when a source has no temperatures. PLA and ASA are what genuine tags carry. */
val TYPE_TEMPS = mapOf(
    "PLA" to Temps(190, 230, 55, 65),
    "PLA+" to Temps(205, 230, 55, 65),
    "PETG" to Temps(230, 250, 70, 80),
    "ABS" to Temps(240, 270, 90, 100),
    "ASA" to Temps(240, 280, 90, 110),
    "TPU" to Temps(210, 230, 40, 60),
)

private val PLA_WORD = Regex("^PLA\\b")
private val ABS_WORD = Regex("^ABS\\b")

/** Maps names like "PLA Matte", "PETG-CF" or "TPU-95A" to the plain type an ACE knows; others are kept. */
fun aceType(material: String): String {
    val m = material.trim().uppercase()
    return when {
        m.startsWith("PLA+") || m.startsWith("PLA PLUS") -> "PLA+"
        PLA_WORD.containsMatchIn(m) -> "PLA"
        m.startsWith("PETG") -> "PETG"
        ABS_WORD.containsMatchIn(m) -> "ABS"
        m.startsWith("TPU") -> "TPU"
        else -> tagText(m)
    }
}

/** Cuts text down to what fits in a tag field. */
fun tagText(s: String) = s.filter { it in ' '..'~' }.take(TagData.TEXT_BYTES).trim()

private fun tagBrand(brand: String) = if (brand.equals("Anycubic", ignoreCase = true)) "AC" else tagText(brand)

/** Metres of filament in [grams]. Genuine tags say 330 m per kg whatever the material's density. */
fun lengthOf(grams: Int) = grams * 330 / 1000

/** A catalogue entry, from the bundled list or from 3dfilamentprofiles.com. */
data class Filament(
    val brand: String,
    val material: String,
    val name: String,
    val rgb: Int?,
    val weightG: Int = 1000,
    val nozzleMin: Int? = null,
    val nozzleMax: Int? = null,
    val bedMin: Int? = null,
    val bedMax: Int? = null,
    val diameter: Int = 175,
    /** Id on 3dfilamentprofiles.com; null for bundled entries. */
    val onlineId: Int? = null,
    val url: String? = null,
) {
    private val haystack = "$brand $material $name ${rgb?.let { "#%06x".format(it) } ?: ""}".lowercase()
    fun matches(words: List<String>) = words.all { it in haystack }

    fun toTag(): TagData {
        val type = aceType(material)
        val t = TYPE_TEMPS[type] ?: TYPE_TEMPS.getValue("PLA")
        val nMin = nozzleMin ?: nozzleMax ?: t.nozzleMin
        val nMax = nozzleMax ?: nozzleMin ?: t.nozzleMax
        val bMin = bedMin ?: bedMax ?: t.bedMin
        val bMax = bedMax ?: bedMin ?: t.bedMax
        return TagData(
            sku = Skus.closest(material, rgb ?: 0x808080, name)?.sku.orEmpty(), brand = tagBrand(brand), type = type, rgb = rgb ?: 0x808080,
            nozzleMin = minOf(nMin, nMax), nozzleMax = maxOf(nMin, nMax),
            bedMin = minOf(bMin, bMax), bedMax = maxOf(bMin, bMax),
            diameter = diameter, weightG = weightG,
            lengthM = lengthOf(weightG),
        )
    }

    val hasTemps get() = (nozzleMin ?: nozzleMax) != null && (bedMin ?: bedMax) != null
}

/** Colour families used by the filter chips. */
enum class Hue(val label: String, val swatch: Int) {
    BLACK("Black", 0x202020), GREY("Grey", 0x9E9E9E), WHITE("White", 0xFFFFFF), RED("Red", 0xE53935),
    ORANGE("Orange", 0xFB8C00), BROWN("Brown", 0x795548), YELLOW("Yellow", 0xFDD835), GREEN("Green", 0x43A047),
    BLUE("Blue", 0x1E88E5), PURPLE("Purple", 0x8E24AA), PINK("Pink", 0xF06292);

    companion object {
        fun of(rgb: Int): Hue {
            val r = rgb shr 16 and 0xFF
            val g = rgb shr 8 and 0xFF
            val b = rgb and 0xFF
            val max = maxOf(r, g, b)
            val delta = max - minOf(r, g, b)
            val sat = if (max == 0) 0.0 else delta.toDouble() / max
            if (max < 50) return BLACK
            if (sat < 0.12) return if (max > 225) WHITE else GREY
            val h = 60 * when (max) {
                r -> ((g - b).toDouble() / delta + 6) % 6
                g -> (b - r).toDouble() / delta + 2
                else -> (r - g).toDouble() / delta + 4
            }
            return when {
                h < 15 || h >= 345 -> if (sat < 0.5 && max > 200) PINK else if (max < 130 && sat < 0.7) BROWN else RED
                h < 45 -> if (max < 170) BROWN else ORANGE
                h < 70 -> YELLOW
                h < 170 -> GREEN
                h < 255 -> BLUE
                h < 305 -> PURPLE
                else -> PINK
            }
        }
    }
}

object Catalog {
    fun load(reader: BufferedReader): List<Filament> = reader.useLines { lines ->
        lines.filter { it.isNotBlank() }.map { line ->
            val c = line.split('\t')
            Filament(
                brand = c[0], material = c[1], name = c[2], rgb = c[3].toIntOrNull(16),
                weightG = c[4].toInt(),
                nozzleMin = c[5].toIntOrNull(), nozzleMax = c[6].toIntOrNull(),
                bedMin = c[7].toIntOrNull(), bedMax = c[8].toIntOrNull(),
            )
        }.toList()
    }
}
