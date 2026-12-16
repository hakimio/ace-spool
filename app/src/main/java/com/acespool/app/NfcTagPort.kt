package com.acespool.app

import android.nfc.Tag
import android.nfc.tech.MifareUltralight
import android.nfc.tech.NfcA
import android.nfc.tech.TagTechnology
import java.io.Closeable
import java.io.IOException

/**
 * Talks to a real tag. Android may not offer [MifareUltralight] for chips whose UID is not NXP's
 * (the genuine tag this app was designed around starts with 53, not 04), so the same commands are sent
 * over [NfcA] in that case.
 */
class NfcTagPort(tag: Tag) : TagPort, Closeable {
    override val uid: ByteArray = tag.id
    private val nfcA = NfcA.get(tag) ?: throw IOException("Not an NFC-A tag")
    private val ultralight: MifareUltralight? = MifareUltralight.get(tag)
    private var open: TagTechnology? = null

    private fun <T : TagTechnology> use(tech: T): T {
        if (open !== tech || !tech.isConnected) {
            close()
            tech.connect()
            open = tech
        }
        return tech
    }

    /** Newer Android versions throw [SecurityException] when contact was lost and the tag found again. */
    private inline fun <T> io(command: () -> T): T = try {
        command()
    } catch (e: SecurityException) {
        throw IOException("Lost the tag", e)
    }

    override fun version(): ByteArray? = try {
        io { use(nfcA).transceive(byteArrayOf(0x60)) }.takeIf { it.size >= 8 }
    } catch (_: IOException) {
        null
    } finally {
        close() // also wakes the tag if it rejected the command
    }

    override fun read(page: Int): ByteArray = io {
        if (ultralight != null) use(ultralight).readPages(page)
        else use(nfcA).transceive(byteArrayOf(0x30, page.toByte()))
    }

    override fun write(page: Int, data: ByteArray) {
        require(page in FIRST_USER_PAGE..LAST_USER_PAGE && data.size == PAGE_SIZE) { "Refusing to write page $page" }
        io {
            if (ultralight != null) {
                use(ultralight).writePage(page, data)
            } else {
                val reply = use(nfcA).transceive(byteArrayOf(0xA2.toByte(), page.toByte()) + data)
                if (reply.isNotEmpty() && reply[0].toInt() and 0x0F != ACK) throw IOException("Tag refused the write")
            }
        }
    }

    override fun reconnect() = close()

    override fun close() {
        try {
            open?.close()
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
        open = null
    }

    private companion object {
        const val ACK = 0x0A
    }
}
