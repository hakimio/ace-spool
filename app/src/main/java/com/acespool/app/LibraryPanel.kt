package com.acespool.app

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.acespool.app.databinding.PanelLibraryBinding
import com.acespool.app.databinding.RowFilamentBinding
import com.acespool.app.databinding.SheetFilamentBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.UUID

private class Row(
    val rgb: Int?, val title: String, val subtitle: String, val trailing: String, val open: () -> Unit,
)

/** My spools, and the catalogues to find new ones in. */
class LibraryPanel(
    private val ui: PanelLibraryBinding,
    private val model: AppModel,
    private val say: (String) -> Unit,
    private val onWrite: (TagData, material: String, colourName: String, Spool?) -> Unit,
    private val onAccount: () -> Unit,
) {
    private val context = ui.root.context
    private val adapter = Rows()
    private var catalog: List<Filament>? = null

    // Results of the last online search.
    private var found: List<Filament> = emptyList()
    private var foundFor: String? = null
    private var foundPage = 0
    private var more = false
    private var busy = 0

    private val mine get() = ui.mode.checkedButtonId == R.id.modeMine
    private val online get() = !mine && ui.source.checkedChipId == R.id.sourceOnline
    private val query get() = ui.search.text.toString().trim()

    init {
        ui.list.adapter = adapter
        for (type in listOf("PLA", "PLA+", "PETG", "ABS", "ASA", "TPU", "Other")) addFilter(ui.types, type, null)
        for (hue in Hue.entries) addFilter(ui.hues, hue.label, hue.swatch)
        ui.mode.addOnButtonCheckedListener { _, _, checked ->
            if (checked) {
                ui.search.setText("")
                refresh(toTop = true)
            }
        }
        ui.source.setOnCheckedStateChangeListener { _, _ -> refresh(toTop = true) }
        ui.types.setOnCheckedStateChangeListener { _, _ -> refresh(toTop = true) }
        ui.hues.setOnCheckedStateChangeListener { _, _ -> refresh(toTop = true) }
        ui.search.doAfterTextChanged { if (!online) refresh(toTop = true) }
        ui.search.setOnEditorActionListener { v, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                v.hideKeyboard()
                if (online) searchOnline(1)
            }
            true
        }
        ui.sync.setOnClickListener { sync() }
        refresh()
    }

    private fun addFilter(group: ChipGroup, label: String, rgb: Int?) {
        val chip = Chip(context, null, com.google.android.material.R.attr.chipStyle)
        chip.text = label
        chip.isCheckable = true
        if (rgb != null) {
            chip.chipIcon = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(rgb or 0xFF000000.toInt())
                setStroke(context.dp(1), context.getColor(R.color.text_soft))
            }
            chip.chipIconSize = context.dp(18).toFloat()
            chip.iconStartPadding = context.dp(6).toFloat()
        }
        group.addView(chip)
    }

    private fun picked(group: ChipGroup) =
        group.checkedChipId.takeIf { it != ChipGroup.NO_ID }?.let { group.findViewById<Chip>(it).text.toString() }

    private fun working(start: Boolean) {
        busy += if (start) 1 else -1
        ui.progress.visibility = if (busy > 0) android.view.View.VISIBLE else android.view.View.INVISIBLE
    }

    fun refresh(toTop: Boolean = false) {
        val type = picked(ui.types)
        val hue = picked(ui.hues)
        fun passes(material: String, rgb: Int?): Boolean {
            val t = aceType(material)
            return (type == null || t == type || (type == "Other" && t !in KNOWN_TYPES)) &&
                (hue == null || (rgb != null && Hue.of(rgb).label == hue))
        }
        ui.source.shown(!mine)
        ui.sync.shown(mine && model.apiKey != null)
        ui.filters.shown(!online || found.isNotEmpty())
        ui.searchBox.hint = when {
            mine -> "Search my spools"
            online -> "Search 3D Filament Profiles"
            else -> "Brand, type or colour"
        }
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        var empty = ""
        var button: Pair<String, () -> Unit>? = null

        val rows: List<Row> = when {
            mine -> {
                val all = model.store.all()
                if (all.isEmpty()) {
                    empty = "No spools yet. Scan a tag and save it, or find your filament in the catalogue."
                    button = "Find filament" to { ui.mode.check(R.id.modeFind) }
                } else empty = "No spool matches."
                all.filter { it.matches(words) && passes(it.material, it.tag.rgb) }.map(::spoolRow)
                    .also { ui.count.text = count(it.size, "spool") }
            }
            online -> {
                if (model.apiKey == null) {
                    empty = "Searching 3dfilamentprofiles.com and keeping your spools in your account there needs an " +
                        "API key, which comes with a paid plan. The offline catalogue is free."
                    button = "Add API key" to onAccount
                } else empty = if (foundFor == null) "Type what you are looking for, then press search on the keyboard."
                else "Nothing found for \"$foundFor\"."
                val rows = found.filter { passes(it.material, it.rgb) }.map { filamentRow(it) { openOnline(it) } }
                ui.count.text = if (foundFor == null) "" else count(rows.size, "filament") + " from 3dfilamentprofiles.com"
                if (more) rows + Row(null, "Show more results", "", "") { searchOnline(foundPage + 1) } else rows
            }
            else -> {
                val all = catalog
                if (all == null) {
                    loadCatalog()
                    emptyList()
                } else {
                    empty = "Nothing found. Try fewer words or clear the filters."
                    all.filter { it.matches(words) && passes(it.material, it.rgb) }
                        .map { filamentRow(it) { open(it) } }
                        .also { ui.count.text = count(it.size, "filament") }
                }
            }
        }
        adapter.show(rows)
        if (toTop) ui.list.scrollToPosition(0)
        ui.empty.shown(rows.isEmpty() && empty.isNotEmpty() && busy == 0)
        ui.emptyText.text = empty
        ui.emptyButton.shown(button != null)
        button?.let { (label, action) ->
            ui.emptyButton.text = label
            ui.emptyButton.setOnClickListener { action() }
        }
    }

    private fun count(n: Int, what: String) = "%,d %s%s".format(n, what, if (n == 1) "" else "s")

    private fun loadCatalog() {
        if (busy > 0) return
        ui.count.text = ""
        working(true)
        model.background({ model.catalog }) {
            working(false)
            catalog = it.getOrNull() ?: emptyList()
            refresh()
        }
    }

    private fun searchOnline(page: Int) {
        val api = model.api ?: return refresh()
        val q = query
        if (q.isEmpty() || busy > 0) return
        working(true)
        model.background({ api.search(q, page) }) { result ->
            working(false)
            result.onSuccess {
                found = if (page == 1) it.items else found + it.items
                foundFor = q
                foundPage = page
                more = it.more
            }.onFailure { say(explain(it)) }
            refresh(toTop = page == 1)
        }
    }

    private fun explain(e: Throwable) =
        if (e is ApiException) e.message!! else "Couldn't reach 3dfilamentprofiles.com. Check your connection."

    fun sync() {
        if (busy > 0) return
        working(true)
        model.sync { result ->
            working(false)
            result.onSuccess { say(if (it.isEmpty()) "Spools are up to date" else it.joinToString("\n")) }
                .onFailure { say(explain(it)) }
            refresh()
        }
    }

    private fun spoolRow(s: Spool) = Row(
        s.tag.rgb, s.title,
        listOfNotNull(
            s.material,
            if (s.tagIds.isEmpty()) null else "tagged",
            if (model.apiKey != null && s.dirty) "not synced yet" else null,
        ).joinToString(" · "),
        "${s.remainingG} g",
    ) { open(s) }

    private fun filamentRow(f: Filament, open: () -> Unit) =
        Row(f.rgb, f.name.ifBlank { f.material }, "${f.brand} · ${f.material}", "", open)

    /** Search results lack temperatures, so get the full record first. */
    private fun openOnline(f: Filament) {
        val api = model.api ?: return
        if (busy > 0) return
        working(true)
        model.background({ api.filament(f.onlineId!!) }) { result ->
            working(false)
            result.onSuccess(::open).onFailure { say(explain(it)) }
        }
    }

    private fun sheet(): Pair<BottomSheetDialog, SheetFilamentBinding> {
        ui.root.hideKeyboard()
        val dialog = BottomSheetDialog(context)
        val s = SheetFilamentBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(s.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        return dialog to s
    }

    private fun open(f: Filament) {
        val (dialog, s) = sheet()
        val tag = f.toTag()
        val guess = if (f.hasTemps) "" else "\nTemperatures are typical values, not this brand's own."
        s.specs.show(f.name.ifBlank { f.material }, "${f.brand} · ${f.material}$guess", tag)
        s.spoolFields.shown(false)
        s.delete.shown(false)
        s.link.shown(f.url != null)
        s.link.setOnClickListener { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.url))) }
        s.primary.setOnClickListener {
            dialog.dismiss()
            onWrite(tag, f.material, f.name, null)
        }
        s.secondary.text = "Add to my spools"
        s.secondary.setOnClickListener {
            dialog.dismiss()
            model.store.put(
                Spool(
                    id = UUID.randomUUID().toString(), brand = f.brand, material = f.material, name = f.name,
                    tag = tag, remainingG = f.weightG, onlineId = f.onlineId, hasDetails = f.hasTemps,
                ),
            )
            say("Added to My spools")
            model.onSpoolsChanged()
            if (f.onlineId != null) sync()
        }
        dialog.show()
    }

    fun open(spool: Spool) {
        val (dialog, s) = sheet()
        s.specs.show(spool.title, spool.material, spool.tag)
        s.remaining.setText(spool.remainingG.toString())
        s.notes.setText(spool.notes)
        s.spoolInfo.text = listOfNotNull(
            if (spool.tagIds.isEmpty()) "No tag linked yet." else "Tag ${spool.tagIds.joinToString()}",
            when {
                spool.shortCode != null -> "In your 3D Filament Profiles account as ${spool.shortCode}."
                model.apiKey == null -> null
                spool.onlineId != null -> "Waiting to be added to your 3D Filament Profiles account."
                else -> "Only on this phone. To keep a spool in your account, add it from a 3D Filament Profiles search."
            },
            if (spool.hasDetails) null else "Temperatures are typical values, not this brand's own.",
        ).joinToString("\n")
        s.link.shown(false)

        fun save(): Boolean {
            val grams = s.remaining.text.toString().toIntOrNull()
            if (grams == null || grams > 10_000) {
                s.remainingBox.error = "0–10000"
                return false
            }
            val now = model.store.get(spool.id) ?: return true
            val notes = s.notes.text.toString().trim()
            if (grams != now.remainingG || notes != now.notes) {
                model.store.put(now.copy(remainingG = grams, notes = notes))
                model.onSpoolsChanged()
                if (spool.onlineId != null) model.sync { it.onFailure { e -> say(explain(e)) } }
            }
            return true
        }
        s.secondary.text = "Save changes"
        s.secondary.setOnClickListener { if (save()) dialog.dismiss() }
        s.primary.setOnClickListener {
            if (!save()) return@setOnClickListener
            dialog.dismiss()
            writeSpool(model.store.get(spool.id) ?: return@setOnClickListener)
        }
        s.delete.setOnClickListener { confirmDelete(spool) { dialog.dismiss() } }
        dialog.show()
    }

    /** Spools that came from the account lack temperatures; fetch them before they go onto a tag. */
    private fun writeSpool(spool: Spool) {
        val api = model.api
        if (spool.hasDetails || spool.onlineId == null || api == null || busy > 0) {
            return onWrite(spool.tag, spool.material, spool.name, spool)
        }
        working(true)
        model.background({ api.filament(spool.onlineId) }) { result ->
            working(false)
            result.onSuccess { f -> model.store.amend(spool.id) { it.copy(tag = f.toTag(), hasDetails = f.hasTemps) } }
                .onFailure { say(explain(it) + " Typical temperatures are filled in.") }
            val fresh = model.store.get(spool.id) ?: return@background
            onWrite(fresh.tag, fresh.material, fresh.name, fresh)
        }
    }

    private fun confirmDelete(spool: Spool, done: () -> Unit) {
        val shared = spool.shortCode != null && model.apiKey != null
        MaterialAlertDialogBuilder(context)
            .setTitle("Delete ${spool.title}?")
            .setMessage(
                if (shared) "It is also deleted from your 3D Filament Profiles account. This can't be undone here."
                else "This can't be undone. The tag itself is not changed.",
            )
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                done()
                fun forget() {
                    model.store.remove(listOf(spool.id))
                    model.onSpoolsChanged()
                    say("Spool deleted")
                }
                val api = if (shared) model.api else null
                if (api == null) return@setPositiveButton forget()
                working(true)
                model.background({ api.deleteSpool(spool.shortCode!!) }) { result ->
                    working(false)
                    result.onSuccess { forget() }.onFailure { say("Not deleted. " + explain(it)) }
                }
            }
            .show()
    }

    private class Rows : RecyclerView.Adapter<Rows.Holder>() {
        private var rows: List<Row> = emptyList()

        class Holder(val ui: RowFilamentBinding) : RecyclerView.ViewHolder(ui.root)

        @Suppress("NotifyDataSetChanged") // the whole list changes with every search
        fun show(new: List<Row>) {
            rows = new
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            Holder(RowFilamentBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(h: Holder, i: Int) {
            val r = rows[i]
            h.ui.swatch.showColour(r.rgb)
            h.ui.title.text = r.title
            h.ui.subtitle.text = r.subtitle
            h.ui.subtitle.shown(r.subtitle.isNotEmpty())
            h.ui.trailing.text = r.trailing
            h.ui.root.setOnClickListener { r.open() }
        }
    }
}
