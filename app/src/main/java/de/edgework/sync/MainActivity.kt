package de.edgework.sync

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.UnknownHostException
import java.time.LocalDate

/** One screen: connect board apps, fetch new boulders, send them to Edgework through the share menu. */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var root: LinearLayout
    private var pending: List<Ascent> = emptyList()
    private var busy: String? = null
    private var status = ""
    private var resend = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        val scroll = ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(BG) }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(32)) }
        scroll.addView(root)
        setContentView(scroll)
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 15f, bold: Boolean = false, muted: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(if (muted) MUTED else INK)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(s: String, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        isEnabled = enabled
        setTextColor(if (primary) Color.WHITE else ACCENT)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            if (primary) setColor(if (enabled) ACCENT else MUTED) else { setColor(Color.WHITE); setStroke(dp(1), ACCENT) }
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(16))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.WHITE) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        views.forEach { addView(it) }
    }

    private fun field(hint: String, password: Boolean) = EditText(this).apply {
        this.hint = hint
        isSingleLine = true
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    }

    private fun render() {
        root.removeAllViews()
        root.addView(text("Holt deine geschafften Boulder aus den Board-Apps und schickt sie an Edgework. Dort landen sie als Board-Ascents; Doppelte werden übersprungen.", 14f, muted = true))
        BOARDS.forEach { root.addView(boardCard(it)) }
        root.addView(syncCard())
        root.addView(text("Anmeldungen bleiben verschlüsselt auf diesem Handy und gehen nur an Kilter, Tension bzw. Moonboard. Die Verbindung nutzt inoffizielle Schnittstellen und kann nach Updates der Board-Apps ausfallen.", 12f, muted = true).apply { setPadding(0, dp(16), 0, 0) })
    }

    private fun boardCard(b: Board): View {
        if (b.connected(store)) {
            return card(
                text(b.title, 18f, bold = true),
                text("Verbunden als ${store.get("${b.id}_user")}", 14f, muted = true),
                button("Trennen", primary = false, enabled = busy == null) { b.disconnect(store); render() }
            )
        }
        val user = field(b.userLabel, false)
        val pass = field("Passwort", true)
        return card(
            text(b.title, 18f, bold = true), text(b.note, 13f, muted = true), user, pass,
            button(if (busy == b.id) "Verbinde …" else "Verbinden", enabled = busy == null) {
                val u = user.text.toString().trim()
                val p = pass.text.toString()
                if (u.isEmpty() || p.isEmpty()) { toast("Bitte beides eintragen."); return@button }
                busy = b.id; render()
                Thread {
                    val err = try { b.connect(store, u, p); null } catch (e: Exception) { errText(e) }
                    runOnUiThread { busy = null; render(); toast(err ?: "${b.title} verbunden") }
                }.start()
            }
        )
    }

    private fun syncCard(): View {
        val any = BOARDS.any { it.connected(store) }
        val c = card(text("Neue Boulder", 18f, bold = true))
        if (!any) { c.addView(text("Verbinde zuerst mindestens eine Board-App.", 14f, muted = true)); return c }
        c.addView(CheckBox(this).apply {
            text = "Schon gesendete erneut senden"
            isChecked = resend
            setOnCheckedChangeListener { _, v -> resend = v }
        })
        c.addView(button(if (busy == "fetch") "Hole Boulder …" else "Neue Boulder holen", enabled = busy == null) { fetchAll() })
        if (status.isNotEmpty()) c.addView(text(status, 14f))
        if (pending.isNotEmpty()) {
            pending.take(40).forEach { a ->
                val d = try { LocalDate.parse(a.date).let { "${it.dayOfMonth}.${it.monthValue}." } } catch (e: Exception) { a.date }
                c.addView(text(listOfNotNull(d, BOARD_NAME[a.src], a.name, a.grade, a.angle?.let { "$it°" }, if (a.flash) "Flash" else a.tries?.let { "$it Versuche" }).joinToString(" · "), 13f, muted = true))
            }
            if (pending.size > 40) c.addView(text("… und ${pending.size - 40} weitere", 13f, muted = true))
            c.addView(button("${pending.size} an Edgework senden") { send() })
            c.addView(button("Als Text kopieren", primary = false) { copy() })
        }
        return c
    }

    private fun fetchAll() {
        busy = "fetch"; status = ""; pending = emptyList(); render()
        val again = resend
        Thread {
            val all = ArrayList<Ascent>()
            val lines = ArrayList<String>()
            val sent = store.sent()
            for (b in BOARDS.filter { it.connected(store) }) {
                try {
                    val list = b.fetch(store, applicationContext)
                    val fresh = if (again) list else list.filter { it.key !in sent }
                    all += fresh
                    lines += "${b.title}: ${fresh.size} neu, ${list.size} insgesamt"
                } catch (e: Exception) {
                    lines += "${b.title}: ${errText(e)}"
                }
            }
            runOnUiThread {
                busy = null
                pending = all.sortedByDescending { it.date }
                status = lines.joinToString("\n")
                render()
            }
        }.start()
    }

    private fun payload(list: List<Ascent>): String =
        JSONObject().put("app", "edgework-sync").put("v", 1).put("ascents", JSONArray().apply { list.forEach { put(it.toJson()) } }).toString()

    private fun send() {
        val dir = File(cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "edgework-boulder.json")
        f.writeText(payload(pending))
        val uri = Uri.parse("content://de.edgework.sync.share/${f.name}")
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "An Edgework senden"))
        done()
    }

    private fun copy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Edgework", payload(pending)))
        toast("Kopiert. In Edgework: Einstellungen → Sicherung → Als Text einfügen.")
        done()
    }

    private fun done() {
        store.markSent(pending.map { it.key })
        status = "${pending.size} gesendet. Falls etwas nicht ankam: „Schon gesendete erneut senden“ anhaken und neu holen."
        pending = emptyList()
        render()
    }

    private fun errText(e: Exception): String = when (e) {
        is AuthException -> e.message ?: "Anmeldung fehlgeschlagen"
        is UnknownHostException -> "Keine Internetverbindung"
        is HttpException -> "Server antwortet nicht wie erwartet (${e.code}). Die Schnittstelle hat sich vielleicht geändert."
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        private val BG = Color.parseColor("#EDF1F0")
        private val INK = Color.parseColor("#17252A")
        private val MUTED = Color.parseColor("#5B6B70")
        private val ACCENT = Color.parseColor("#0E767C")
        private val BOARD_NAME = mapOf("kilter" to "Kilter", "tension" to "Tension", "moon" to "Moon")
    }
}
