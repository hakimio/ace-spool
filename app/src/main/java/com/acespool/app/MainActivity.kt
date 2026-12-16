package com.acespool.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.ViewModelProvider
import com.acespool.app.databinding.ActivityMainBinding
import com.acespool.app.databinding.DialogAccountBinding
import com.acespool.app.databinding.DialogWriteBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.io.IOException

class MainActivity : AppCompatActivity() {
    private val model by lazy { ViewModelProvider(this)[AppModel::class.java] }
    private lateinit var ui: ActivityMainBinding
    private lateinit var scanPanel: ScanPanel
    private lateinit var writePanel: WritePanel
    private lateinit var libraryPanel: LibraryPanel
    private var nfc: NfcAdapter? = null
    private var resumed = false
    private var writeDialog: AlertDialog? = null
    private var writeUi: DialogWriteBinding? = null

    private val nfcSwitched = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateNfc()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        fitToWindow()
        nfc = NfcAdapter.getDefaultAdapter(this)

        writePanel = WritePanel(ui.write, model.store, ::startWriting)
        libraryPanel = LibraryPanel(ui.library, model, ::say, ::openForm, ::showAccount)
        scanPanel = ScanPanel(ui.scan, model, ::say, { tag, what -> openForm(tag, what.material, what.name, null) }, { libraryPanel.open(it) })
        model.onSpoolsChanged = ::refreshSpools

        ui.nav.setOnItemSelectedListener { showTab(it.itemId); true }
        ui.toolbar.setOnMenuItemClickListener { showAccount(); true }
        ui.nfcButton.setOnClickListener { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        val tab = savedInstanceState?.getInt(TAB) ?: R.id.nav_scan
        ui.nav.selectedItemId = tab
        showTab(tab)

        // A write that was waiting for a tag carries on after the activity is recreated.
        (model.mode as? TagMode.Write)?.let { startWriting(it.data, it.spoolId) } ?: run { model.mode = TagMode.Read }
        model.sync(ifStale = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(TAB, ui.nav.selectedItemId)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this, nfcSwitched, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onStop() {
        unregisterReceiver(nfcSwitched)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateNfc()
    }

    override fun onPause() {
        resumed = false
        nfc?.disableReaderMode(this)
        super.onPause()
    }

    override fun onDestroy() {
        writeDialog?.dismiss()
        model.onSpoolsChanged = {}
        super.onDestroy()
    }

    private fun fitToWindow() {
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            ui.toolbar.updatePadding(top = bars.top)
            ui.nav.shown(keyboard == 0) // leaves more room for the form while typing
            ui.root.updatePadding(left = bars.left, right = bars.right, bottom = keyboard)
            insets
        }
        // On tablets and unfolded phones, keep lines at a readable width.
        ui.panels.addOnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val side = maxOf(0, (right - left - dp(720)) / 2)
            if (v.paddingLeft != side) v.post { v.updatePadding(left = side, right = side) }
        }
    }

    private fun showTab(id: Int) {
        ui.root.hideKeyboard()
        ui.scan.root.shown(id == R.id.nav_scan)
        ui.write.root.shown(id == R.id.nav_write)
        ui.library.root.shown(id == R.id.nav_library)
        ui.toolbar.title = when (id) {
            R.id.nav_write -> "Write tag"
            R.id.nav_library -> "Filaments"
            else -> "Scan tag"
        }
    }

    private fun refreshSpools() {
        scanPanel.refresh()
        writePanel.refreshPresets()
        libraryPanel.refresh()
    }

    private fun openForm(tag: TagData, material: String, colourName: String, spool: Spool?) {
        writePanel.fill(tag, material, colourName, spool)
        ui.nav.selectedItemId = R.id.nav_write
    }

    private fun say(message: String) {
        Snackbar.make(ui.panels, message, Snackbar.LENGTH_LONG).setTextMaxLines(6).show()
    }

    // NFC

    private fun updateNfc() {
        val adapter = nfc
        ui.nfcBanner.shown(adapter?.isEnabled != true)
        ui.nfcText.text = if (adapter == null) "This phone has no NFC, so tags can't be read or written."
        else "NFC is off. Turn it on to read and write tags."
        ui.nfcButton.shown(adapter != null)
        if (adapter == null || !resumed) return
        if (adapter.isEnabled) {
            val options = Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000) }
            adapter.enableReaderMode(
                this, ::onTag, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, options,
            )
        }
    }

    /** Runs on an NFC thread. */
    private fun onTag(tag: Tag) {
        when (val mode = model.mode) {
            TagMode.Ignore -> Unit
            TagMode.Read -> {
                val scan = try {
                    NfcTagPort(tag).use { TagIo.scan(it) }
                } catch (_: IOException) {
                    null
                }
                model.catalog // loads here rather than on the main thread, which needs it to name the filament
                runOnUiThread {
                    if (isDestroyed || model.mode != TagMode.Read) return@runOnUiThread
                    ui.nav.selectedItemId = R.id.nav_scan
                    if (scan == null) return@runOnUiThread say("Couldn't read the tag. Hold it still and try again.")
                    buzz()
                    // A brush past the same tag must not replace a better read of it.
                    scanPanel.show(model.scan?.takeIf(scan::isPartOf) ?: scan)
                }
            }
            is TagMode.Write -> {
                model.mode = TagMode.Ignore
                runOnUiThread { showWriteState("Writing…", "Keep the phone on the tag.", R.drawable.ic_scan, R.color.primary) }
                val lost = WriteResult.Failure("Lost the tag", "Hold the phone still on the tag and try again.")
                val result = try {
                    NfcTagPort(tag).use { TagIo.write(it, mode.data) }
                } catch (_: IOException) {
                    lost
                }
                runOnUiThread { showWriteResult(mode, result) }
            }
        }
    }

    private fun buzz() {
        ui.root.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS,
        )
    }

    // Writing

    private fun startWriting(data: TagData, spoolId: String?) {
        if (nfc?.isEnabled != true) return say("Turn on NFC first.")
        writeDialog?.dismiss()
        val view = DialogWriteBinding.inflate(LayoutInflater.from(this))
        writeUi = view
        writeDialog = MaterialAlertDialogBuilder(this)
            .setView(view.root)
            .setPositiveButton(" ", null)
            .setNegativeButton("Cancel", null)
            .setCancelable(false)
            .setOnDismissListener { if (!isChangingConfigurations) model.mode = TagMode.Read }
            .show()
        arm(TagMode.Write(data, spoolId))
    }

    private fun arm(mode: TagMode.Write) {
        showWriteState(
            "Hold a blank tag to your phone",
            "${mode.data.brand} ${mode.data.type} ${mode.data.hex}\nIts current contents are replaced.",
            R.drawable.ic_scan, R.color.primary,
        )
        button(AlertDialog.BUTTON_NEGATIVE, "Cancel") { writeDialog?.dismiss() }
        button(AlertDialog.BUTTON_POSITIVE, null) {}
        model.mode = mode
    }

    private fun showWriteState(title: String, detail: String, icon: Int, tint: Int) {
        val view = writeUi ?: return
        view.title.text = title
        view.detail.text = detail
        view.icon.setImageResource(icon)
        view.icon.setColorFilter(getColor(tint))
    }

    private fun button(which: Int, label: String?, action: () -> Unit) {
        writeDialog?.getButton(which)?.apply {
            shown(label != null)
            text = label
            setOnClickListener { action() }
        }
    }

    private fun showWriteResult(mode: TagMode.Write, result: WriteResult) {
        if (result is WriteResult.Success) {
            val uid = result.uid.toHex("")
            if (mode.spoolId != null) {
                model.store.amend(mode.spoolId) { it.copy(tag = mode.data, hasDetails = true) }
                model.store.linkTag(mode.spoolId, uid)
            } else {
                // The tag now describes something else than the spool it used to be on.
                model.store.byTag(uid)?.let { model.store.put(it.copy(tagIds = it.tagIds - uid)) }
            }
            model.sync()
        }
        if (isDestroyed) return
        refreshSpools()
        if (writeDialog?.isShowing != true) {
            return say(if (result is WriteResult.Failure) "${result.title}. ${result.detail}" else "Tag written and verified")
        }
        buzz()
        button(AlertDialog.BUTTON_NEGATIVE, "Close") { writeDialog?.dismiss() }
        when (result) {
            is WriteResult.Success -> {
                showWriteState(
                    "Tag written and verified",
                    "Every page was read back and matches. Stick it on the spool and load it into the ACE.",
                    R.drawable.ic_done, R.color.ok,
                )
                // For marking both sides of a spool.
                button(AlertDialog.BUTTON_POSITIVE, "Write another") { arm(mode) }
            }
            is WriteResult.Failure -> {
                showWriteState(result.title, result.detail, R.drawable.ic_error, R.color.bad)
                button(AlertDialog.BUTTON_POSITIVE, "Try again") { arm(mode) }
            }
        }
    }

    // Account

    private fun showAccount() {
        val view = DialogAccountBinding.inflate(LayoutInflater.from(this))
        val connected = model.apiKey != null
        view.intro.text = if (connected) {
            listOfNotNull("Connected to 3dfilamentprofiles.com.", model.quota).joinToString("\n")
        } else {
            "Optional. With an API key from a 3dfilamentprofiles.com paid plan you can search their catalogue and keep " +
                "your spools in your account. Without one, everything stays on this phone."
        }
        view.keyBox.hint = if (connected) "Replace API key" else "API key"
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("3D Filament Profiles")
            .setView(view.root)
            .setPositiveButton("Connect", null)
            .setNegativeButton("Close", null)
            .apply { if (connected) setNeutralButton("Disconnect") { _, _ -> disconnect() } }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val key = view.key.text.toString().trim()
            if (!key.startsWith("3dfp_") || key.any { it !in '!'..'~' }) {
                view.keyBox.error = "An API key starts with 3dfp_"
                return@setOnClickListener
            }
            model.saveKey(key)
            dialog.dismiss()
            libraryPanel.refresh()
            libraryPanel.sync()
        }
    }

    private fun disconnect() {
        model.saveKey(null)
        refreshSpools()
        say("Disconnected. Your spools stay on this phone.")
    }

    private companion object {
        const val TAB = "tab"
    }
}
