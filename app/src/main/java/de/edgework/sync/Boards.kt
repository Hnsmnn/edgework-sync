package de.edgework.sync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A board app whose logbook can be read. The interfaces are unofficial (as used by the open-source BoardLib). */
interface Board {
    val id: String
    val title: String
    val userLabel: String
    val note: String
    fun connect(store: Store, user: String, pass: String)
    fun fetch(store: Store, ctx: Context): List<Ascent>
    fun disconnect(store: Store) { store.put("${id}_user", null) }
    fun connected(store: Store) = store.get("${id}_user") != null
}

val BOARDS: List<Board> = listOf(Kilter, Tension, Moon)

/** Kilter: the app that replaced the Aurora one in March 2026. Sign-in through Keycloak; only a refresh token is kept. */
object Kilter : Board {
    override val id = "kilter"
    override val title = "Kilterboard"
    override val userLabel = "E-Mail des Kilter-Kontos"
    override val note = "Neue Kilter-App: Logs ab Ende März 2026."
    private const val TOKEN = "https://idp.kiltergrips.com/realms/kilter/protocol/openid-connect/token"
    private const val HOST = "https://portal.kiltergrips.com"
    private val formHeaders = mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json")

    override fun connect(store: Store, user: String, pass: String) {
        val r = try {
            JSONObject(Http.request(TOKEN, "POST", Http.form("grant_type" to "password", "client_id" to "kilter", "scope" to "openid offline_access", "username" to user, "password" to pass), formHeaders))
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) throw AuthException("E-Mail oder Passwort falsch. Die Kilter-App meldet sich mit der E-Mail an, nicht mit dem alten Benutzernamen.") else throw e
        }
        store.putSecret("kilter_refresh", r.getString("refresh_token"))
        store.put("kilter_user", user)
    }

    override fun disconnect(store: Store) { super.disconnect(store); store.putSecret("kilter_refresh", null) }

    override fun fetch(store: Store, ctx: Context): List<Ascent> {
        val refresh = store.secret("kilter_refresh") ?: throw AuthException()
        val r = try {
            JSONObject(Http.request(TOKEN, "POST", Http.form("grant_type" to "refresh_token", "client_id" to "kilter", "refresh_token" to refresh), formHeaders))
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) throw AuthException() else throw e
        }
        r.str("refresh_token")?.let { store.putSecret("kilter_refresh", it) }
        val access = r.getString("access_token")

        val grades = HashMap<Int, String>()
        val ga = JSONArray(Http.request("$HOST/api/grades", headers = mapOf("Accept" to "application/json")))
        for (i in 0 until ga.length()) {
            val g = ga.getJSONObject(i)
            val id = g.intOrNull("difficultyGradeId") ?: continue
            (g.str("fontScale") ?: g.str("boulderDifficulty"))?.let { grades[id] = it }
        }
        val logs = JSONArray(Http.request("$HOST/api/logs", headers = mapOf("Authorization" to "Bearer $access", "Accept" to "application/json")))
        val items = (0 until logs.length()).map { logs.getJSONObject(it) }.sortedBy { it.optString("createdAt") }

        /* Tries without a top count towards the next top of the same climb, angle and day. */
        val tried = HashMap<String, Int>()
        val out = ArrayList<Ascent>()
        for (l in items) {
            val date = localDate(l.optString("createdAt"))
            val angle = l.intOrNull("angle")
            val k = "${l.optString("climbUuid")}|$angle|$date"
            val attempts = maxOf(l.intOrNull("attempts") ?: 1, 1)
            if (!(l.bool("topped") || l.bool("flashed"))) { tried[k] = (tried[k] ?: 0) + attempts; continue }
            val tries = attempts + (tried.remove(k) ?: 0)
            val rating = l.optJSONObject("climbRating")
            val gid = rating?.takeIf { it.intOrNull("angle") == angle }?.intOrNull("difficultyGradeId") ?: l.intOrNull("currentDifficultyId")
            out += Ascent("kilter", l.str("logUuid") ?: k, date, l.str("climbName") ?: "Kilter-Boulder", gid?.let { grades[it] }, angle, tries, tries == 1, false)
        }
        return out
    }
}

/** Tension Board 1 and 2: Aurora Climbing app, sync interface with a session token. */
object Tension : Board {
    override val id = "tension"
    override val title = "Tensionboard"
    override val userLabel = "Benutzername der Tension-App"
    override val note = "Beim ersten Holen werden einmalig die Namen aller Probleme geladen, das dauert etwas."
    private const val HOST = "https://tensionboardapp2.com"
    private const val UA = "Kilter%20Board/202 CFNetwork/1568.100.1 Darwin/24.0.0"
    private const val BASE = "1970-01-01 00:00:00.000000"

    override fun connect(store: Store, user: String, pass: String) {
        val body = JSONObject().put("username", user).put("password", pass).put("tou", "accepted").put("pp", "accepted").put("ua", "app").toString()
        val r = try {
            JSONObject(Http.request("$HOST/sessions", "POST", body, mapOf("Accept" to "application/json", "Content-Type" to "application/json", "User-Agent" to UA)))
        } catch (e: HttpException) {
            if (e.code == 422 || e.code == 401) throw AuthException("Benutzername oder Passwort falsch.") else throw e
        }
        store.putSecret("tension_token", r.getJSONObject("session").getString("token"))
        store.put("tension_user", user)
    }

    override fun disconnect(store: Store) { super.disconnect(store); store.putSecret("tension_token", null) }

    /** Pages through /sync until it is complete; returns the last sync dates. */
    private fun sync(token: String, tables: Map<String, String>, onPage: (JSONObject) -> Unit): Map<String, String> {
        val dates = LinkedHashMap(tables)
        var pages = 0
        while (pages < 400) {
            val body = dates.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
            val j = try {
                JSONObject(Http.request("$HOST/sync", "POST", body, mapOf("Accept" to "application/json", "Content-Type" to "application/x-www-form-urlencoded", "User-Agent" to UA, "Cookie" to "token=$token")))
            } catch (e: HttpException) {
                if (e.code == 401 || e.code == 403) throw AuthException() else throw e
            }
            onPage(j)
            if (j.bool("_complete")) break
            var changed = false
            for (list in listOf("user_syncs", "shared_syncs")) {
                val a = j.optJSONArray(list) ?: continue
                for (i in 0 until a.length()) {
                    val s = a.getJSONObject(i)
                    val t = s.optString("table_name")
                    val d = s.str("last_synchronized_at") ?: continue
                    if (dates.containsKey(t) && dates[t] != d) { dates[t] = d; changed = true }
                }
            }
            if (!changed) break
            pages++
        }
        return dates
    }

    override fun fetch(store: Store, ctx: Context): List<Ascent> {
        val token = store.secret("tension_token") ?: throw AuthException()
        val grades = HashMap<Int, String>()
        sync(token, mapOf("difficulty_grades" to BASE)) { j ->
            j.optJSONArray("difficulty_grades")?.let { a -> for (i in 0 until a.length()) { val g = a.getJSONObject(i); val d = g.intOrNull("difficulty") ?: continue; g.str("boulder_name")?.let { grades[d] = it } } }
        }
        val raw = ArrayList<JSONObject>()
        sync(token, mapOf("ascents" to BASE)) { j -> j.optJSONArray("ascents")?.let { a -> for (i in 0 until a.length()) raw += a.getJSONObject(i) } }

        /* Problem names: kept in a file and only brought up to date when a name is missing. */
        val cacheFile = File(ctx.filesDir, "tension_climbs.json")
        val cache = try { JSONObject(cacheFile.readText()) } catch (e: Exception) { JSONObject().put("date", BASE).put("names", JSONObject()) }
        val names = cache.getJSONObject("names")
        if (raw.any { !names.has(it.optString("climb_uuid")) }) {
            val d = sync(token, mapOf("climbs" to cache.optString("date", BASE))) { j ->
                j.optJSONArray("climbs")?.let { a -> for (i in 0 until a.length()) { val c = a.getJSONObject(i); c.str("uuid")?.let { u -> names.put(u, c.optString("name")) } } }
            }
            cache.put("date", d["climbs"] ?: BASE)
            cacheFile.writeText(cache.toString())
        }

        return raw.filter { !it.has("is_listed") || it.bool("is_listed") }.map { a ->
            val tries = a.intOrNull("attempt_id")?.takeIf { it > 0 } ?: a.intOrNull("bid_count")?.takeIf { it > 0 }
            Ascent(
                "tension", a.str("uuid") ?: "${a.optString("climb_uuid")}|${a.optString("climbed_at")}", a.optString("climbed_at").take(10),
                names.optString(a.optString("climb_uuid")).ifBlank { "Tension-Boulder" }, a.intOrNull("difficulty")?.let { grades[it] },
                a.intOrNull("angle"), tries, tries == 1, a.bool("is_mirror")
            )
        }
    }
}

/** Moonboard: the logbook on moonboard.com (website sign-in). Needs the password each time, kept encrypted. */
object Moon : Board {
    override val id = "moon"
    override val title = "Moonboard"
    override val userLabel = "Benutzername von moonboard.com"
    override val note = "Liest das Logbuch auf moonboard.com: alle Problems, die du als geschafft eingetragen hast."
    private const val HOST = "https://moonboard.com"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36"
    /** Board setups (2016, 2017, 2019, 2020, 2024) and their angle ids. */
    private val SETUPS = linkedMapOf(
        1 to mapOf(3 to 40), 15 to mapOf(2 to 25, 1 to 40), 17 to mapOf(2 to 25, 1 to 40),
        19 to mapOf(1 to 40), 21 to mapOf(2 to 25, 3 to 40)
    )
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    private fun hidden(html: String, name: String): String {
        val tag = Regex("<input[^>]*name=\"" + Regex.escape(name) + "\"[^>]*>").find(html)?.value ?: return ""
        return Regex("value=\"([^\"]*)\"").find(tag)?.groupValues?.get(1) ?: ""
    }

    private fun login(user: String, pass: String) {
        Http.cookies.cookieStore.removeAll()
        val page = Http.request("$HOST/account/login", headers = mapOf("User-Agent" to UA))
        val form = page.substringAfter("id=\"frmLogin\"", "")
        if (form.isEmpty()) throw Exception("Die Anmeldeseite von moonboard.com hat sich geändert.")
        val res = Http.request(
            "$HOST/Account/login", "POST",
            Http.form("Login.Username" to user, "Login.Password" to pass, "__RequestVerificationToken" to hidden(form, "__RequestVerificationToken"), "form_key" to hidden(form, "form_key")),
            mapOf("User-Agent" to UA, "Referer" to "$HOST/account/login", "Content-Type" to "application/x-www-form-urlencoded")
        )
        if (res.contains("id=\"frmLogin\"")) throw AuthException("Benutzername oder Passwort falsch.")
    }

    override fun connect(store: Store, user: String, pass: String) {
        login(user, pass)
        store.put("moon_user", user)
        store.putSecret("moon_pass", pass)
    }

    override fun disconnect(store: Store) { super.disconnect(store); store.putSecret("moon_pass", null) }

    private fun pages(url: String, setup: Int, size: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        while (page < 200) {
            val j = JSONObject(Http.request(
                url, "POST",
                Http.form("sort" to "", "page" to page.toString(), "pageSize" to size.toString(), "group" to "", "filter" to "setupId~eq~'$setup'"),
                mapOf("User-Agent" to UA, "X-Requested-With" to "XMLHttpRequest", "Content-Type" to "application/x-www-form-urlencoded")
            ))
            val d = j.optJSONArray("Data") ?: break
            for (i in 0 until d.length()) out += d.getJSONObject(i)
            if (j.optInt("Total") <= size * page) break
            page++
        }
        return out
    }

    override fun fetch(store: Store, ctx: Context): List<Ascent> {
        login(store.get("moon_user") ?: throw AuthException(), store.secret("moon_pass") ?: throw AuthException())
        val out = ArrayList<Ascent>()
        for ((setup, angles) in SETUPS) {
            for (day in pages("$HOST/Logbook/GetLogbook", setup, 40)) {
                val dayId = day.str("Id") ?: continue
                for (x in pages("$HOST/Logbook/GetLogbookEntries/$dayId", setup, 30)) {
                    val p = x.optJSONObject("Problem") ?: continue
                    val tries = when (x.optString("NumberOfTries")) { "Flashed" -> 1; "2nd try" -> 2; "3rd try" -> 3; "Project" -> -1; else -> null }
                    if (tries == -1) continue
                    val date = try { LocalDate.parse(x.optString("DateClimbedAsString").trim(), DATE).toString() } catch (e: Exception) { continue }
                    val angle = p.optJSONObject("MoonBoardConfiguration")?.intOrNull("Id")?.let { angles[it] }
                    val name = p.str("Name") ?: "Moonboard-Problem"
                    out += Ascent("moon", x.str("Id") ?: "$name|$date|$setup", date, name, p.str("UserGrade") ?: p.str("Grade"), angle, tries, tries == 1, false)
                }
            }
        }
        return out
    }
}
