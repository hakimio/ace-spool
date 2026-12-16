package com.acespool.app

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What happens with the next tag. */
sealed class TagMode {
    data object Read : TagMode()

    /** [spoolId] is the spool the written tag will be linked to. */
    class Write(val data: TagData, val spoolId: String?) : TagMode()

    /** A write result is on screen; tags are left alone until it is dismissed. */
    data object Ignore : TagMode()
}

/** State and background work that outlive the activity. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    val store = SpoolStore(File(app.filesDir, "spools.json"))
    val catalog: List<Filament> by lazy { app.assets.open("catalog.tsv").bufferedReader().use(Catalog::load) }

    @Volatile var mode: TagMode = TagMode.Read
    var scan: TagScan? = null

    /** Called on the main thread when spools changed in the background. */
    var onSpoolsChanged: () -> Unit = {}

    var apiKey: String? = KeyVault.open(prefs.getString(KEY, null))
        private set

    val quota: String? get() = prefs.getString(QUOTA, null)

    val api: ProfilesApi?
        get() = apiKey?.let { key ->
            ProfilesApi(key, BuildConfig.API_BASE) { left, limit ->
                prefs.edit { putString(QUOTA, "$left of $limit requests left this month") }
            }
        }

    fun saveKey(key: String?) {
        prefs.edit {
            if (key == null) remove(KEY) else putString(KEY, KeyVault.seal(key))
            remove(QUOTA)
            remove(LAST_SYNC)
        }
        apiKey = key
        store.syncedUntil = null // the next sync may be with another account, so start over
    }

    /** Runs [work] off the main thread and hands the outcome back on it. */
    fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        io.execute {
            val result = try {
                Result.success(work())
            } catch (e: IOException) {
                Result.failure(e)
            }
            main.post { done(result) }
        }
    }

    /** Syncs with the account, if there is one. The server asks apps to poll at most hourly, hence [ifStale]. */
    fun sync(ifStale: Boolean = false, done: (Result<List<String>>) -> Unit = {}) {
        val api = api ?: return
        val now = System.currentTimeMillis()
        if (ifStale && now - prefs.getLong(LAST_SYNC, 0) < 3_600_000) return
        // Changes to catalogue entries only show up in a full list, so fetch one every week.
        if (now - prefs.getLong(LAST_FULL, 0) > 7 * 86_400_000L) store.syncedUntil = null
        val full = store.syncedUntil == null
        background({ Sync.run(store, api) }) { result ->
            if (result.isSuccess) prefs.edit {
                putLong(LAST_SYNC, now)
                if (full) putLong(LAST_FULL, now)
            }
            onSpoolsChanged()
            done(result)
        }
    }

    override fun onCleared() = io.shutdown()

    private companion object {
        const val KEY = "apiKey"
        const val QUOTA = "quota"
        const val LAST_SYNC = "lastSync"
        const val LAST_FULL = "lastFullSync"
    }
}

/** Encrypts the API key with a key that never leaves this phone's keystore. */
private object KeyVault {
    private const val ALIAS = "api-key"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    fun seal(text: String): String {
        val c = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Null if there is nothing stored, or it came from another phone's backup and can't be read here. */
    fun open(sealed: String?): String? {
        if (sealed == null) return null
        return try {
            val bytes = Base64.decode(sealed, Base64.NO_WRAP)
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            c.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
