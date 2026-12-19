package de.edgework.sync

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One sent boulder, in the format Edgework reads (js/boardsync.js). */
data class Ascent(
    val src: String, val id: String, val date: String, val name: String, val grade: String?,
    val angle: Int?, val tries: Int?, val flash: Boolean, val mirror: Boolean
) {
    val key get() = "$src:$id"
    fun toJson(): JSONObject = JSONObject()
        .put("src", src).put("id", id).put("date", date).put("name", name)
        .put("grade", grade ?: JSONObject.NULL).put("angle", angle ?: JSONObject.NULL)
        .put("tries", tries ?: JSONObject.NULL).put("flash", flash).put("mirror", mirror)
}

class HttpException(val code: Int) : Exception("Serverfehler $code")
class AuthException(msg: String = "Anmeldung abgelaufen oder falsch. Bitte neu verbinden.") : Exception(msg)

object Http {
    /** Cookies are only needed for moonboard.com (its website login). */
    val cookies: CookieManager = CookieManager(null, CookiePolicy.ACCEPT_ALL).also { CookieHandler.setDefault(it) }

    fun request(url: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20000
            c.readTimeout = 90000
            c.instanceFollowRedirects = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code !in 200..399) throw HttpException(code)
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    fun form(vararg p: Pair<String, String>): String =
        p.joinToString("&") { URLEncoder.encode(it.first, "UTF-8") + "=" + URLEncoder.encode(it.second, "UTF-8") }
}

/** Tolerant reading of JSON fields that may be numbers, booleans or strings. */
fun JSONObject.intOrNull(k: String): Int? =
    if (!has(k) || isNull(k)) null else (opt(k) as? Number)?.let { Math.round(it.toDouble()).toInt() } ?: optString(k).toDoubleOrNull()?.let { Math.round(it).toInt() }

fun JSONObject.bool(k: String): Boolean = when (val v = opt(k)) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v == "true" || v == "1"
    else -> false
}

fun JSONObject.str(k: String): String? = if (!has(k) || isNull(k)) null else optString(k).takeIf { it.isNotBlank() && it != "null" }

/** An ISO time from a server (UTC) as a local date, YYYY-MM-DD. */
fun localDate(s: String): String = try {
    Instant.parse(s).atZone(ZoneId.systemDefault()).toLocalDate().toString()
} catch (e: Exception) {
    try { OffsetDateTime.parse(s).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate().toString() } catch (e2: Exception) { s.take(10) }
}

/** Settings and sign-ins. Secrets (tokens, the Moonboard password) are encrypted with a key in the Android Keystore. */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("sync", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return g.generateKey()
    }

    fun get(k: String): String? = prefs.getString(k, null)
    fun put(k: String, v: String?) { prefs.edit().apply { if (v == null) remove(k) else putString(k, v) }.apply() }

    fun putSecret(k: String, v: String?) {
        if (v == null) { put("s_$k", null); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        put("s_$k", Base64.encodeToString(c.iv + c.doFinal(v.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
    }

    fun secret(k: String): String? = try {
        get("s_$k")?.let {
            val all = Base64.decode(it, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
            String(c.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
        }
    } catch (e: Exception) { null }

    fun sent(): Set<String> = prefs.getStringSet("sent", emptySet())?.toSet() ?: emptySet()
    fun markSent(keys: Collection<String>) { prefs.edit().putStringSet("sent", HashSet(sent() + keys)).apply() }
    fun clearSent() { prefs.edit().remove("sent").apply() }

    companion object { private const val ALIAS = "edgework-sync" }
}

/** Hands the JSON file to the app it is shared with (Edgework), read-only, without extra libraries. */
class ShareProvider : ContentProvider() {
    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        val f = File(File(context!!.cacheDir, "share"), name)
        if (!f.exists() || f.name != name) throw FileNotFoundException()
        return f
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/json"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
