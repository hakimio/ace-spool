package com.acespool.app

import java.io.IOException

/** The few tag commands this app needs. Implemented by [NfcTagPort]; faked in tests. */
interface TagPort {
    val uid: ByteArray

    /** GET_VERSION answer, or null when the chip does not support it. */
    fun version(): ByteArray?

    /** READ: 16 bytes starting at [page]. Chips roll over to page 0 past the end of memory. */
    fun read(page: Int): ByteArray

    /** WRITE one 4-byte page. */
    fun write(page: Int, data: ByteArray)

    /** Re-selects the tag, which an error reply puts to sleep. */
    fun reconnect()
}

/** [configPage] is CFG0, whose last byte is AUTH0. [writable] is false where 0x04..0x27 would hit lock/config pages. */
enum class Chip(val label: String, val pages: Int, val configPage: Int?, val writable: Boolean) {
    NTAG210("NTAG210", 20, 0x10, false),
    NTAG212("NTAG212", 41, 0x25, false),
    NTAG213("NTAG213", 45, 0x29, true),
    NTAG215("NTAG215", 135, 0x83, true),
    NTAG216("NTAG216", 231, 0xE3, true),
    UL11("MIFARE Ultralight EV1 (MF0UL11)", 20, 0x10, false),
    UL21("MIFARE Ultralight EV1 (MF0UL21)", 41, 0x25, false);

    companion object {
        fun of(version: ByteArray?): Chip? {
            if (version == null || version.size < 8) return null
            return when (version[2].toInt() to version[6].toInt()) {
                0x04 to 0x0B -> NTAG210
                0x04 to 0x0E -> NTAG212
                0x04 to 0x0F -> NTAG213
                0x04 to 0x11 -> NTAG215
                0x04 to 0x13 -> NTAG216
                0x03 to 0x0B -> UL11
                0x03 to 0x0E -> UL21
                else -> null
            }
        }
    }
}

class TagScan(
    val uid: ByteArray,
    val version: ByteArray?,
    val pages: List<ByteArray>,
    /** Set when reading stopped before the known end of memory. */
    val stoppedEarly: String? = null,
) {
    val chip = Chip.of(version)
    val uidHex: String get() = uid.toHex(":")
    val chipLabel: String
        get() = chip?.label ?: version?.let { "Unknown chip (version ${it.toHex()})" }
            ?: "Unknown chip (no version reply)"
    val data: TagData? get() = TagData.decode(pages)
    val passwordProtected: Boolean
        get() = chip?.configPage?.let { pages.getOrNull(it) }?.let { it[3].toInt() and 0xFF <= LAST_USER_PAGE } ?: false

    /** True if [other] is the same tag with the same contents, but read further. */
    fun isPartOf(other: TagScan) = uid.contentEquals(other.uid) && pages.size < other.pages.size &&
        pages.indices.all { pages[it].contentEquals(other.pages[it]) }

    fun asText() = buildString {
        if (uid.isNotEmpty()) appendLine("UID: $uidHex\nChip: $chipLabel")
        append(Dump.format(pages))
    }
}

sealed class WriteResult {
    class Success(val uid: ByteArray) : WriteResult()
    class Failure(val title: String, val detail: String) : WriteResult()
}

object TagIo {
    private const val MAX_PAGES = 256
    private const val READ_ATTEMPTS = 3

    fun scan(port: TagPort): TagScan {
        val version = port.version()
        val limit = Chip.of(version)?.pages ?: MAX_PAGES
        val pages = ArrayList<ByteArray>()
        var stopped: String? = null
        read@ while (pages.size < limit) {
            val block = try {
                readPatiently(port, pages.size)
            } catch (e: IOException) {
                if (pages.isEmpty()) throw e
                if (limit != MAX_PAGES) stopped = "Reading stopped at page %02X.".format(pages.size)
                break
            }
            for (i in 0 until 4) {
                if (pages.size >= limit) break@read
                val page = block.copyOfRange(i * PAGE_SIZE, (i + 1) * PAGE_SIZE)
                // Page 0 holds the UID, so seeing it again means the chip rolled over at the end of memory.
                if (pages.isNotEmpty() && page.contentEquals(pages[0])) break@read
                pages += page
            }
        }
        return TagScan(port.uid, version, pages, stopped)
    }

    /** Reads 4 pages, trying again after a brief loss of contact. */
    private fun readPatiently(port: TagPort, page: Int): ByteArray {
        var failure = IOException("The tag refused to be read")
        repeat(READ_ATTEMPTS) { attempt ->
            try {
                if (attempt > 0) port.reconnect()
                val block = port.read(page)
                if (block.size >= 4 * PAGE_SIZE) return block
            } catch (e: IOException) {
                failure = e
            }
        }
        throw failure
    }

    /** Writes [data] to pages 0x04..0x27 only, then reads them back. Checks for protection before touching anything. */
    fun write(port: TagPort, data: TagData): WriteResult {
        val bytes = data.encode()
        try {
            refusal(port)?.let { return it }
        } catch (_: IOException) {
            return WriteResult.Failure("Lost the tag", "Nothing was written. Hold the phone still on the tag and try again.")
        }

        for (page in FIRST_USER_PAGE..LAST_USER_PAGE) {
            val offset = (page - FIRST_USER_PAGE) * PAGE_SIZE
            try {
                port.write(page, bytes.copyOfRange(offset, offset + PAGE_SIZE))
            } catch (_: IOException) {
                return explainFailedWrite(port, page)
            }
        }

        val bad = try {
            (FIRST_USER_PAGE..LAST_USER_PAGE step 4).flatMap { first ->
                val block = port.read(first)
                (0 until 4).filter { i ->
                    val offset = (first + i - FIRST_USER_PAGE) * PAGE_SIZE
                    block.size < 16 || !block.copyOfRange(i * PAGE_SIZE, (i + 1) * PAGE_SIZE)
                        .contentEquals(bytes.copyOfRange(offset, offset + PAGE_SIZE))
                }.map { first + it }
            }
        } catch (_: IOException) {
            return WriteResult.Failure(
                "Written, but not verified",
                "The tag moved away before it could be checked. Write it again to be sure.",
            )
        }
        if (bad.isNotEmpty()) {
            return WriteResult.Failure(
                "Verification failed",
                "These pages do not match what was written: ${bad.joinToString { "%02X".format(it) }}. Try again, or use another tag.",
            )
        }
        return WriteResult.Success(port.uid)
    }

    private fun refusal(port: TagPort): WriteResult.Failure? {
        val version = port.version()
        val chip = Chip.of(version)
        val tooSmall = WriteResult.Failure(
            "This tag can't be used",
            "ACE data needs 144 bytes of free memory. Use an NTAG213 or NTAG215 tag. Nothing was written.",
        )
        if (chip != null && !chip.writable) return tooSmall
        val start = port.read(0)
        if (start.size < 16) throw IOException("short read")
        // Byte 2 of the capability container is the user memory size in 8-byte units.
        if (chip == null && (start[12] != 0xE1.toByte() || (start[14].toInt() and 0xFF) * 8 < 144)) return tooSmall

        // Lock bits for pages 4..15 (bit 3 of the first byte covers page 3, which is never written).
        val staticLock = (start[10].toInt() and 0xF0) or (start[11].toInt() and 0xFF)
        if (staticLock != 0) return locked()

        if (chip != null) {
            val config = chip.configPage!!
            val block = port.read(config - 1)
            if (block.size < 16) throw IOException("short read")
            val dynamicLock = when (chip) {
                Chip.NTAG213 -> (block[0].toInt() and 0xFF) or (block[1].toInt() and 0x0F)
                else -> block[0].toInt() and 0x03
            }
            if (dynamicLock != 0) return locked()
            if (block[7].toInt() and 0xFF <= LAST_USER_PAGE) return protectedTag("Nothing was written.")
        }
        return null
    }

    private fun locked() = WriteResult.Failure(
        "This tag is locked",
        "It was permanently set to read-only. Nothing was written. Use another tag.",
    )

    private fun protectedTag(note: String) = WriteResult.Failure(
        "Password-protected tag",
        "Original Anycubic tags can be read but not rewritten. $note Use a blank NTAG213 or NTAG215 tag.",
    )

    private fun explainFailedWrite(port: TagPort, page: Int): WriteResult.Failure {
        val stillThere = try {
            port.reconnect()
            port.read(0).size >= 16
        } catch (_: IOException) {
            false
        }
        return when {
            !stillThere -> WriteResult.Failure(
                "Lost the tag",
                "The tag moved away at page %02X and may be incomplete. Hold it still and write it again.".format(page),
            )
            page == FIRST_USER_PAGE -> protectedTag("It refused the first page, so nothing was written.")
            else -> WriteResult.Failure(
                "The tag refused page %02X".format(page),
                "Part of it is protected or worn out, so its data is incomplete. Try again, or use another tag.",
            )
        }
    }
}
