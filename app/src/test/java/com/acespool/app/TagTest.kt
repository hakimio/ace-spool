package com.acespool.app

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

const val GENUINE = """
[00] 53 E6 8B B6  [01] B2 62 00 01  [02] D1 48 00 00  [03] E1 10 12 00
[04] 7B 00 65 00  [05] 48 50 4C 31  [06] 37 2D 31 30  [07] 37 00 00 00
[0A] 41 43 00 00  [0F] 50 4C 41 00  [14] FF 8F 61 5B  [17] 32 00 C8 00
[18] BE 00 E6 00  [1D] 37 00 41 00  [1E] AF 00 4A 01  [1F] E8 03 00 00
[28] 00 00 00 BD  [29] 04 00 00 04  [2A] 47 00 00 00  [2C] 00 00 00 00
"""

fun version(size: Int, type: Int = 4) = byteArrayOf(0, 4, type.toByte(), 2, 1, 0, size.toByte(), 3)

/** Behaves like an NTAG21x: rolls over at the end, and refuses writes from AUTH0 on. */
class FakeTag(val mem: MutableList<ByteArray>, private val version: ByteArray?) : TagPort {
    override val uid = byteArrayOf(0x53, 0xE6.toByte(), 0x8B.toByte(), 0xB2.toByte(), 0x62, 0, 1)
    val written = mutableListOf<Int>()
    var failWriteAt = -1
    var gone = false
    var loseAtWrite = -1
    var corrupt = -1
    var enforceAuth0 = true
    override fun version() = version
    override fun read(page: Int): ByteArray {
        if (gone || page >= mem.size) throw IOException("NAK")
        return (0 until 4).map { mem[(page + it) % mem.size] }.reduce { a, b -> a + b }
    }
    override fun write(page: Int, data: ByteArray) {
        if (page == loseAtWrite) gone = true
        val auth0 = Chip.of(version)?.configPage?.let { mem[it][3].toInt() and 0xFF } ?: 0xFF
        if (gone || page == failWriteAt || (enforceAuth0 && page >= auth0)) throw IOException("NAK")
        written += page
        mem[page] = if (page == corrupt) ByteArray(4) { 0x55 } else data
    }
    override fun reconnect() {}
}

fun blank(chip: Chip, size: Int): FakeTag {
    val mem = MutableList(chip.pages) { ByteArray(4) }
    mem[0] = byteArrayOf(0x04, 1, 2, 3)
    mem[3] = byteArrayOf(0xE1.toByte(), 0x10, 0x12, 0)
    mem[4] = byteArrayOf(3, 0, 0xFE.toByte(), 0)
    mem[chip.configPage!! - 1] = byteArrayOf(0, 0, 0, 0xBD.toByte())
    mem[chip.configPage!!] = byteArrayOf(4, 0, 0, 0xFF.toByte())
    return FakeTag(mem, version(size))
}

class TagTest {
    private val genuine = Dump.parse(GENUINE)!!

    @Test fun decodesGenuineTag() {
        assertEquals(TagData("HPL17-107", "AC", "PLA", 0x5B618F, 190, 230, 55, 65, 175, 330, 1000), TagData.decode(genuine))
        assertEquals(emptyList<String>(), TagData.compatibilityNotes(genuine))
    }

    @Test fun defaultsEncodeToExactlyTheGenuineUserPages() {
        val expected = genuine.subList(FIRST_USER_PAGE, LAST_USER_PAGE + 1).reduce { a, b -> a + b }
        assertEquals(expected.toHex(), TagData().encode().toHex())
    }

    @Test fun roundTripsOtherValues() {
        val d = TagData("ABCDEFGHIJKLMNOP", "Polymaker", "PLA+", 0x00FF7F, 205, 300, 0, 110, 285, 65535, 65535)
        val pages = List(4) { ByteArray(4) } + d.encode().toList().chunked(4).map { it.toByteArray() }
        assertEquals(d, TagData.decode(pages))
    }

    @Test fun rejectsBadInput() {
        assertTrue(TagData().problems().isEmpty())
        for (bad in listOf(
            TagData(sku = "X".repeat(17)), TagData(brand = "Größe"), TagData(type = ""), TagData(weightG = 70000),
            TagData(nozzleMin = 240), TagData(bedMin = 80), TagData(diameter = 0),
        )) assertEquals(bad.toString(), 1, bad.problems().size)
    }

    @Test fun explainsTheUnrecognisedCustomTag() {
        val p = genuine.toMutableList()
        p[4] = byteArrayOf(0x7B, 0, 0xE5.toByte(), 0)
        p[0x17] = ByteArray(4)
        "PLA+|Basic".toByteArray().copyOf(12).toList().chunked(4).forEachIndexed { i, b -> p[0x0F + i] = b.toByteArray() }
        assertEquals("PLA+|Basic", TagData.decode(p)!!.type)
        assertEquals(2, TagData.compatibilityNotes(p).size) // header and type; genuine ASA tags have page 17 zeroed too
    }

    @Test fun blankTagIsNotAceData() = assertNull(TagIo.scan(blank(Chip.NTAG213, 0x0F)).data)

    @Test fun dumpFormatsAndParsesBack() {
        val text = Dump.format(genuine)
        assertEquals("[04] 7B 00 65 00 |{.e.|", text.lines()[4])
        assertEquals("[05] 48 50 4C 31 |HPL1|", text.lines()[5])
        assertEquals(text, Dump.format(Dump.parse(text)!!))
        assertNull(Dump.parse("hello"))
    }

    @Test fun scansWholeMemoryOfEachChip() {
        for ((chip, size) in listOf(Chip.NTAG213 to 0x0F, Chip.NTAG215 to 0x11, Chip.NTAG216 to 0x13)) {
            val s = TagIo.scan(blank(chip, size))
            assertEquals(chip, s.chip)
            assertEquals(chip.pages, s.pages.size)
            assertNull(s.stoppedEarly)
        }
    }

    @Test fun unknownChipStopsAtRollover() {
        val s = TagIo.scan(FakeTag(blank(Chip.NTAG213, 0x0F).mem.take(42).toMutableList(), null))
        assertEquals(42, s.pages.size)
        assertEquals("Unknown chip (no version reply)", s.chipLabel)
    }

    @Test fun keepsPagesReadBeforeAnError() {
        val s = TagIo.scan(FakeTag(genuine.take(20).toMutableList(), version(0x0F)))
        assertEquals(20, s.pages.size)
        val cut = object : TagPort by FakeTag(genuine.toMutableList(), version(0x0F)) {
            override fun read(page: Int) = if (page >= 16) throw IOException() else genuine.subList(page, page + 4).reduce { a, b -> a + b }
        }
        assertEquals(16, TagIo.scan(cut).pages.size)
        assertEquals("Reading stopped at page 10.", TagIo.scan(cut).stoppedEarly)
    }

    @Test fun partlyReadTagIsDecodedWithWhatItHas() {
        val petg = TagData("HPEBK-103", "AC", "PETG", 0x102030, 231, 249, 71, 79, 170, 250, 750)
        val full = genuine.take(4) + petg.encode().toList().chunked(4).map { it.toByteArray() }
        assertNull(TagData.decode(full.take(0x14)))
        assertTrue(TagData.isAce(full.take(0x14)))
        assertEquals(petg.copy(nozzleMin = 230, nozzleMax = 250, bedMin = 70, bedMax = 80, diameter = 175, lengthM = 330, weightG = 1000),
            TagData.decode(full.take(0x18)))
        assertEquals(setOf("Nozzle", "Bed", "Diameter", "Length", "Weight"), TagData.missing(full.take(0x18)))
        assertEquals(231, TagData.decode(full.take(0x1C))!!.nozzleMin)
        assertEquals(setOf("Bed", "Diameter", "Length", "Weight"), TagData.missing(full.take(0x1C)))
        assertEquals(petg, TagData.decode(full.take(0x20)))
        assertTrue(TagData.missing(full.take(0x20)).isEmpty())
        // Sharing a partial dump must not turn the unread pages into zeros.
        assertEquals(0x18, Dump.parse(Dump.format(full.take(0x18)))!!.size)
    }

    @Test fun retriesAfterABriefLossOfContact() {
        var calls = 0
        val shaky = object : TagPort by FakeTag(genuine.toMutableList(), version(0x0F)) {
            override fun read(page: Int) = if (calls++ % 3 != 2) throw IOException() else genuine.subList(0, 45)
                .let { m -> (0 until 4).map { m[(page + it) % 45] }.reduce { a, b -> a + b } }
        }
        val s = TagIo.scan(shaky)
        assertEquals(45, s.pages.size)
        assertNull(s.stoppedEarly)
    }

    @Test fun shorterReadOfTheSameTagIsRecognised() {
        fun scan(pages: List<ByteArray>, uid: Byte = 1) = TagScan(byteArrayOf(uid), null, pages)
        assertTrue(scan(genuine.take(24)).isPartOf(scan(genuine)))
        assertFalse(scan(genuine).isPartOf(scan(genuine.take(24))))
        assertFalse(scan(genuine.take(24), 2).isPartOf(scan(genuine)))
        val rewritten = genuine.toMutableList().also { it[0x14] = ByteArray(4) }
        assertFalse(scan(rewritten.take(24)).isPartOf(scan(genuine)))
    }

    @Test fun writesOnlyUserPagesAndVerifies() {
        for ((chip, size) in listOf(Chip.NTAG213 to 0x0F, Chip.NTAG215 to 0x11, Chip.NTAG216 to 0x13)) {
            val tag = blank(chip, size)
            val before = tag.mem.toList()
            assertTrue(TagIo.write(tag, TagData()) is WriteResult.Success)
            assertEquals((0x04..0x27).toList(), tag.written)
            for (i in before.indices) if (i !in 0x04..0x27) assertSame(before[i], tag.mem[i])
            assertEquals(TagData(), TagIo.scan(tag).data)
        }
    }

    private fun failure(tag: FakeTag) = (TagIo.write(tag, TagData()) as WriteResult.Failure).title

    @Test fun genuineTagIsRefusedUntouched() {
        val tag = FakeTag(genuine.toMutableList(), version(0x0F))
        assertTrue(TagIo.scan(tag).passwordProtected)
        assertEquals("Password-protected tag", failure(tag))
        assertTrue(tag.written.isEmpty())
    }

    @Test fun protectedTagWithoutVersionReplyIsExplainedAfterTheFirstRefusal() {
        val tag = FakeTag(genuine.toMutableList(), null).apply { failWriteAt = 4 }
        assertEquals("Password-protected tag", failure(tag))
        assertTrue(tag.written.isEmpty())
    }

    @Test fun smallChipsAreRefusedBecauseTheirConfigPagesOverlap() {
        for (tag in listOf(blank(Chip.NTAG212, 0x0E), blank(Chip.NTAG210, 0x0B))) {
            assertEquals("This tag can't be used", failure(tag))
            assertTrue(tag.written.isEmpty())
        }
        val unknown = blank(Chip.NTAG213, 0x0F).mem.apply { this[3] = byteArrayOf(0xE1.toByte(), 0x10, 0x06, 0) }
        assertEquals("This tag can't be used", failure(FakeTag(unknown, null)))
    }

    @Test fun lockedTagsAreRefused() {
        val static = blank(Chip.NTAG213, 0x0F).apply { mem[2] = byteArrayOf(0, 0, 0x10, 0) }
        assertEquals("This tag is locked", failure(static))
        val dynamic = blank(Chip.NTAG215, 0x11).apply { mem[0x82] = byteArrayOf(2, 0, 0, 0) }
        assertEquals("This tag is locked", failure(dynamic))
    }

    @Test fun otherFailuresAreTold() {
        assertEquals("Lost the tag", failure(blank(Chip.NTAG213, 0x0F).apply { loseAtWrite = 0x10 }))
        assertEquals("The tag refused page 12", failure(blank(Chip.NTAG213, 0x0F).apply { failWriteAt = 0x12 }))
        assertEquals("Verification failed", failure(blank(Chip.NTAG213, 0x0F).apply { corrupt = 0x20 }))
        assertEquals("Lost the tag", failure(blank(Chip.NTAG213, 0x0F).apply { gone = true }))
    }
}
