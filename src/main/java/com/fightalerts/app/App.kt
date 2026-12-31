package com.fightalerts.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.Coil
import coil.ImageLoader
import okhttp3.OkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

// ================================================================ data

val PROMOTIONS = listOf("UFC", "PFL", "BKFC", "ONE", "RAF")

data class Fighter(
    val name: String,
    val country: String = "",
    val flag: String = "",
    val record: String = "",
    val rank: String = "",
    val nickname: String = "",
    val photo: String = "",
    val url: String = "",
    val stats: List<Pair<String, String>> = emptyList(),
    val photoCredit: String = "",
)

/** Favourite/underdog for a bout. fav is "a", "b" or "" (unknown). */
data class Prediction(
    val fav: String,
    val pctA: Int,
    val pctB: Int,
    val oddsA: Double,
    val oddsB: Double,
    val tier: String,
    val why: String,
    val crowd: String,
    val source: String = "",
)

/** Result of a finished bout. winner is "a", "b" or "" (draw / no contest). */
data class FightResult(val winner: String, val method: String, val round: String, val time: String) {
    fun detail(): String = listOf(
        method,
        round.takeIf { it.isNotBlank() }?.let { "round $it" },
        time.takeIf { it.isNotBlank() },
    ).filterNotNull().filter { it.isNotBlank() }.joinToString(", ")
}

data class Bout(
    val a: Fighter,
    val b: Fighter,
    val section: String,
    val weight: String,
    val title: Boolean,
    val pred: Prediction? = null,
    val result: FightResult? = null,
) {
    /** (isFavourite, win %) for fighter a (isA = true) or b, or null when there's no prediction. */
    fun odds(isA: Boolean): Pair<Boolean, Int>? {
        val p = pred ?: return null
        if (p.fav.isBlank()) return null
        return ((p.fav == "a") == isA) to (if (isA) p.pctA else p.pctB)
    }
}

fun parsePrediction(o: JSONObject?): Prediction? {
    if (o == null) return null
    return Prediction(
        fav = if (o.isNull("fav")) "" else o.optString("fav"),
        pctA = o.optInt("pctA", -1),
        pctB = o.optInt("pctB", -1),
        oddsA = o.optDouble("oddsA", 0.0),
        oddsB = o.optDouble("oddsB", 0.0),
        tier = o.optString("tier"),
        why = o.optString("why"),
        crowd = o.optString("crowd"),
        source = o.optString("source"),
    )
}

data class FightEvent(
    val id: String,
    val promotion: String,
    val title: String,
    val url: String,
    val start: Long,
    val prelims: Long?,
    val earlyPrelims: Long?,
    val bouts: List<Bout>,
    val timeEstimated: Boolean = false,
    val prelimsEstimated: Boolean = false,
    val earlyPrelimsEstimated: Boolean = false,
    val finished: Boolean = false,
) {
    val hasResults: Boolean get() = bouts.any { it.result != null }

    /** True once any bout in that card section has a result, i.e. the section has already started. */
    fun sectionStarted(label: String): Boolean =
        bouts.any { it.result != null && it.section.equals(label, ignoreCase = true) }

    /** Card sections with start times, earliest first: (label, time, isEstimate). */
    fun slots(): List<Triple<String, Long, Boolean>> = listOfNotNull(
        earlyPrelims?.let { Triple("Early prelims", it, earlyPrelimsEstimated) },
        prelims?.let { Triple("Prelims", it, prelimsEstimated) },
        Triple("Main card", start, timeEstimated),
    ).sortedBy { it.second }

    /** When the very first fight of the night starts. */
    val firstStart: Long get() = slots().first().second

    fun sectionTime(section: String): Pair<Long, Boolean>? =
        slots().firstOrNull { it.first.equals(section, ignoreCase = true) }?.let { it.second to it.third }
}

data class FightData(
    val generated: Long,
    val events: List<FightEvent>,
    val broken: Map<String, String>,
    val healthy: List<String>,
)

fun parseFighter(o: JSONObject?, fallbackName: String): Fighter {
    if (o == null) return Fighter(fallbackName)
    val stats = mutableListOf<Pair<String, String>>()
    val s = o.optJSONObject("stats")
    if (s != null) for (k in s.keys()) stats += k to s.optString(k)
    return Fighter(
        name = o.optString("name").ifBlank { fallbackName },
        country = o.optString("country"),
        flag = o.optString("flag"),
        record = o.optString("record"),
        rank = o.optString("rank"),
        nickname = o.optString("nickname"),
        photo = o.optString("photo"),
        url = o.optString("url"),
        stats = stats,
        photoCredit = o.optString("photoCredit"),
    )
}

fun parseData(json: String): FightData {
    val root = JSONObject(json)
    val events = mutableListOf<FightEvent>()
    val arr = root.getJSONArray("events")
    for (i in 0 until arr.length()) {
        val e = arr.getJSONObject(i)
        val bouts = mutableListOf<Bout>()
        val boutsArr = e.optJSONArray("bouts")
        if (boutsArr != null) {
            for (j in 0 until boutsArr.length()) {
                val b = boutsArr.getJSONObject(j)
                bouts += Bout(
                    a = parseFighter(b.optJSONObject("fa"), b.optString("a")),
                    b = parseFighter(b.optJSONObject("fb"), b.optString("b")),
                    section = b.optString("section"),
                    weight = b.optString("weight"),
                    title = b.optBoolean("title"),
                    pred = parsePrediction(b.optJSONObject("pred")),
                    result = b.optJSONObject("result")?.let { r ->
                        FightResult(r.optString("winner"), r.optString("method"), r.optString("round"), r.optString("time"))
                    },
                )
            }
        }
        events += FightEvent(
            id = e.getString("id"),
            promotion = e.getString("promotion"),
            title = e.getString("title"),
            url = e.optString("url"),
            start = e.getLong("startMs"),
            prelims = if (e.isNull("prelimsMs")) null else e.getLong("prelimsMs"),
            earlyPrelims = if (e.isNull("earlyPrelimsMs")) null else e.getLong("earlyPrelimsMs"),
            bouts = bouts,
            timeEstimated = e.optBoolean("timeEstimated", false),
            prelimsEstimated = e.optBoolean("prelimsEstimated", false),
            earlyPrelimsEstimated = e.optBoolean("earlyPrelimsEstimated", false),
            finished = e.optBoolean("finished", false),
        )
    }
    val broken = mutableMapOf<String, String>()
    val healthy = mutableListOf<String>()
    val health = root.optJSONObject("health")
    if (health != null) {
        for (key in health.keys()) {
            val h = health.getJSONObject(key)
            if (h.optBoolean("ok", true)) healthy += key else broken[key] = h.optString("message")
        }
    }
    return FightData(root.optLong("generatedMs"), events, broken, healthy)
}

object Repo {
    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "events.json")

    fun loadCached(ctx: Context): FightData? = try {
        val f = cacheFile(ctx)
        if (f.exists()) parseData(f.readText()) else null
    } catch (e: Exception) {
        null
    }

    fun fetch(ctx: Context): FightData {
        val url = URL(BuildConfig.DATA_URL + "?t=" + System.currentTimeMillis())
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        try {
            if (conn.responseCode != 200) throw Exception("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val data = parseData(text)
            cacheFile(ctx).writeText(text)
            return data
        } finally {
            conn.disconnect()
        }
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var promotions: Set<String>
        get() {
            val saved = sp.getStringSet("promotions", null)?.toSet() ?: return PROMOTIONS.toSet()
            val known = sp.getStringSet("knownPromotions", null)?.toSet() ?: setOf("UFC", "BKFC", "ONE", "RAF")
            return saved + (PROMOTIONS.toSet() - known)   // promotions added in an app update start switched on
        }
        set(v) = sp.edit().putStringSet("promotions", v).putStringSet("knownPromotions", PROMOTIONS.toSet()).apply()

    var followed: Set<String>
        get() = sp.getStringSet("followed", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("followed", v).apply()

    var scheduled: Set<String>
        get() = sp.getStringSet("scheduled", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("scheduled", v).apply()

    var leadMinutes: Int
        get() = sp.getInt("lead", 15)
        set(v) = sp.edit().putInt("lead", v).apply()

    /** The alert always fires before the first fight; this adds a second one for the main card. */
    var mainCardAlert: Boolean
        get() = sp.getBoolean("mainCardAlert", false)
        set(v) = sp.edit().putBoolean("mainCardAlert", v).apply()

    /** Off by default: results stay hidden until tapped, so there are no spoilers. */
    var showResults: Boolean
        get() = sp.getBoolean("showResults", false)
        set(v) = sp.edit().putBoolean("showResults", v).apply()

    var onlyFollowed: Boolean
        get() = sp.getBoolean("onlyFollowed", false)
        set(v) = sp.edit().putBoolean("onlyFollowed", v).apply()

    /** Cards whose alerts are switched off, by event id. */
    var muted: Set<String>
        get() = sp.getStringSet("muted", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("muted", v).apply()

    /** Hour (0-23) of the reminder on the day before a card, or -1 for none. */
    var dayBeforeHour: Int
        get() = sp.getInt("dayBeforeHour", 18)
        set(v) = sp.edit().putInt("dayBeforeHour", v).apply()

    var timeChangeAlerts: Boolean
        get() = sp.getBoolean("timeChangeAlerts", true)
        set(v) = sp.edit().putBoolean("timeChangeAlerts", v).apply()

    /** Widget background, including how see-through it is. */
    var widgetColor: Int
        get() = sp.getInt("widgetColor", 0xFF0C0C0C.toInt())
        set(v) = sp.edit().putInt("widgetColor", v).apply()

    /** "system", "day" or "night" */
    var theme: String
        get() = sp.getString("theme", "system") ?: "system"
        set(v) = sp.edit().putString("theme", v).apply()
}

fun mainBout(e: FightEvent): Bout? =
    e.bouts.firstOrNull { it.section.equals("Main Event", ignoreCase = true) } ?: e.bouts.firstOrNull()

// ================================================================ alarms & notifications

object Alarms {
    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    const val DAY_BEFORE = "Day before"

    /** That hour on the calendar day before the first fight, in the phone's time zone; null when switched off. */
    fun dayBeforeAt(e: FightEvent, hour: Int): Long? {
        if (hour !in 0..23) return null
        return Instant.ofEpochMilli(e.firstStart).atZone(ZoneId.systemDefault()).toLocalDate().minusDays(1)
            .atTime(LocalTime.of(hour, 0)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    @Synchronized
    fun scheduleAll(ctx: Context, data: FightData) {
        val prefs = Prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)

        // cancel everything we set last time
        for (code in prefs.scheduled) {
            val old = PendingIntent.getBroadcast(
                ctx, code.toInt(), Intent(ctx, AlarmReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
            )
            if (old != null) {
                am.cancel(old)
                old.cancel()
            }
        }

        val now = System.currentTimeMillis()
        val leadMin = prefs.leadMinutes
        val lead = leadMin * 60_000L
        val followed = prefs.followed
        val enabled = prefs.promotions
        val muted = prefs.muted
        val exact = canExact(ctx)
        val newCodes = mutableSetOf<String>()

        fun set(e: FightEvent, label: String, at: Long, title: String, body: String) {
            val code = (e.id + label).hashCode()
            val intent = Intent(ctx, AlarmReceiver::class.java)
                .putExtra("id", code)
                .putExtra("eventId", e.id)
                .putExtra("label", label)
                .putExtra("title", title)
                .putExtra("body", body)
            val pi = PendingIntent.getBroadcast(
                ctx, code, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            newCodes += code.toString()
        }

        for (e in data.events) {
            if (e.promotion !in enabled) continue
            if (e.id in muted) continue
            if (e.finished) continue   // never alert for an event that's already over
            val followedHere = e.bouts.flatMap { listOf(it.a.name, it.b.name) }.filter { it in followed }.distinct()
            if (prefs.onlyFollowed && followedHere.isEmpty()) continue

            // alert before the very first fight; optionally a second one for the main card
            val first = e.slots().first()
            val slots = mutableListOf(first.first to first.second)
            if (prefs.mainCardAlert && first.first != "Main card") slots += "Main card" to e.start

            for ((label, startTime) in slots) {
                val at = startTime - lead
                if (at <= now) continue
                if (e.sectionStarted(label)) continue   // results are in, so it has already started
                val title = if (leadMin == 0) "${e.promotion}: $label starting now"
                else "${e.promotion}: $label starts in $leadMin min"
                val body = buildString {
                    append(e.title)
                    mainBout(e)?.let { append("\n${it.a.name} vs ${it.b.name}") }
                    if (followedHere.isNotEmpty()) append("\n★ You follow: ${followedHere.joinToString()}")
                }
                set(e, label, at, title, body)
            }

            // the day before, at the hour picked in settings
            val dayBefore = dayBeforeAt(e, prefs.dayBeforeHour)
            if (dayBefore != null && dayBefore > now) {
                val body = buildString {
                    append(e.title)
                    e.slots().forEach { (label, time, est) ->
                        append("\n$label: ${fmtTime(time)}" + if (est) " (approx.)" else "")
                    }
                    if (followedHere.isNotEmpty()) append("\n★ You follow: ${followedHere.joinToString()}")
                }
                set(e, DAY_BEFORE, dayBefore, "${e.promotion} is on tomorrow", body)
            }
        }
        prefs.scheduled = newCodes
    }
}

/** Tells you when a card in the coming week moves by 10 minutes or more. */
object TimeChanges {
    data class Change(val event: FightEvent, val lines: List<String>)

    fun find(old: FightData?, new: FightData, now: Long): List<Change> {
        val before = old?.events.orEmpty().associateBy { it.id }
        return new.events.mapNotNull { e ->
            val was = before[e.id] ?: return@mapNotNull null
            if (e.finished || e.hasResults || now >= was.firstStart) return@mapNotNull null
            if (minOf(was.firstStart, e.firstStart) > now + 7 * 24 * 3_600_000L) return@mapNotNull null
            val old = was.slots().associate { it.first to it.second }
            val lines = e.slots().mapNotNull { (label, time, est) ->
                val then = old[label] ?: return@mapNotNull null
                if (kotlin.math.abs(time - then) < 10 * 60_000L) return@mapNotNull null
                "$label: now ${fmt(time)}${if (est) " (approx.)" else ""}, was ${if (sameDay(time, then)) fmtTime(then) else fmt(then)}"
            }
            if (lines.isEmpty()) null else Change(e, lines)
        }
    }

    private fun sameDay(a: Long, b: Long): Boolean {
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
        return day(a) == day(b)
    }

    fun alert(ctx: Context, old: FightData?, new: FightData) {
        val prefs = Prefs(ctx)
        if (!prefs.timeChangeAlerts) return
        for (ch in find(old, new, System.currentTimeMillis())) {
            val e = ch.event
            if (e.promotion !in prefs.promotions || e.id in prefs.muted) continue
            if (prefs.onlyFollowed && e.bouts.none { it.a.name in prefs.followed || it.b.name in prefs.followed }) continue
            Notify.show(ctx, (e.id + "moved").hashCode(), "${e.promotion}: start time changed", (listOf(e.title) + ch.lines).joinToString("\n"))
        }
    }
}

/** Downloads the latest fights, then updates everything that depends on them. */
object Sync {
    @Synchronized
    fun run(ctx: Context): FightData {
        val old = Repo.loadCached(ctx)
        val new = Repo.fetch(ctx)
        Alarms.scheduleAll(ctx, new)
        TimeChanges.alert(ctx, old, new)
        FightWidget.updateAll(ctx)
        return new
    }
}

object Notify {
    private const val CHANNEL = "fights"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Fight alerts", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun show(ctx: Context, id: Int, title: String, body: String) {
        ensureChannel(ctx)
        if (!hasPermission(ctx)) return
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_gloves)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (e: SecurityException) {
            // permission was revoked
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        // The alarm was set from older data. Check the latest data before alerting:
        // skip it if the event is over, that section already has results, or it really
        // started more than 10 minutes ago (the start time was wrong when the alarm was set).
        val eventId = intent.getStringExtra("eventId")
        val label = intent.getStringExtra("label")
        if (eventId != null && label != null) {
            val e = Repo.loadCached(ctx)?.events?.firstOrNull { it.id == eventId }
            if (e != null) {
                val started = e.sectionTime(label)?.first
                val now = System.currentTimeMillis()
                if (e.finished || e.sectionStarted(label) || (started != null && now > started + 10 * 60_000L)) return
            }
        }
        Notify.show(
            ctx,
            intent.getIntExtra("id", 0),
            intent.getStringExtra("title") ?: "Fight starting",
            intent.getStringExtra("body") ?: "",
        )
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        // after a restart, an app update, or a time zone / clock change
        if (intent.action in ACTIONS) {
            Repo.loadCached(ctx)?.let { Alarms.scheduleAll(ctx, it) }
            FightWidget.updateAll(ctx)
            RefreshWorker.enqueue(ctx)
        }
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED,
        )
    }
}

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Sync.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun enqueue(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}

// ================================================================ theme

val RED = Color(0xFFE53935)

data class Palette(
    val isDark: Boolean,
    val bg: Color,
    val card: Color,
    val cardBorder: Color,
    val sheet: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val divider: Color,
    val gold: Color,
    val green: Color,
    val accent: Color,   // red that reads well as small text
    val blue: Color,     // win-chance bar
    val track: Color,    // the quiet half of the bar, and behind photos
)

/** Night: true black for AMOLED screens. */
val NightPalette = Palette(
    isDark = true,
    bg = Color(0xFF000000),
    card = Color(0xFF17171B),
    cardBorder = Color(0xFF2A2A30),
    sheet = Color(0xFF111114),
    text = Color(0xFFFFFFFF),
    text2 = Color(0xFFC4C4CC),
    text3 = Color(0xFF9A9AA5),
    divider = Color(0xFF2A2A30),
    gold = Color(0xFFFFB300),
    green = Color(0xFF5CC466),
    accent = Color(0xFFFF5A55),
    blue = Color(0xFF6CB2FF),
    track = Color(0xFF3A3A43),
)

/** Day: white cards on a light grey page. */
val DayPalette = Palette(
    isDark = false,
    bg = Color(0xFFF3F3F6),
    card = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFDDDDE3),
    sheet = Color(0xFFFFFFFF),
    text = Color(0xFF111111),
    text2 = Color(0xFF44444D),
    text3 = Color(0xFF62626D),
    divider = Color(0xFFE5E5EA),
    gold = Color(0xFF8F5A0A),
    green = Color(0xFF2E7D32),
    accent = Color(0xFFC8201C),
    blue = Color(0xFF1565C0),
    track = Color(0xFFD5D5DC),
)

val LocalPalette = staticCompositionLocalOf { NightPalette }

// ================================================================ formatting helpers

private val TIME_FMT = DateTimeFormatter.ofPattern("EEE d MMM · h:mm a")

fun fmt(ms: Long): String = TIME_FMT.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

private val CLOCK_FMT = DateTimeFormatter.ofPattern("h:mm a")

/** Just the clock time, e.g. "9:00 am", in the phone's timezone. */
fun fmtTime(ms: Long): String = CLOCK_FMT.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

fun ago(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "${m}m ago"
        m < 1440 -> "${m / 60}h ago"
        else -> "${m / 1440}d ago"
    }
}

fun countdown(e: FightEvent, now: Long): String {
    if (e.finished || (e.hasResults && now > e.start + 6 * 3_600_000L)) return "FINISHED"
    if (now >= e.start) return "LIVE NOW"
    if (now >= e.firstStart) return "PRELIMS LIVE"
    val mins = (e.firstStart - now) / 60_000
    val d = mins / 1440
    val h = (mins % 1440) / 60
    val m = mins % 60
    return when {
        d > 0 -> "IN ${d}D ${h}H"
        h > 0 -> "IN ${h}H ${m}M"
        else -> "IN ${m}M"
    }
}

fun isLive(e: FightEvent, now: Long): Boolean = now >= e.firstStart && !e.finished && now < e.start + 8 * 3_600_000L

fun promoColor(p: String): Color = when (p) {   // all dark enough for white lettering
    "UFC" -> Color(0xFFC8201C)
    "BKFC" -> Color(0xFF7B2C9E)
    "ONE" -> Color(0xFFB45309)
    "RAF" -> Color(0xFF1565C0)
    "PFL" -> Color(0xFF2E7D32)
    else -> Color(0xFF5A5A63)
}

fun withFlag(f: Fighter): String = if (f.flag.isNotBlank()) "${f.flag} ${f.name}" else f.name

fun siteName(url: String) = if ("onefc.com" in url) "onefc.com" else "Wikipedia"

fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        // no browser
    }
}

// ================================================================ activity + root

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Notify.ensureChannel(this)
        // Wikimedia asks apps to identify themselves when loading images
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient {
                    OkHttpClient.Builder()
                        .addInterceptor { chain ->
                            chain.proceed(
                                chain.request().newBuilder()
                                    .header("User-Agent", "FightAlerts/1.0 (${BuildConfig.REPO_URL})")
                                    .build()
                            )
                        }
                        .build()
                }
                .build()
        )
        RefreshWorker.enqueue(this)
        setContent { FightApp(this, resumeTick.intValue) }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        // re-arm alarms in case the exact-alarm permission was just granted
        Repo.loadCached(this)?.let { Alarms.scheduleAll(this, it) }
    }
}

@Composable
fun FightApp(activity: ComponentActivity, resumeTick: Int) {
    val prefs = remember { Prefs(activity) }
    var themeMode by remember { mutableStateOf(prefs.theme) }
    FightTheme(activity, themeMode) {
        AppScreen(prefs, themeMode, { themeMode = it; prefs.theme = it }, resumeTick)
    }
}

@Composable
fun FightTheme(activity: ComponentActivity, themeMode: String, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        "day" -> false
        "night" -> true
        else -> isSystemInDarkTheme()
    }
    val p = if (dark) NightPalette else DayPalette

    DisposableEffect(dark) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        onDispose { }
    }

    val scheme = if (dark) {
        darkColorScheme(
            primary = RED, onPrimary = Color.White, secondary = p.gold,
            background = p.bg, onBackground = p.text, surface = p.bg, onSurface = p.text,
            surfaceVariant = p.card, onSurfaceVariant = p.text2, outline = p.cardBorder,
            surfaceContainerLow = p.sheet, surfaceContainerHigh = p.card,
        )
    } else {
        lightColorScheme(
            primary = RED, onPrimary = Color.White, secondary = p.gold,
            background = p.bg, onBackground = p.text, surface = p.bg, onSurface = p.text,
            surfaceVariant = p.card, onSurfaceVariant = p.text2, outline = p.cardBorder,
            surfaceContainerLow = p.sheet, surfaceContainerHigh = p.card,
        )
    }

    CompositionLocalProvider(LocalPalette provides p) {
        val base = MaterialTheme.typography
        val type = base.copy(
            bodyLarge = TextStyle(fontFamily = Barlow, fontSize = 16.sp),
            labelLarge = base.labelLarge.copy(fontFamily = Barlow, letterSpacing = 0.sp),
        )
        MaterialTheme(colorScheme = scheme, typography = type) {
            Surface(Modifier.fillMaxSize(), color = p.bg) { content() }
        }
    }
}

@Composable
fun Pill(text: String, color: Color, filled: Boolean = false) {
    Text(
        text, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
        color = if (filled) Color.White else color,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (filled) color else color.copy(alpha = 0.15f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Under a finished bout: the method, round and time, or a tap-to-reveal button (no spoilers). */
@Composable
fun ResultLine(b: Bout, shown: Boolean, onReveal: () -> Unit) {
    val c = LocalPalette.current
    val r = b.result ?: return
    if (shown) {
        Text(
            r.detail(),
            color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        )
    } else {
        Text(
            "Tap to see result",
            color = c.gold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onReveal() }
                .padding(top = 4.dp, bottom = 6.dp),
        )
    }
}

private val DOG_ORANGE = Color(0xFFFB8C00)

// ================================================================ fighter profile sheet

@Composable
fun RecordBoxes(record: String) {
    val c = LocalPalette.current
    val parts = record.split("-").map { it.trim() }
    if (parts.size < 2) {
        Text(record, color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        return
    }
    val labels = listOf("WINS" to c.green, "LOSSES" to RED, "DRAWS" to c.text3)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        parts.take(3).forEachIndexed { i, n ->
            val (label, color) = labels[i]
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .background(c.card).border(1.dp, c.cardBorder, RoundedCornerShape(14.dp))
                    .padding(vertical = 12.dp),
            ) {
                BigText(n, 30.sp, color, extraBold = true)
                Text(label, color = c.text3, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FighterSheet(
    f: Fighter,
    opponent: Fighter,
    bout: Bout,
    event: FightEvent,
    isFollowed: Boolean,
    onFollow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPalette.current
    val ctx = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.sheet,
        contentColor = c.text,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FighterPhoto(f, 120.dp)
            if (f.photo.isNotBlank() && f.photoCredit.isNotBlank()) {
                Text(
                    f.photoCredit, color = c.text3, fontSize = 10.sp, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                withFlag(f), color = c.text, fontSize = 32.sp, fontFamily = Condensed, fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
            )
            if (f.nickname.isNotBlank()) {
                Text("“${f.nickname}”", color = c.text2, fontStyle = FontStyle.Italic, fontSize = 15.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill(event.promotion, promoColor(event.promotion), filled = true)
                if (f.rank.isNotBlank()) Pill(if (f.rank == "C") "🏆 CHAMPION" else "RANKED ${f.rank}", c.gold)
                if (f.country.isNotBlank()) Pill(f.country.uppercase(), c.text2)
            }

            if (f.record.isNotBlank()) {
                Spacer(Modifier.height(18.dp))
                RecordBoxes(f.record)
            }

            if (f.stats.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.card).border(1.dp, c.cardBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    f.stats.forEachIndexed { i, (label, value) ->
                        if (i > 0) HorizontalDivider(color = c.divider)
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            Text(label, color = c.text3, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(value, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(c.card).border(1.dp, c.cardBorder, RoundedCornerShape(14.dp))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(if (bout.result != null) "THE FIGHT" else "NEXT FIGHT", color = RED, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FighterPhoto(opponent, 40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("vs ${withFlag(opponent)}", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        if (opponent.record.isNotBlank()) Text(opponent.record, color = c.text3, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    listOfNotNull(
                        bout.weight.ifBlank { null },
                        if (bout.title) "Title fight" else null,
                        bout.section.ifBlank { null },
                    ).joinToString("  ·  "),
                    color = c.text3, fontSize = 12.sp, textAlign = TextAlign.Center,
                )
                Text(event.title, color = c.text2, fontSize = 13.sp, textAlign = TextAlign.Center)
                val st = event.sectionTime(bout.section) ?: (event.start to event.timeEstimated)
                Text(fmt(st.first) + if (st.second) " (approx.)" else "", color = c.text3, fontSize = 13.sp)
            }

            val isA = f.name == bout.a.name
            val myOdds = bout.odds(isA)
            val p = bout.pred
            if (p != null && myOdds != null) {
                Spacer(Modifier.height(14.dp))
                val (isFav, pct) = myOdds
                val color = if (isFav) c.green else DOG_ORANGE
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(color.copy(alpha = 0.10f)).border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (isFav) "FAVOURITE" else "UNDERDOG", color = color, fontSize = 13.sp,
                        fontWeight = FontWeight.Black, letterSpacing = 1.5.sp,
                    )
                    if (pct >= 0) {
                        Text("$pct% to win", color = c.text, fontSize = 24.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.height(8.dp))
                        // win-chance bar: this fighter vs opponent
                        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
                            Box(Modifier.weight(pct.coerceIn(1, 99).toFloat()).fillMaxHeight().background(color))
                            Box(Modifier.weight((100 - pct).coerceIn(1, 99).toFloat()).fillMaxHeight().background(c.cardBorder))
                        }
                    }
                    val myOdd = if (isA) p.oddsA else p.oddsB
                    val oppOdd = if (isA) p.oddsB else p.oddsA
                    if (myOdd > 0 && oppOdd > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Odds ${"%.2f".format(myOdd)} vs ${"%.2f".format(oppOdd)} · ${p.source.ifBlank { "Bookmaker odds" }}",
                            color = c.text3, fontSize = 12.sp,
                        )
                    }
                    if (p.tier.isNotBlank()) Text(p.tier, color = c.text2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (p.why.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(p.why, color = c.text2, fontSize = 13.sp, textAlign = TextAlign.Center)
                    }
                    if (p.crowd.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(p.crowd, color = c.text3, fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onFollow,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isFollowed) c.card else RED,
                    contentColor = if (isFollowed) c.gold else Color.White,
                ),
                border = if (isFollowed) BorderStroke(1.dp, c.gold) else null,
            ) {
                Text(
                    if (isFollowed) "★  Following" else "☆  Follow ${f.name.substringBefore(" ")}",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
            }
            if (f.url.isNotBlank()) {
                TextButton(onClick = { openUrl(ctx, f.url) }) {
                    Text("More about ${f.name.substringBefore(" ")} on ${siteName(f.url)}", color = c.text2)
                }
            }
        }
    }
}

// ================================================================ settings screen

@Composable
fun SettingsScreen(
    prefs: Prefs,
    themeMode: String,
    onTheme: (String) -> Unit,
    data: FightData?,
    now: Long,
    resumeTick: Int,
    onChanged: () -> Unit,
) {
    val c = LocalPalette.current
    val ctx = LocalContext.current
    var lead by remember { mutableStateOf(prefs.leadMinutes) }
    var mainAlert by remember { mutableStateOf(prefs.mainCardAlert) }
    var onlyFollowed by remember { mutableStateOf(prefs.onlyFollowed) }
    var showResults by remember { mutableStateOf(prefs.showResults) }
    var dayBefore by remember { mutableStateOf(prefs.dayBeforeHour) }
    var timeChanges by remember { mutableStateOf(prefs.timeChangeAlerts) }
    var notifTick by remember { mutableIntStateOf(0) }
    val notifOk = remember(resumeTick, notifTick) { Notify.hasPermission(ctx) }
    val exactOk = remember(resumeTick) { Alarms.canExact(ctx) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifTick++
    }

    Column(Modifier.fillMaxSize()) {
        BigText("Settings", 32.sp, c.text, Modifier.padding(start = 20.dp, top = 15.dp, bottom = 3.dp), extraBold = true)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            SectionTitle("Appearance")
            SettingsCard {
                Text("Theme", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Night uses true black to save battery on AMOLED screens", color = c.text3, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                SegmentedPicker(
                    options = listOf("system" to "Auto", "day" to "Day", "night" to "Night"),
                    selected = themeMode,
                    onSelect = onTheme,
                )
            }

            SectionTitle("Alerts")
            SettingsCard {
                Text("Notify me before the first fight", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Counts down to the earliest card (early prelims or prelims)", color = c.text3, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                SegmentedPicker(
                    options = listOf("0" to "At start", "5" to "5m", "15" to "15m", "30" to "30m", "60" to "1h"),
                    selected = lead.toString(),
                    onSelect = { v ->
                        lead = v.toInt()
                        prefs.leadMinutes = lead
                        onChanged()
                    },
                )
                SettingsDivider()
                ToggleRow("Main card alert too", "A second alert when the main card is about to start", mainAlert) {
                    mainAlert = it
                    prefs.mainCardAlert = it
                    onChanged()
                }
                SettingsDivider()
                Text("Reminder the day before", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("So you can plan around it", color = c.text3, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                SegmentedPicker(
                    options = listOf("-1" to "Off", "9" to "9 am", "12" to "Noon", "18" to "6 pm", "20" to "8 pm"),
                    selected = dayBefore.toString(),
                    onSelect = { v ->
                        dayBefore = v.toInt()
                        prefs.dayBeforeHour = dayBefore
                        onChanged()
                    },
                )
                SettingsDivider()
                ToggleRow("Tell me if a time changes", "For cards in the next week", timeChanges) {
                    timeChanges = it
                    prefs.timeChangeAlerts = it
                }
                SettingsDivider()
                ToggleRow("Only my fighters", "Only alert for cards with a fighter you follow", onlyFollowed) {
                    onlyFollowed = it
                    prefs.onlyFollowed = it
                    onChanged()
                }
            }

            SectionTitle("Home screen widget")
            SettingsCard { WidgetSettings(prefs) }

            SectionTitle("Results")
            SettingsCard {
                ToggleRow(
                    "Show results straight away",
                    "Off = winners stay hidden until you tap them, so no spoilers",
                    showResults,
                ) {
                    showResults = it
                    prefs.showResults = it
                }
            }

            SectionTitle("Permissions")
            SettingsCard {
                StatusRow(
                    title = "Notifications",
                    ok = notifOk,
                    action = "Allow",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            ctx.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                            )
                        }
                    },
                )
                SettingsDivider()
                StatusRow(
                    title = "Exact alarms",
                    subtitle = "So alerts arrive right on time",
                    ok = exactOk,
                    action = "Allow",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= 31) {
                            ctx.startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))
                            )
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        Notify.show(ctx, 999, "UFC: Early prelims start in 15 min", "Test alert\nThis is what your fight alerts look like")
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RED, contentColor = Color.White),
                ) { Text("Send a test notification", fontWeight = FontWeight.SemiBold) }
            }

            SectionTitle("Fight data")
            SettingsCard {
                InfoRow("Last updated", data?.let { ago(now - it.generated) } ?: "Never")
                SettingsDivider()
                InfoRow("Fight cards & results", "Wikipedia (CC BY-SA), onefc.com")
                SettingsDivider()
                InfoRow("Start times", "Official sites + TheSportsDB")
                SettingsDivider()
                InfoRow("Odds", "The Odds API")
                SettingsDivider()
                InfoRow("Fighter photos", "Wikimedia Commons")
                Text(
                    "Times marked approx. are estimates until a confirmed time is found.",
                    color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
                )
                SettingsDivider()
                PROMOTIONS.forEach { promo ->
                    val msg = data?.broken?.get(promo)
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(promoColor(promo)))
                        Spacer(Modifier.width(10.dp))
                        Text(promo, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(
                            when {
                                data == null -> "—"
                                msg != null -> "⚠ Broken"
                                else -> "✓ Working"
                            },
                            color = if (msg != null) RED else c.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                SettingsDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { openUrl(ctx, BuildConfig.REPO_URL + "/issues") }) {
                        Text("Scraper issues", color = RED)
                    }
                    TextButton(onClick = { openUrl(ctx, BuildConfig.REPO_URL + "/actions") }) {
                        Text("GitHub Actions", color = RED)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                "Fight Alerts v${BuildConfig.VERSION_NAME}",
                color = c.text3, fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    val c = LocalPalette.current
    Text(
        text, color = c.text2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp, top = 22.dp, bottom = 8.dp),
    )
}

@Composable
fun SettingsCard(content: @Composable () -> Unit) {
    val c = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.card).border(1.dp, c.cardBorder, RoundedCornerShape(18.dp))
            .padding(16.dp),
    ) { content() }
}

@Composable
fun SettingsDivider() {
    HorizontalDivider(color = LocalPalette.current.divider, modifier = Modifier.padding(vertical = 10.dp))
}

@Composable
fun SegmentedPicker(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val c = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.bg)
            .border(1.dp, c.cardBorder, RoundedCornerShape(12.dp)).padding(4.dp),
    ) {
        options.forEach { (key, label) ->
            val isSel = key == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (isSel) RED else Color.Transparent)
                    .clickable { onSelect(key) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    color = if (isSel) Color.White else c.text2,
                )
            }
        }
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = c.text3, fontSize = 13.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = RED,
                uncheckedThumbColor = c.text3,
                uncheckedTrackColor = c.bg,
                uncheckedBorderColor = c.cardBorder,
            ),
        )
    }
}

@Composable
fun StatusRow(title: String, ok: Boolean, action: String, onAction: () -> Unit, subtitle: String = "") {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) Text(subtitle, color = c.text3, fontSize = 13.sp)
        }
        if (ok) {
            Text("✓ Allowed", color = c.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        } else {
            TextButton(onClick = { onAction() }) { Text(action, color = RED, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = c.text3, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
