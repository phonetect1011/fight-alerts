package com.fightalerts.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class AppTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val hour = 3_600_000L

    @Before fun sydney() = TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))

    private fun ms(s: String) = Instant.parse(s).toEpochMilli()

    private fun event(id: String, promo: String, title: String, start: Long, prelims: Long? = null, est: Boolean = false) =
        FightEvent(id, promo, title, "", start, prelims, null, emptyList(), timeEstimated = est)

    private val brady = event("a", "UFC", "UFC Fight Night: Brady vs. Bonfim", ms("2027-01-24T01:00:00Z"), ms("2027-01-23T22:00:00Z"))
    private val bkfc = event("b", "BKFC", "BKFC 98 at Sea: Stewart vs. Duran", ms("2027-01-24T02:00:00Z"))

    private fun save(name: String, b: Bitmap) {
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun screen(): Bitmap {
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        return Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    private fun widget(name: String, fights: List<FightEvent>, color: Int, w: Int, h: Int, now: Long): View {
        val d = ctx.resources.displayMetrics.density
        val root = FrameLayout(ctx)
        val v = FightWidget.views(ctx, fights, true, color, h, now, w).apply(ctx, root)
        root.addView(v)
        root.measure(MeasureSpec.makeMeasureSpec((w * d).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((h * d).toInt(), MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(0xFF5A6B8C.toInt()); root.draw(this) }
        save(name, b)
        return v
    }

    @Test fun widgetPictures() {
        val now = brady.firstStart - 53 * hour
        val all = listOf(brady, bkfc)
        val v = widget("widget-1-dark", all, 0xFF0C0C0C.toInt(), 360, 130, now)
        assertEquals("2d 5h", v.findViewById<TextView>(R.id.widget_countdown).text.toString())
        assertEquals("Brady vs. Bonfim", v.findViewById<TextView>(R.id.widget_title).text.toString())
        assertTrue(v.findViewById<TextView>(R.id.widget_times).text.toString().replace('\u202f', ' ').lowercase().contains("main card  ·  sun 24 jan · 12:00 pm"))
        widget("widget-2-blue", all, 0xFF1E88E5.toInt(), 360, 170, now)
        widget("widget-3-white", all, 0xFFFFFFFF.toInt(), 360, 130, now)
        widget("widget-4-seethrough", all, 0x660C0C0C, 360, 130, now)
        val t = widget("widget-5-today", all, 0xFF7F1D1D.toInt(), 360, 130, brady.firstStart - 5 * hour)
        assertEquals(View.VISIBLE, t.findViewById<View>(R.id.widget_clock).visibility)
        widget("widget-6-live", all, 0xFF0C0C0C.toInt(), 360, 130, brady.start + 60_000)
        widget("widget-7-small", all, 0xFF0C0C0C.toInt(), 180, 80, now)
        for ((n, h) in listOf("widget-10-narrow" to 134, "widget-11-narrow-short" to 90)) {
            val times = widget(n, all, 0xFF000000.toInt(), 200, h, now).findViewById<TextView>(R.id.widget_times)
            assertEquals(times.text.lines().size, times.lineCount)   // nothing wraps
        }
        widget("widget-8-none", emptyList(), 0xFF0C0C0C.toInt(), 360, 130, now)
    }

    @Test fun widgetPicksTheRightFight() {
        val over = brady.copy(id = "z", finished = true)
        val data = FightData(0, listOf(bkfc, over, brady), emptyMap(), emptyList())
        val all = PROMOTIONS.toSet()
        assertEquals("a", FightWidget.upcoming(data, all, brady.firstStart - hour).first().id)
        assertEquals("b", FightWidget.upcoming(data, all - "UFC", brady.firstStart - hour).first().id)
        assertEquals("a", FightWidget.upcoming(data, all, brady.start + hour).first().id)   // on now
        assertTrue(FightWidget.upcoming(data, all, brady.start + 10 * hour).isEmpty())
    }

    @Test fun hexCodes() {
        assertEquals(0xFF1E88E5.toInt(), parseHex("#1E88E5"))
        assertEquals(0xFF1E88E5.toInt(), parseHex(" 1e88e5"))
        assertEquals(0xFF1188EE.toInt(), parseHex("#18E"))
        assertEquals(0x801E88E5.toInt(), parseHex("#1E88E5", 128))
        assertEquals(0x331E88E5, parseHex("331E88E5"))
        assertNull(parseHex("#12"))
        assertNull(parseHex("hello!"))
        assertEquals("#1E88E5", hexOf(0x331E88E5))
    }

    @Test fun dayBeforeReminderIsSixPmTheDayBefore() {
        // prelims Sun 24 Jan 9 am in Sydney -> Sat 23 Jan 6 pm
        assertEquals(ms("2027-01-23T07:00:00Z"), Alarms.dayBeforeAt(brady, 18))
        // a 3 am card counts as that morning, so the reminder is the evening before it
        val early = event("c", "PFL", "x", ms("2027-02-13T16:00:00Z"))
        assertEquals(ms("2027-02-13T07:00:00Z"), Alarms.dayBeforeAt(early, 18))
        assertNull(Alarms.dayBeforeAt(brady, -1))
    }

    @Test fun alarmsAreSet() {
        val soon = event("s", "UFC", "UFC 1", System.currentTimeMillis() + 72 * hour)
        val am = shadowOf(ctx.getSystemService(AlarmManager::class.java))
        val data = FightData(0, listOf(soon), emptyMap(), emptyList())
        Alarms.scheduleAll(ctx, data)
        assertEquals(setOf(soon.start - 15 * 60_000, Alarms.dayBeforeAt(soon, 18)), am.scheduledAlarms.map { it.triggerAtTime }.toSet())
        Prefs(ctx).dayBeforeHour = -1
        Alarms.scheduleAll(ctx, data)
        assertEquals(listOf(soon.start - 15 * 60_000), am.scheduledAlarms.map { it.triggerAtTime })
    }

    @Test fun timeChanges() {
        fun data(vararg e: FightEvent) = FightData(0, e.toList(), emptyMap(), emptyList())
        val now = brady.firstStart - 24 * hour
        val moved = brady.copy(start = brady.start + hour, prelims = brady.prelims!! + 5 * 60_000)
        val ch = TimeChanges.find(data(brady), data(moved), now).single()
        assertEquals(1, ch.lines.size)   // the 5 minute move isn't worth a message
        assertEquals("main card: now sun 24 jan · 1:00 pm, was 12:00 pm", ch.lines[0].replace('\u202f', ' ').lowercase())
        assertTrue(TimeChanges.find(data(brady), data(brady), now).isEmpty())
        assertTrue(TimeChanges.find(null, data(brady), now).isEmpty())
        assertTrue(TimeChanges.find(data(brady), data(moved), now - 20 * 24 * hour).isEmpty())   // weeks away
        assertTrue(TimeChanges.find(data(brady), data(moved), brady.start).isEmpty())            // already on
        val soon = event("s", "UFC", "UFC 1: A vs. B", System.currentTimeMillis() + 30 * hour)
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        TimeChanges.alert(ctx, data(soon), data(soon.copy(start = soon.start - hour)))
        val n = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("UFC: start time changed", n.extras.getString("android.title"))
    }

    @Test fun colourPicker() {
        val prefs = Prefs(ctx)
        rule.setContent {
            FightTheme(rule.activity, "night") {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { SettingsCard { WidgetSettings(prefs) } }
            }
        }
        rule.onNodeWithTag("hex").performScrollTo().performTextReplacement("#1E88E5")
        rule.waitForIdle()
        assertEquals("#1E88E5", hexOf(prefs.widgetColor))
        save("settings-1-picker", screen())
        rule.onNodeWithTag("alpha").performScrollTo().performTouchInput { click(Offset(width / 2f, height / 2f)) }
        rule.waitForIdle()
        assertTrue(android.graphics.Color.alpha(prefs.widgetColor) in 120..135)
        assertEquals("#1E88E5", hexOf(prefs.widgetColor))
        rule.onNodeWithTag("square").performScrollTo().performTouchInput { swipe(center, Offset(width - 1f, 1f), 200) }
        rule.onNodeWithTag("hue").performScrollTo().performTouchInput { click(Offset(width / 3f, height / 2f)) }
        rule.waitForIdle()
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(prefs.widgetColor, it) }
        assertTrue("hue ${hsv[0]} sat ${hsv[1]} v ${hsv[2]}", hsv[0] in 115f..125f && hsv[1] > 0.95f && hsv[2] > 0.95f)
        rule.onNodeWithTag("hex").performScrollTo().performTextReplacement("#12")
        rule.onNodeWithText("Six letters or numbers, like #1E88E5").assertExists()
        save("settings-2-badhex", screen())
    }

    @Test fun alertSettings() {
        rule.setContent {
            FightTheme(rule.activity, "night") {
                SettingsScreen(Prefs(ctx), "night", {}, parseData(File("data/events.json").readText()), System.currentTimeMillis(), 0, {})
            }
        }
        save("settings-3-alerts", screen())
    }

    @Test fun realDataOnTheWidget() {
        val data = parseData(File("data/events.json").readText())
        val fights = FightWidget.upcoming(data, PROMOTIONS.toSet(), System.currentTimeMillis())
        assertTrue(fights.isNotEmpty())
        widget("widget-9-real", fights, 0xFF1E293B.toInt(), 360, 170, System.currentTimeMillis())
    }

    // ---------------------------------------------------------------- the new screens

    private val real get() = parseData(File("data/events.json").readText())

    private fun loadPhotos() {
        coil.Coil.setImageLoader(coil.ImageLoader.Builder(ctx).allowHardware(false).okHttpClient {
            okhttp3.OkHttpClient.Builder().addInterceptor { c ->
                c.proceed(c.request().newBuilder().header("User-Agent", "FightAlerts/1.0 (${BuildConfig.REPO_URL})").build())
            }.build()
        }.build())
    }

    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { rule.waitForIdle(); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(100) }
    }

    private fun home(theme: String, name: String, data: FightData, now: Long, followed: Set<String> = emptySet(), muted: Set<String> = emptySet()) {
        loadPhotos()
        rule.setContent {
            FightTheme(rule.activity, theme) {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                        HomeScreen(data, null, false, now, false, PROMOTIONS.toSet() - "PFL", followed, muted, false,
                            androidx.compose.foundation.lazy.rememberLazyListState(), {}, {}, {})
                    }
                    BottomTabs(Tab.Upcoming) {}
                }
            }
        }
        settle(4000)
        save(name, screen())
    }

    @Test fun homeNight() = home("night", "new-1-home-night", real, System.currentTimeMillis())
    @Test fun homeDay() = home("day", "new-2-home-day", real, System.currentTimeMillis())

    @Test fun homeOnUfcDay() {
        val d = real
        val ufc = d.events.first { it.promotion == "UFC" }
        home("night", "new-3-home-ufc", d.copy(events = d.events.filter { it.start >= ufc.start }), ufc.firstStart - 5 * hour,
            followed = setOf("Sean Brady"), muted = d.events.filter { it.promotion == "RAF" }.map { it.id }.toSet())
    }

    private fun page(theme: String, name: String, e: FightEvent, now: Long, results: Boolean = false, alert: AlertState? = AlertState.On) {
        loadPhotos()
        rule.setContent {
            FightTheme(rule.activity, theme) { EventScreen(e, now, setOf("Roberto Soldić"), results, alert, 15, {}, {}, {}) }
        }
        settle(4000)
        save(name, screen())
    }

    @Test fun cardNight() = page("night", "new-4-card-night", real.events.first { it.promotion == "UFC" }, System.currentTimeMillis())
    @Test fun cardDay() = page("day", "new-5-card-day", real.events.first { it.promotion == "UFC" }, System.currentTimeMillis())
    @Test fun cardWithFlags() = page("night", "new-6-card-flags", real.events.first { it.promotion == "ONE" }, System.currentTimeMillis(), alert = AlertState.Muted)

    @Test fun cardToBeAnnounced() = page("night", "new-7-card-tba", brady.copy(bouts = emptyList(), earlyPrelims = brady.prelims!! - 2 * hour), brady.firstStart - 50 * hour)

    private fun fought() = real.events.first { it.promotion == "UFC" }.let { e ->
        e.copy(finished = true, bouts = e.bouts.mapIndexed { i, b -> b.copy(result = FightResult(if (i % 2 == 0) "a" else "b", "KO", "2", "3:15")) })
    }

    @Test fun resultsStayHiddenUntilTapped() {
        val e = fought()
        page("night", "new-8-results", e, e.start + 12 * hour, alert = null)
        assertTrue(rule.onAllNodesWithText("Winner", substring = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Show all results").performClick()
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Winner", substring = true).fetchSemanticsNodes().isNotEmpty())
        save("new-9-results-shown", screen())
    }

    @Test fun following() {
        loadPhotos()
        val names = setOf("Sean Brady", "Yuya Wakamatsu", "Roberto Soldić", "Conor McGregor")
        rule.setContent {
            FightTheme(rule.activity, "night") {
                FollowingScreen(real, System.currentTimeMillis(), names, androidx.compose.foundation.lazy.rememberLazyListState(), {}, {})
            }
        }
        settle(3000)
        rule.onNodeWithText("No fight announced").assertExists()
        save("new-10-following", screen())
    }

    @Test fun wholeAppOpensACardAndMutesIt() {
        File(ctx.filesDir, "events.json").writeText(File("data/events.json").readText())
        Prefs(ctx).dayBeforeHour = 18
        val first = real.events.filter { it.start > System.currentTimeMillis() }.minByOrNull { it.firstStart }!!
        rule.setContent { FightApp(rule.activity, 0) }
        settle(1500)
        rule.onNodeWithTag("hero").performClick()
        settle(800)
        rule.onNodeWithTag("event-page").assertExists()
        rule.onNodeWithText("Alert on, 15 min before").performClick()
        settle(500)
        rule.onNodeWithText("Alerts off for this card").assertExists()
        assertEquals(setOf(first.id), Prefs(ctx).muted)
        fun alarmIds() = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .mapNotNull { shadowOf(it.operation).savedIntent.getStringExtra("eventId") }.toSet()
        assertTrue(first.id !in alarmIds() && alarmIds().size > 5)
        rule.onNodeWithText("Alerts off for this card").performClick()
        settle(500)
        assertTrue(first.id in alarmIds())
        rule.onNodeWithContentDescription("Back").performClick()
        settle(800)
        rule.onNodeWithTag("tab-Following").performClick()
        settle(300)
        rule.onNodeWithText("Nobody yet", substring = true).assertExists()
        rule.onNodeWithTag("tab-Settings").performClick()
        settle(300)
        rule.onNodeWithText("Notify me before the first fight").assertExists()
        rule.onNodeWithTag("tab-Results").performClick()
        settle(300)
        save("new-11-results-tab", screen())
    }

    @Test fun fighterSheet() {
        page("night", "new-12-ignore", real.events.first { it.promotion == "UFC" }, System.currentTimeMillis())
        rule.onAllNodesWithText("Roberto Soldić", substring = true)[0].performClick()
        settle(1500)
        rule.onNodeWithText("Following", substring = true).assertExists()
    }

    private fun profile(theme: String, name: String, promo: String, who: String) {
        loadPhotos()
        val e = real.events.first { x -> x.promotion == promo && x.bouts.any { it.a.name == who || it.b.name == who } }
        val b = e.bouts.first { it.a.name == who || it.b.name == who }
        rule.setContent {
            FightTheme(rule.activity, theme) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(LocalPalette.current.sheet)) {
                    val (f, o) = if (b.a.name == who) b.a to b.b else b.b to b.a
                    FighterProfile(f, o, b, e, false) {}
                }
            }
        }
        settle(4000)
        save(name, screen())
    }

    @Test @Config(sdk = [34], qualifiers = "w400dp-h1750dp-xhdpi")
    fun profileUfc() = profile("night", "prof-1-ufc", "UFC", "Yair Rodríguez")
    @Test @Config(sdk = [34], qualifiers = "w400dp-h1750dp-xhdpi")
    fun profileUfcDay() = profile("day", "prof-2-ufc-day", "UFC", "Roberto Soldić")
    @Test @Config(sdk = [34], qualifiers = "w400dp-h1400dp-xhdpi")
    fun profileOne() = profile("night", "prof-3-one", "ONE", "Yuya Wakamatsu")
    @Test @Config(sdk = [34], qualifiers = "w400dp-h1000dp-xhdpi")
    fun profileWithLittleData() = profile("night", "prof-4-bkfc", "BKFC", real.events.first { it.promotion == "BKFC" && it.bouts.isNotEmpty() }.bouts[0].a.name)

    @Test fun profileParsing() {
        val f = parseFighter(org.json.JSONObject("""{"name":"X","stats":{"Age":"34"},"wins":{"ko":9,"sub":5,"dec":7},"numbers":{"Strikes that land":"52%"},
            "recent":[{"r":"W","opp":"P","how":"KO, round 1","event":"UFC 314","date":"2025-04-12"}],"statsMs":5}"""), "")
        assertEquals(Triple(9, 5, 7), f.wins)
        assertEquals("UFC 314, Apr 2025", pastFightLine(f.recent[0]))
        assertEquals("ONE 173", pastFightLine(PastFight("L", "P", "", "ONE 173", "")))
        assertEquals(listOf("Strikes that land" to "52%"), f.numbers)
        val old = parseFighter(org.json.JSONObject("""{"name":"X"}"""), "")
        assertTrue(old.wins == null && old.recent.isEmpty() && old.numbers.isEmpty())
    }

    @Test fun words() {
        assertEquals("Brady vs. Bonfim", shortTitle(brady))
        assertEquals("BKFC 98 at Sea: Stewart vs. Duran", shortTitle(bkfc))
        assertEquals("ONE Samurai 7", shortTitle(event("o", "ONE", "ONE Samurai 7", 0)))
        assertEquals(listOf("2" to "days", "1" to "hour"), countdownParts(49 * hour, 0))
        assertEquals(listOf("5" to "hours", "30" to "min"), countdownParts(5 * hour + 30 * 60_000, 0))
        assertEquals("20-5", tidyRecord("20-5-0")); assertEquals("28-12-1", tidyRecord("28-12-1")); assertEquals("9-0", tidyRecord("9-0-0"))
        assertEquals("9-0", tidyRecord("9-0"))
        assertEquals("Tomorrow", daysAway(brady.firstStart, brady.firstStart - 10 * hour))
    }
}
