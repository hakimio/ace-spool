package com.acespool.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TableRow
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.acespool.app.databinding.DialogColourBinding
import com.acespool.app.databinding.RowFilamentBinding
import com.acespool.app.databinding.ViewSpecsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun View.shown(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

fun View.hideKeyboard() {
    ViewCompat.getWindowInsetsController(this)?.hide(WindowInsetsCompat.Type.ime())
}

/** Paints the view as a colour dot, outlined so that white and black stay visible on any background. */
fun View.showColour(rgb: Int?, cornerDp: Int = 100) {
    background = GradientDrawable().apply {
        cornerRadius = context.dp(cornerDp).toFloat()
        setColor(if (rgb == null) Color.TRANSPARENT else rgb or 0xFF000000.toInt())
        setStroke(context.dp(1), context.getColor(R.color.text_soft))
    }
}

/** [missing] names the rows whose value could not be read from the tag. */
fun ViewSpecsBinding.show(heading: String, sub: String, tag: TagData, missing: Set<String> = emptySet()) {
    swatch.showColour(tag.rgb)
    title.text = heading
    subtitle.text = sub
    table.removeAllViews()
    fun range(a: Int, b: Int) = if (a == b) "$a °C" else "$a–$b °C"
    val sku = Skus.describe(tag.sku)
    for ((name, value) in listOf(
        "SKU" to if (sku == null) tag.sku.ifEmpty { "None" } else "${tag.sku}\n${if (tag.isAnycubic) "" else "Anycubic match: "}${sku.label}",
        "Brand" to tag.brand.ifEmpty { "None" },
        "Type" to tag.type,
        "Colour" to tag.hex,
        "Nozzle" to range(tag.nozzleMin, tag.nozzleMax),
        "Bed" to range(tag.bedMin, tag.bedMax),
        "Diameter" to "${tag.diameterMm} mm",
        "Length" to "${tag.lengthM} m",
        "Weight" to "${tag.weightG} g",
    )) {
        val row = TableRow(root.context)
        row.setPadding(0, root.context.dp(4), 0, root.context.dp(4))
        row.addView(TextView(root.context, null, 0, R.style.Soft).apply {
            text = name
            minWidth = context.dp(96)
        })
        row.addView(TextView(root.context).apply {
            text = if (name in missing) "Not read" else value
            textSize = 15f
            setTextColor(context.getColor(R.color.text))
        })
        table.addView(row)
    }
}

/** Lets the user pick an Anycubic SKU; [skus] come best match first. */
fun Context.pickSku(skus: List<Sku>, picked: (Sku) -> Unit) {
    val adapter = object : BaseAdapter() {
        override fun getCount() = skus.size
        override fun getItem(i: Int) = skus[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = if (old != null) RowFilamentBinding.bind(old)
            else RowFilamentBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            row.root.isClickable = false // the list handles taps
            row.root.isFocusable = false
            row.swatch.showColour(skus[i].rgb)
            row.title.text = skus[i].colour
            row.subtitle.text = skus[i].series
            row.trailing.text = skus[i].sku
            return row.root
        }
    }
    MaterialAlertDialogBuilder(this)
        .setTitle("Anycubic SKU")
        .setAdapter(adapter) { _, i -> picked(skus[i]) }
        .setNegativeButton("Cancel", null)
        .show()
}

private val PALETTE = listOf(
    0x000000, 0x5F6368, 0xB0B5BA, 0xFFFFFF, 0xF5F5DC, 0x8B5A2B,
    0xD32F2F, 0xFF7043, 0xFF9800, 0xFFD600, 0xC6E03A, 0x43A047,
    0x00695C, 0x26C6DA, 0x1E88E5, 0x1A3A8F, 0x7E57C2, 0xEC6FA9,
)

fun Context.pickColour(start: Int, picked: (Int) -> Unit) {
    val ui = DialogColourBinding.inflate(LayoutInflater.from(this))
    var rgb = start
    val sliders = ArrayList<Slider>()
    fun refresh() {
        ui.preview.showColour(rgb, 12)
        sliders.forEachIndexed { i, s -> s.value = (rgb shr (16 - 8 * i) and 0xFF).toFloat() }
    }
    lateinit var line: LinearLayout
    for ((i, c) in PALETTE.withIndex()) {
        if (i % 6 == 0) {
            line = LinearLayout(this)
            line.setPadding(0, dp(4), 0, dp(4))
            ui.palette.addView(line)
        }
        val dot = View(this).apply {
            showColour(c)
            contentDescription = "#%06X".format(c)
            setOnClickListener { rgb = c; refresh() }
        }
        line.addView(dot, LinearLayout.LayoutParams(dp(40), dp(40)))
        line.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
    }
    for ((i, name) in listOf("Red", "Green", "Blue").withIndex()) {
        val shift = 16 - 8 * i
        ui.sliders.addView(TextView(this, null, 0, R.style.Soft).apply { text = name })
        val slider = Slider(this).apply {
            valueFrom = 0f
            valueTo = 255f
            stepSize = 1f
            isTickVisible = false
            contentDescription = name
            addOnChangeListener { _, v, byUser ->
                if (byUser) {
                    rgb = rgb and (0xFF shl shift).inv() or (v.toInt() shl shift)
                    ui.preview.showColour(rgb, 12)
                }
            }
        }
        sliders += slider
        ui.sliders.addView(slider)
    }
    refresh()
    MaterialAlertDialogBuilder(this)
        .setTitle("Colour")
        .setView(ui.root)
        .setPositiveButton("Use colour") { _, _ -> picked(rgb) }
        .setNegativeButton("Cancel", null)
        .show()
}
