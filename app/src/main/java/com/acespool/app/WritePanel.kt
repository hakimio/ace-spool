package com.acespool.app

import android.graphics.drawable.GradientDrawable
import android.text.method.DigitsKeyListener
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.acespool.app.databinding.DialogTypeBinding
import com.acespool.app.databinding.PanelWriteBinding
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import kotlin.math.roundToInt

/** The form that describes the tag to write. */
class WritePanel(
    private val ui: PanelWriteBinding,
    private val store: SpoolStore,
    private val onWrite: (TagData, spoolId: String?) -> Unit,
) {
    private val context = ui.root.context

    /** Full material name behind the form, such as "PLA Matte", so that a SKU with the same finish is picked. */
    private var material = "PLA"
    private var type = "PLA"

    /** What the colour is called, as long as it isn't changed. */
    private var colourName = ""
    private var spoolId: String? = null

    /** While true the SKU follows type and colour. Ends when the user chooses a SKU. */
    private var skuFollows = true
    private var filling = false

    init {
        ui.type.setSimpleItems((KNOWN_TYPES + CUSTOM).toTypedArray())
        ui.type.setOnItemClickListener { _, _, i, _ ->
            if (i < KNOWN_TYPES.size) setType(KNOWN_TYPES[i]) else {
                ui.type.setText(type, false)
                askCustomType()
            }
        }
        ui.diameter.keyListener = DigitsKeyListener.getInstance("0123456789.,")

        ui.colour.doAfterTextChanged {
            ui.colourBox.error = null
            ui.swatch.showColour(colour(), 12)
            if (!filling) colourName = ""
            updateSku()
            explainSku()
        }
        val pick = { context.pickColour(colour() ?: 0x808080) { ui.colour.setText("%06X".format(it)) } }
        ui.swatch.setOnClickListener { pick() }
        ui.colourBox.setEndIconOnClickListener { pick() }

        ui.sku.doAfterTextChanged {
            ui.skuBox.error = null
            if (!filling) skuFollows = false
            explainSku()
        }
        ui.skuBox.setEndIconOnClickListener {
            context.pickSku(Skus.ranked(rankBy(), colour() ?: 0x808080, colourName).ifEmpty { Skus.all }) { sku ->
                ui.sku.setText(sku.sku)
                if (type != sku.type) setType(sku.type)
            }
        }
        for ((field, box) in numberFields() + (ui.brand to ui.brandBox)) field.doAfterTextChanged { box.error = null }
        ui.writeButton.setOnClickListener {
            ui.root.hideKeyboard()
            read()?.let { onWrite(it, spoolId) }
        }
        fill(TagData(), "PLA")
        refreshPresets()
    }

    private fun numberFields(): List<Pair<TextInputEditText, TextInputLayout>> = listOf(
        ui.nozzleMin to ui.nozzleMinBox, ui.nozzleMax to ui.nozzleMaxBox, ui.bedMin to ui.bedMinBox,
        ui.bedMax to ui.bedMaxBox, ui.weight to ui.weightBox, ui.length to ui.lengthBox, ui.diameter to ui.diameterBox,
    )

    fun fill(tag: TagData, material: String = tag.type, colourName: String = "", spool: Spool? = null) {
        filling = true
        this.colourName = colourName
        this.material = material
        spoolId = spool?.id
        ui.brand.setText(tag.brand)
        type = tag.type
        ui.type.setText(type, false)
        ui.colour.setText("%06X".format(tag.rgb))
        ui.sku.setText(tag.sku)
        fillTemps(Temps(tag.nozzleMin, tag.nozzleMax, tag.bedMin, tag.bedMax))
        ui.weight.setText(tag.weightG.toString())
        ui.length.setText(tag.lengthM.toString())
        ui.diameter.setText(tag.diameterMm)
        filling = false
        skuFollows = true
        explainSku()
        refreshPresets()
        ui.root.getChildAt(0).scrollTo(0, 0)
    }

    private fun fillTemps(t: Temps) {
        ui.nozzleMin.setText(t.nozzleMin.toString())
        ui.nozzleMax.setText(t.nozzleMax.toString())
        ui.bedMin.setText(t.bedMin.toString())
        ui.bedMax.setText(t.bedMax.toString())
    }

    private fun colour() = ProfilesApi.parseRgb(ui.colour.text.toString().trim())

    private fun rankBy() = if (aceType(material) == type) material else type

    private fun setType(new: String) {
        type = new
        ui.type.setText(new, false)
        TYPE_TEMPS[new]?.let(::fillTemps)
        updateSku()
        explainSku()
    }

    private fun askCustomType() {
        val view = DialogTypeBinding.inflate(LayoutInflater.from(context))
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("Custom type")
            .setMessage("The ACE may only recognise ${KNOWN_TYPES.joinToString()}.")
            .setView(view.root)
            .setPositiveButton("Use type", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = view.name.text.toString().trim()
            if (text.isEmpty() || text.any { it !in ' '..'~' }) {
                view.nameBox.error = "Plain letters and digits only"
                return@setOnClickListener
            }
            setType(text)
            dialog.dismiss()
        }
    }

    private fun updateSku() {
        if (filling || !skuFollows) return
        val rgb = colour() ?: return
        filling = true
        ui.sku.setText(Skus.closest(rankBy(), rgb, colourName)?.sku.orEmpty())
        filling = false
        explainSku()
    }

    private fun explainSku() {
        val sku = ui.sku.text.toString()
        val known = Skus.describe(sku)
        ui.skuBox.helperText = when {
            sku.isEmpty() -> "The ACE seems to need an Anycubic SKU. Pick the closest one."
            known == null -> "Not a known Anycubic SKU. The ACE may ignore this tag."
            known.type != type -> "${known.label}. This doesn't match the type above."
            else -> {
                // Other brands' tags and spools may hold a stand-in that was picked less well.
                val better = colour()?.let { Skus.closest(rankBy(), it, colourName) }
                    ?.takeIf { !ui.brand.text.toString().trim().equals("AC", ignoreCase = true) && it.hue != known.hue }
                known.label + if (better == null) "" else ". A closer colour is ${better.sku} (${better.colour})."
            }
        }
    }

    /** The form as tag data, or null after marking what is wrong. */
    private fun read(): TagData? {
        var ok = true
        fun fail(box: TextInputLayout, message: String) {
            box.error = message
            if (ok) box.requestFocus()
            ok = false
        }

        fun text(field: TextInputEditText, box: TextInputLayout): String {
            val s = field.text.toString().trim()
            if (s.any { it !in ' '..'~' }) fail(box, "Plain letters and digits only")
            return s
        }

        fun number(field: TextInputEditText, box: TextInputLayout, range: IntRange): Int {
            val n = field.text.toString().toIntOrNull()
            if (n == null || n !in range) {
                fail(box, "${range.first}–${range.last}")
                return 0
            }
            return n
        }

        val brand = text(ui.brand, ui.brandBox)
        val rgb = colour() ?: 0.also { fail(ui.colourBox, "6 digits, like 5B618F") }
        val sku = text(ui.sku, ui.skuBox)
        val nozzleMin = number(ui.nozzleMin, ui.nozzleMinBox, 0..500)
        val nozzleMax = number(ui.nozzleMax, ui.nozzleMaxBox, 0..500)
        if (ok && nozzleMin > nozzleMax) fail(ui.nozzleMaxBox, "Lower than min")
        val bedMin = number(ui.bedMin, ui.bedMinBox, 0..200)
        val bedMax = number(ui.bedMax, ui.bedMaxBox, 0..200)
        if (ok && bedMin > bedMax) fail(ui.bedMaxBox, "Lower than min")
        val weight = number(ui.weight, ui.weightBox, 1..65535)
        val length = number(ui.length, ui.lengthBox, 1..65535)
        val diameter = ui.diameter.text.toString().replace(',', '.').toDoubleOrNull()?.let { (it * 100).roundToInt() } ?: 0
        if (diameter !in 100..400) fail(ui.diameterBox, "1.00–4.00")
        if (!ok) return null
        return TagData(sku, brand, type, rgb, nozzleMin, nozzleMax, bedMin, bedMax, diameter, length, weight)
    }

    fun refreshPresets() {
        ui.presets.removeAllViews()
        val linked = spoolId?.let(store::get)
        if (linked == null) spoolId = null
        if (linked != null) addChip("For ${linked.title}", linked.tag.rgb).apply {
            isCloseIconVisible = true
            closeIconContentDescription = "Don't link the tag to this spool"
            setOnCloseIconClickListener {
                spoolId = null
                refreshPresets()
            }
        }
        for (s in store.all().filter { it.id != spoolId }.take(8)) {
            addChip(s.title, s.tag.rgb).setOnClickListener { fill(s.tag, s.material, s.name, s) }
        }
        for (type in KNOWN_TYPES) {
            val base = if (type == "PLA") TagData() else Filament("Anycubic", type, "", 0x000000).toTag()
            addChip("Anycubic ${type.uppercase(Locale.ROOT)}", base.rgb).setOnClickListener { fill(base) }
        }
    }

    private companion object {
        const val CUSTOM = "Custom…"
    }

    private fun addChip(label: String, rgb: Int) = Chip(context).apply {
        text = label
        chipIcon = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(rgb or 0xFF000000.toInt())
            setStroke(context.dp(1), context.getColor(R.color.text_soft))
        }
        chipIconSize = context.dp(18).toFloat()
        iconStartPadding = context.dp(6).toFloat()
        ui.presets.addView(this)
    }
}
