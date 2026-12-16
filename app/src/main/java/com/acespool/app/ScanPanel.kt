package com.acespool.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import com.acespool.app.databinding.PanelScanBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.UUID

/** Shows the last tag that was read. */
class ScanPanel(
    private val ui: PanelScanBinding,
    private val model: AppModel,
    private val say: (String) -> Unit,
    private val onClone: (TagData, Filament) -> Unit,
    private val onOpenSpool: (Spool) -> Unit,
) {
    private val context = ui.root.context
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    init {
        ui.copyDump.setOnClickListener {
            val text = model.scan?.asText() ?: return@setOnClickListener
            clipboard.setPrimaryClip(ClipData.newPlainText("Tag dump", text))
            say("Dump copied")
        }
        ui.shareDump.setOnClickListener {
            val text = model.scan?.asText() ?: return@setOnClickListener
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, "Share tag dump"))
        }
        ui.pasteDump.setOnClickListener {
            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val pages = Dump.parse(text)
            if (pages == null) say("Copy a tag dump first, with lines like [04] 7B 00 65 00")
            else show(TagScan(ByteArray(0), null, pages))
        }
        ui.copyToForm.setOnClickListener { model.scan?.data?.let { onClone(it, identify(it)) } }
        ui.saveSpool.setOnClickListener { save() }
        refresh()
    }

    /** Looks at the linked spool first, as that is what the user calls it. */
    private fun identify(data: TagData): Filament {
        val spool = model.scan?.uid?.takeIf { it.isNotEmpty() }?.let { model.store.byTag(it.toHex("")) }
        if (spool != null && spool.tag.rgb == data.rgb && spool.tag.type == data.type) {
            return Filament(spool.brand, spool.material, spool.name, data.rgb)
        }
        return Catalog.identify(data, model.catalog)
    }

    fun show(scan: TagScan) {
        model.scan = scan
        refresh()
        ui.root.scrollTo(0, 0)
    }

    fun refresh() {
        val scan = model.scan
        ui.result.shown(scan != null)
        if (scan == null) return
        val pasted = scan.uid.isEmpty()
        val data = scan.data
        val spool = if (pasted) null else model.store.byTag(scan.uid.toHex(""))
        ui.scanTitle.text = "Hold another tag to your phone"
        ui.scanHint.text = "The result below is replaced when a new tag is read."

        ui.spoolCard.shown(spool != null)
        if (spool != null) {
            ui.spoolText.text = "This is your spool ${spool.title}, with ${spool.remainingG} g left. Tap to open it."
            ui.spoolCard.setOnClickListener { onOpenSpool(spool) }
        }

        ui.dataCard.shown(data != null)
        if (data != null) {
            val missing = TagData.missing(scan.pages)
            val what = identify(data)
            ui.specs.show(
                what.name.ifBlank { Hue.of(data.rgb).label }, "${what.brand} · ${what.material}".trim(' ', '·'), data, missing,
            )
            val problems = TagData.compatibilityNotes(scan.pages)
            val notes = listOfNotNull(
                if (missing.isEmpty()) null
                else "Only part of this tag was read. Scan it again for the rest. If you clone or save it now, typical " +
                    "values are used for: ${missing.joinToString().lowercase()}.",
                if (problems.isEmpty()) null
                else "The ACE may not recognise this tag:\n" + problems.joinToString("\n") { "• $it" },
            )
            ui.notes.shown(notes.isNotEmpty())
            ui.notes.text = notes.joinToString("\n\n")
            ui.saveSpool.shown(spool == null)
        }

        ui.chip.text = if (pasted) "Pasted dump" else scan.chipLabel
        ui.chipDetail.text = listOfNotNull(
            if (pasted) null else "UID ${scan.uidHex}",
            "${scan.pages.size} pages",
            when {
                data != null -> null
                scan.pages.size <= FIRST_USER_PAGE || TagData.isAce(scan.pages) ->
                    "Too little was read to show the filament. Hold the tag still and scan it again."
                else -> "No Anycubic ACE data on this tag. It may be blank: fill in the Write tab to use it."
            },
            if (scan.passwordProtected) "Password protected: this tag can be read and cloned, but not rewritten." else null,
            scan.stoppedEarly,
        ).joinToString("\n")
        ui.dump.text = Dump.format(scan.pages)
    }

    private fun save() {
        val scan = model.scan ?: return
        val data = scan.data ?: return
        val uid = scan.uid.toHex("")
        val mine = model.store.all()

        fun saveNew() {
            val what = identify(data)
            model.store.put(
                Spool(
                    id = UUID.randomUUID().toString(),
                    brand = what.brand, material = what.material, name = what.name.ifBlank { data.hex },
                    tag = data, remainingG = data.weightG,
                    tagIds = if (uid.isEmpty()) emptyList() else listOf(uid),
                ),
            )
            say("Saved to My spools")
            model.onSpoolsChanged()
        }
        if (uid.isEmpty() || mine.isEmpty()) return saveNew()
        MaterialAlertDialogBuilder(context)
            .setTitle("Save spool")
            .setItems(arrayOf("As a new spool") + mine.map { "This is ${it.title} (${it.remainingG} g)" }) { _, i ->
                if (i == 0) return@setItems saveNew()
                model.store.linkTag(mine[i - 1].id, uid)
                say("Tag linked to ${mine[i - 1].title}")
                model.onSpoolsChanged()
                model.sync()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
