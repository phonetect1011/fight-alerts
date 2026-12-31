package com.fightalerts.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

// ================================================================ lettering

val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal),
    Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_bold, FontWeight.Bold),
)
val Condensed = FontFamily(
    Font(R.font.barlow_condensed_bold, FontWeight.Bold),
    Font(R.font.barlow_condensed_extrabold, FontWeight.ExtraBold),
)

/** Big, tight lettering for names, times and countdowns. */
@Composable
fun BigText(
    text: String, size: TextUnit, color: Color, modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start, maxLines: Int = 1, extraBold: Boolean = false,
) = Text(
    text, color = color, fontSize = size, lineHeight = size * 1.04f, fontFamily = Condensed, textAlign = align,
    fontWeight = if (extraBold) FontWeight.ExtraBold else FontWeight.Bold,
    maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier,
)

// ================================================================ words

/** "UFC Fight Night: Brady vs. Bonfim" -> "Brady vs. Bonfim"; numbered cards keep their number. */
fun shortTitle(e: FightEvent): String {
    val at = e.title.indexOf(": ")
    if (at < 0) return e.title
    val (name, fight) = e.title.substring(0, at) to e.title.substring(at + 2)
    return if (name.none { it.isDigit() } && " vs" in fight) fight else e.title
}

private val DAY_FMT = DateTimeFormatter.ofPattern("EEEE d MMMM")
private val SHORT_DAY_FMT = DateTimeFormatter.ofPattern("EEE d MMM")

fun localDay(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

fun daysAway(ms: Long, now: Long): String =
    when (val d = ChronoUnit.DAYS.between(localDay(now), localDay(ms))) {
        0L -> "Today"
        1L -> "Tomorrow"
        else -> if (d > 0) "in $d days" else ""
    }

/** The countdown in pieces for the big numbers: [("16", "days"), ("5", "hours")] */
fun countdownParts(at: Long, now: Long): List<Pair<String, String>> {
    val mins = ((at - now) / 60_000).coerceAtLeast(0)
    fun part(n: Long, unit: String) = "$n" to if (n == 1L) unit else unit + "s"
    val (d, h, m) = Triple(mins / 1440, mins % 1440 / 60, mins % 60)
    return when {
        d > 0 -> listOf(part(d, "day"), part(h, "hour"))
        h > 0 -> listOf(part(h, "hour"), "$m" to "min")
        else -> listOf("$m" to "min")
    }
}

private fun shortCountdown(at: Long, now: Long) =
    countdownParts(at, now).joinToString(" ") { (n, unit) -> n + unit.take(1) }

private fun fightsLine(e: FightEvent): String {
    if (e.bouts.isEmpty()) return "Card to be announced"
    val titles = e.bouts.count { it.title }
    return listOfNotNull(
        if (e.bouts.size == 1) "1 fight so far" else "${e.bouts.size} fights",
        if (e.slots().size > 1) "main card ${fmtTime(e.start)}" else null,
        if (titles > 0) "$titles title fight" + (if (titles > 1) "s" else "") else null,
    ).joinToString(", ")
}

/** What a card's alert button should say, or null when no alert is possible any more. */
enum class AlertState { On, Muted, NotMyFighters }

fun alertState(e: FightEvent, prefs: Prefs, now: Long): AlertState? = when {
    e.finished || now >= e.start -> null
    e.id in prefs.muted -> AlertState.Muted
    prefs.onlyFollowed && e.bouts.none { it.a.name in prefs.followed || it.b.name in prefs.followed } -> AlertState.NotMyFighters
    else -> AlertState.On
}

// ================================================================ the app: tabs along the bottom, a page per card

enum class Tab(val label: String, val icon: Int) {
    Upcoming("Upcoming", R.drawable.ic_calendar),
    Results("Results", R.drawable.ic_trophy),
    Following("Following", R.drawable.ic_star),
    Settings("Settings", R.drawable.ic_sliders),
}

@Composable
fun AppScreen(prefs: Prefs, themeMode: String, onTheme: (String) -> Unit, resumeTick: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var data by remember { mutableStateOf(Repo.loadCached(ctx)) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var promotions by remember { mutableStateOf(prefs.promotions) }
    var followed by remember { mutableStateOf(prefs.followed) }
    var muted by remember { mutableStateOf(prefs.muted) }
    var tab by rememberSaveable { mutableStateOf(Tab.Upcoming) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lists = Tab.entries.associateWith { rememberLazyListState() }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun reschedule() {
        data?.let { Alarms.scheduleAll(ctx, it) }
        FightWidget.updateAll(ctx)
    }

    fun refresh() {
        loading = true
        error = null
        scope.launch {
            try {
                data = withContext(Dispatchers.IO) { Sync.run(ctx) }
            } catch (e: Exception) {
                error = "Couldn't download fight data: ${e.message}"
            }
            loading = false
            now = System.currentTimeMillis()
        }
    }

    fun follow(name: String) {
        followed = if (name in followed) followed - name else followed + name
        prefs.followed = followed
        reschedule()
    }

    LaunchedEffect(Unit) {
        if (!Notify.hasPermission(ctx) && Build.VERSION.SDK_INT >= 33) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        refresh()
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }

    BackHandler(enabled = tab != Tab.Upcoming) { tab = Tab.Upcoming }
    BackHandler(enabled = openId != null) { openId = null }

    AnimatedContent(
        targetState = openId,
        transitionSpec = {
            val way = if (targetState != null) 1 else -1
            (slideInHorizontally { way * it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { -way * it / 6 } + fadeOut())
        },
        label = "page",
    ) { id ->
        val event = data?.events?.firstOrNull { it.id == id }
        if (event != null) {
            EventScreen(
                e = event, now = now, followed = followed, showResults = prefs.showResults,
                alert = remember(event, muted, followed, now) { alertState(event, prefs, now) },
                leadMinutes = prefs.leadMinutes,
                onMute = {
                    muted = if (event.id in muted) muted - event.id else muted + event.id
                    // forget cards that have dropped out of the data
                    val known = data?.events.orEmpty().map { it.id }.toSet()
                    muted = muted.filter { it in known }.toSet()
                    prefs.muted = muted
                    reschedule()
                },
                onFollow = ::follow,
                onBack = { openId = null },
            )
        } else {
            Column(Modifier.fillMaxSize().background(LocalPalette.current.bg)) {
                Box(Modifier.weight(1f).statusBarsPadding()) {
                    when (tab) {
                        Tab.Upcoming, Tab.Results -> HomeScreen(
                            data = data, error = error, loading = loading, now = now, results = tab == Tab.Results,
                            promotions = promotions, followed = followed, muted = muted, showResults = prefs.showResults,
                            list = lists.getValue(tab),
                            onPromo = { p ->
                                promotions = if (p in promotions) promotions - p else promotions + p
                                prefs.promotions = promotions
                                reschedule()
                            },
                            onRefresh = { refresh() },
                            onOpen = { openId = it },
                        )
                        Tab.Following -> FollowingScreen(data, now, followed, lists.getValue(tab), ::follow) { openId = it }
                        Tab.Settings -> SettingsScreen(
                            prefs = prefs, themeMode = themeMode, onTheme = onTheme, data = data, now = now,
                            resumeTick = resumeTick, onChanged = { reschedule() },
                        )
                    }
                }
                BottomTabs(tab) { tab = it }
            }
        }
    }
}

@Composable
fun BottomTabs(selected: Tab, onSelect: (Tab) -> Unit) {
    val c = LocalPalette.current
    Column(Modifier.background(c.sheet)) {
        HorizontalDivider(color = c.cardBorder)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
            Tab.entries.forEach { t ->
                val color = if (t == selected) c.accent else c.text3
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .selectable(selected = t == selected, role = Role.Tab) { onSelect(t) }
                        .testTag("tab-${t.name}").padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(painterResource(t.icon), contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
                    Text(t.label, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

// ================================================================ upcoming + results

@Composable
fun HomeScreen(
    data: FightData?, error: String?, loading: Boolean, now: Long, results: Boolean,
    promotions: Set<String>, followed: Set<String>, muted: Set<String>, showResults: Boolean,
    list: LazyListState, onPromo: (String) -> Unit, onRefresh: () -> Unit, onOpen: (String) -> Unit,
) {
    val c = LocalPalette.current
    val events = remember(data, results, promotions, now) {
        val mine = data?.events.orEmpty().filter { it.promotion in promotions }
        if (results) mine.filter { it.hasResults }.sortedByDescending { it.start }
        else mine.filter { it.start > now - 6 * 3_600_000L && !it.finished }.sortedBy { it.firstStart }
    }
    val hero = if (results) null else events.firstOrNull()
    val days = (if (hero == null) events else events.drop(1)).groupBy { localDay(it.firstStart) }
    val warnings = buildList {
        error?.let { add(it) }
        data?.broken?.forEach { (promo, msg) ->
            add("$promo data is broken ($msg). Showing last known fights. Check the GitHub issue.")
        }
        if (data != null && now - data.generated > 24 * 3_600_000L) {
            add("Fight data was last updated ${ago(now - data.generated)}. Check the scraper on GitHub Actions.")
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BigText(if (results) "Results" else "Fight Alerts", 32.sp, c.text, Modifier.weight(1f), extraBold = true)
            Text(
                data?.let { "Updated ${ago(now - it.generated)}" } ?: "Getting fights…",
                fontSize = 13.sp, color = c.text3,
            )
            if (loading) {
                CircularProgressIndicator(Modifier.padding(13.dp).size(22.dp), color = RED, strokeWidth = 2.5.dp)
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = c.text2)
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(warnings) { w ->
                Text(
                    w, color = c.text, fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.gold.copy(alpha = 0.16f)).padding(14.dp),
                )
            }
            if (hero != null) item(key = "hero") { HeroCard(hero, now, followed, hero.id in muted) { onOpen(hero.id) } }
            item(key = "promos") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PROMOTIONS.forEach { p -> PromoChip(p, p in promotions) { onPromo(p) } }
                }
            }
            if (events.isEmpty()) item(key = "empty") {
                Empty(
                    when {
                        data == null -> "Loading fights…"
                        promotions.isEmpty() -> "Every promotion is switched off. Tap one above to turn it on."
                        results -> "No results from the last week yet. They appear a few hours after the fights."
                        else -> "No upcoming fights for the promotions you picked."
                    }
                )
            }
            days.forEach { (day, cards) ->
                item(key = "day-$day") { DayHeader(cards.first().firstStart, now) }
                items(cards, key = { it.id }) { e ->
                    EventRow(e, now, followed, e.id in muted, results, showResults) { onOpen(e.id) }
                }
            }
        }
    }
}

@Composable
fun Empty(text: String) = Text(
    text, color = LocalPalette.current.text3, fontSize = 15.sp, textAlign = TextAlign.Center,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
)

@Composable
fun DayHeader(ms: Long, now: Long) {
    val c = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(DAY_FMT.format(localDay(ms)), color = c.text2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(daysAway(ms, now), color = c.text3, fontSize = 14.sp)
    }
}

/** Switches a promotion on or off: what's shown, and what you get alerts for. */
@Composable
fun PromoChip(promo: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalPalette.current
    Row(
        Modifier.height(44.dp).clip(CircleShape)
            .background(if (selected) c.card else Color.Transparent)
            .border(1.dp, if (selected) c.text3 else c.cardBorder, CircleShape)
            .toggleable(selected, role = Role.Switch) { onClick() }
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(9.dp).clip(CircleShape)
                .then(if (selected) Modifier.background(promoColor(promo)) else Modifier.border(1.5.dp, c.text3, CircleShape)),
        )
        Spacer(Modifier.width(8.dp))
        Text(promo, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (selected) c.text else c.text3)
    }
}

@Composable
fun PromoTag(promo: String) = Text(
    promo, color = Color.White, fontSize = 13.sp, fontFamily = Condensed, fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp,
    modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(promoColor(promo)).padding(horizontal = 7.dp, vertical = 2.dp),
)

private val SoftWhite = Color(0xFFD0D0D6)

/** The next card, with the big countdown. Dark in both themes. */
@Composable
fun HeroCard(e: FightEvent, now: Long, followed: Set<String>, muted: Boolean, onOpen: () -> Unit) {
    val tint = promoColor(e.promotion)
    val shape = RoundedCornerShape(24.dp)
    val main = mainBout(e)
    val short = shortTitle(e)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(lerp(Color(0xFF141416), tint, 0.10f))
            .border(1.dp, if (isLive(e, now)) RED else lerp(Color(0xFF242428), tint, 0.40f), shape)
            .clickable(onClickLabel = "Open the card") { onOpen() }.testTag("hero").padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (main != null && short != e.title) e.title.substringBefore(": ") else short,
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
            )
            Marks(e, followed, muted, SoftWhite)
            PromoTag(e.promotion)
        }
        if (isLive(e, now)) {
            BigText(if (now >= e.start) "Live now" else "Prelims live", 50.sp, Color.White, extraBold = true)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                countdownParts(e.firstStart, now).forEach { (n, unit) ->
                    Row {
                        BigText(n, 54.sp, Color.White, Modifier.alignByBaseline(), extraBold = true)
                        Spacer(Modifier.width(5.dp))
                        Text(unit, color = SoftWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.alignByBaseline())
                    }
                }
            }
        }
        if (main != null) {
            Row(verticalAlignment = Alignment.Top) {
                HeroCorner(main.a, Alignment.Start)
                Column(Modifier.width(104.dp).padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (main.title) Text("Title fight", color = Color(0xFFFFC46B), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(main.weight, color = SoftWhite, fontSize = 13.sp, textAlign = TextAlign.Center)
                }
                HeroCorner(main.b, Alignment.End)
            }
        } else {
            Text("Card to be announced", color = SoftWhite, fontSize = 15.sp)
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
        val (label, first, estimated) = e.slots().first()
        Column {
            Text(
                "${DAY_FMT.format(localDay(first))}, ${fmtTime(first)}" + if (estimated) " (approx.)" else "",
                color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
            if (label != "Main card") {
                Text(
                    "Main card ${fmtTime(e.start)}" + if (e.timeEstimated) " (approx.)" else "",
                    color = SoftWhite, fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun RowScope.HeroCorner(f: Fighter, side: Alignment.Horizontal) {
    Column(Modifier.weight(1f), horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FighterPhoto(f, 54.dp)
        BigText(f.name, 22.sp, Color.White, maxLines = 2, align = if (side == Alignment.End) TextAlign.End else TextAlign.Start)
        if (f.record.isNotBlank()) Text(tidyRecord(f.record), color = SoftWhite, fontSize = 13.sp)
    }
}

/** "20-5-0" -> "20-5" */
fun tidyRecord(r: String) = r.removeSuffix("-0").takeIf { "-" in it } ?: r

/** Small marks: a fighter you follow is on, or this card's alerts are off. */
@Composable
private fun Marks(e: FightEvent, followed: Set<String>, muted: Boolean, tint: Color) {
    if (muted) {
        Icon(painterResource(R.drawable.ic_bell_off), "Alerts off", Modifier.padding(end = 8.dp).size(18.dp), tint = tint)
    }
    if (e.bouts.any { it.a.name in followed || it.b.name in followed }) {
        Icon(Icons.Filled.Star, "Has a fighter you follow", Modifier.padding(end = 8.dp).size(18.dp), tint = Color(0xFFFFB300))
    }
}

@Composable
fun EventRow(
    e: FightEvent, now: Long, followed: Set<String>, muted: Boolean, results: Boolean, showResults: Boolean, onOpen: () -> Unit,
) {
    val c = LocalPalette.current
    val (_, first, estimated) = e.slots().first()
    val main = mainBout(e)
    val won = main?.result?.let { r -> if (r.winner == "a") main.a else if (r.winner == "b") main.b else null }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card)
            .clickable(onClickLabel = "Open the card") { onOpen() }.testTag("event-${e.id}")
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!results) {
            Column(Modifier.width(74.dp)) {
                if (isLive(e, now)) BigText("Live", 20.sp, c.accent) else BigText(fmtTime(first), 20.sp, c.text)
                if (estimated) Text("approx.", color = c.text3, fontSize = 12.sp)
            }
        }
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(shortTitle(e), color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    !results -> fightsLine(e)
                    !showResults -> "Tap to see who won"
                    won != null -> "${won.name} won, ${main.result.method}"
                    else -> fightsLine(e)
                },
                color = c.text3, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Marks(e, followed, muted, c.text3)
        PromoTag(e.promotion)
    }
}

// ================================================================ fighters you follow

@Composable
fun FollowingScreen(
    data: FightData?, now: Long, followed: Set<String>, list: LazyListState, onFollow: (String) -> Unit, onOpen: (String) -> Unit,
) {
    val c = LocalPalette.current
    val next = remember(data, followed, now) {
        data?.events.orEmpty().filter { !it.finished && it.start > now - 6 * 3_600_000L }.sortedBy { it.firstStart }
            .flatMap { e -> e.bouts.flatMap { b -> listOf(Triple(b.a, b, e), Triple(b.b, b, e)) } }
            .filter { it.first.name in followed }.distinctBy { it.first.name }
    }
    val waiting = (followed - next.map { it.first.name }.toSet()).sorted()
    Column(Modifier.fillMaxSize()) {
        BigText("Following", 32.sp, c.text, Modifier.padding(start = 20.dp, top = 15.dp, bottom = 11.dp), extraBold = true)
        LazyColumn(
            Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (followed.isEmpty()) item {
                Empty("Nobody yet. Open a card, tap a fighter, then tap Follow. Their next fight will show up here.")
            }
            items(next, key = { it.first.name }) { (f, b, e) ->
                val opponent = if (f === b.a) b.b else b.a
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card)
                        .clickable(onClickLabel = "Open the card") { onOpen(e.id) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FighterPhoto(f, 54.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        BigText(f.name, 21.sp, c.text, maxLines = 2)
                        Text("vs ${opponent.name}", color = c.text2, fontSize = 15.sp)
                        val at = e.sectionTime(b.section) ?: (e.start to e.timeEstimated)
                        Text(
                            "${SHORT_DAY_FMT.format(localDay(at.first))}, card starts ${fmtTime(at.first)}" + if (at.second) " (approx.)" else "",
                            color = c.text3, fontSize = 13.sp,
                        )
                    }
                    PromoTag(e.promotion)
                    Unfollow(f.name, onFollow)
                }
            }
            if (waiting.isNotEmpty()) item {
                Text(
                    "No fight announced", color = c.text2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                )
            }
            items(waiting, key = { "w-$it" }) { name ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.card).padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Unfollow(name, onFollow)
                }
            }
        }
    }
}

@Composable
private fun Unfollow(name: String, onFollow: (String) -> Unit) = IconButton(onClick = { onFollow(name) }) {
    Icon(Icons.Filled.Star, contentDescription = "Unfollow $name", tint = LocalPalette.current.gold)
}

// ================================================================ one card's page

@Composable
fun EventScreen(
    e: FightEvent, now: Long, followed: Set<String>, showResults: Boolean, alert: AlertState?, leadMinutes: Int,
    onMute: () -> Unit, onFollow: (String) -> Unit, onBack: () -> Unit,
) {
    val c = LocalPalette.current
    val ctx = LocalContext.current
    var revealAll by remember(e.id, showResults) { mutableStateOf(showResults) }
    var revealed by remember(e.id) { mutableStateOf(setOf<Int>()) }
    var selected by remember { mutableStateOf<Pair<Bout, Boolean>?>(null) }
    val main = mainBout(e)

    LazyColumn(
        Modifier.fillMaxSize().background(c.bg).statusBarsPadding().testTag("event-page"),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item { EventHero(e, main, onBack) { isA -> main?.let { selected = it to isA } } }
        item {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val slots = e.slots()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    slots.forEach { (label, time, est) -> Tile(if (est) "$label, approx." else label, fmtTime(time)) }
                    if (slots.size < 3) when {
                        isLive(e, now) -> Tile("Right now", "Live")
                        e.firstStart > now -> Tile("Starts in", shortCountdown(e.firstStart, now))
                        else -> Tile("Status", "Finished")
                    }
                }
                if (alert != null) AlertButton(alert, leadMinutes, onMute)
                if (e.hasResults && !revealAll) BigButton("Show all results", null, RED, Color.White) { revealAll = true }
            }
        }
        if (e.bouts.isEmpty()) item { Empty("Card to be announced") }
        itemsIndexed(e.bouts) { i, b ->
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (b.section.isNotBlank() && (i == 0 || b.section != e.bouts[i - 1].section)) {
                    val st = e.sectionTime(b.section)
                    val n = e.bouts.count { it.section == b.section }
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 22.dp, bottom = 8.dp)) {
                        Text(b.section, color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).alignByBaseline())
                        Text(
                            listOfNotNull(
                                st?.let { fmtTime(it.first) + if (it.second) " (approx.)" else "" },
                                if (n == 1) "1 fight" else "$n fights",
                            ).joinToString(", "),
                            color = c.text3, fontSize = 14.sp, modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
                BoutRow(b, followed, revealAll || i in revealed, { revealed = revealed + i }) { isA -> selected = b to isA }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (e.url.isNotBlank()) item {
            Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                TextButton(onClick = { openUrl(ctx, e.url) }) {
                    Text("Open event on ${siteName(e.url)}", color = c.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    selected?.let { (bout, isA) ->
        val f = if (isA) bout.a else bout.b
        FighterSheet(
            f = f, opponent = if (isA) bout.b else bout.a, bout = bout, event = e, isFollowed = f.name in followed,
            onFollow = { onFollow(f.name) }, onDismiss = { selected = null },
        )
    }
}

/** Both main-event fighters large, side by side, with the card's name over them. Dark in both themes. */
@Composable
private fun EventHero(e: FightEvent, main: Bout?, onBack: () -> Unit, onFighter: (Boolean) -> Unit) {
    val dark = Color(0xFF0A0A0C)
    val photos = main != null && (main.a.photo.isNotBlank() || main.b.photo.isNotBlank())
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)).background(dark)) {
        if (main != null) {
            Row(Modifier.fillMaxWidth().height(if (photos) 270.dp else 170.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                listOf(main.a to true, main.b to false).forEach { (f, isA) ->
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(lerp(dark, promoColor(e.promotion), if (isA) 0.22f else 0.14f))
                            .clickable(onClickLabel = "About ${f.name}") { onFighter(isA) },
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        if (f.photo.isBlank()) {
                            Box(Modifier.padding(top = if (photos) 64.dp else 36.dp)) { FighterPhoto(f, if (photos) 104.dp else 92.dp) }
                        } else {
                            AsyncImage(
                                model = f.photo, contentDescription = f.name, contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
            Box(
                Modifier.fillMaxWidth().height(if (photos) 271.dp else 171.dp)
                    .background(Brush.verticalGradient(0f to Color.Transparent, (if (photos) 0.5f else 0.72f) to Color.Transparent, 1f to dark)),
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
                .padding(top = if (main == null) 76.dp else if (photos) 224.dp else 146.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PromoTag(e.promotion)
                val line = listOfNotNull(
                    e.title.substringBefore(": ").takeIf { shortTitle(e) != e.title }?.removePrefix("${e.promotion} "),
                    main?.weight?.ifBlank { null }, if (main?.title == true) "title fight" else null,
                ).joinToString(", ")
                Text(line, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
            }
            BigText(shortTitle(e), 38.sp, Color.White, maxLines = 3, extraBold = true)
            if (main != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(main.a to TextAlign.Start, main.b to TextAlign.End).forEach { (f, align) ->
                        Text(
                            listOf(f.name, tidyRecord(f.record)).filter { it.isNotBlank() }.joinToString("\n"),
                            color = SoftWhite, fontSize = 14.sp, lineHeight = 18.sp, textAlign = align, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Text(DAY_FMT.format(localDay(e.firstStart)), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier.padding(12.dp).size(46.dp).clip(CircleShape).background(dark.copy(alpha = 0.72f)),
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) }
    }
}

@Composable
private fun RowScope.Tile(label: String, value: String) {
    val c = LocalPalette.current
    Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(c.card).padding(horizontal = 12.dp, vertical = 11.dp)) {
        Text(label, color = c.text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BigText(value, 24.sp, c.text)
    }
}

@Composable
private fun AlertButton(state: AlertState, leadMinutes: Int, onMute: () -> Unit) {
    val c = LocalPalette.current
    when (state) {
        AlertState.On -> BigButton(
            "Alert on, " + if (leadMinutes == 0) "at the start" else if (leadMinutes == 60) "1 hour before" else "$leadMinutes min before",
            R.drawable.ic_bell, RED_BUTTON, Color.White, onClick = onMute,
        )
        AlertState.Muted -> BigButton("Alerts off for this card", R.drawable.ic_bell_off, c.card, c.text2, onClick = onMute)
        AlertState.NotMyFighters -> Text(
            "No alert: you chose to hear only about fighters you follow.",
            color = c.text3, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

private val RED_BUTTON = Color(0xFFC8201C)

@Composable
private fun BigButton(text: String, icon: Int?, color: Color, ink: Color, onClick: () -> Unit) {
    val c = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(16.dp)).background(color)
            .then(if (color == c.card) Modifier.border(1.dp, c.cardBorder, RoundedCornerShape(16.dp)) else Modifier)
            .clickable(role = Role.Button) { onClick() }.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(text, color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BoutRow(b: Bout, followed: Set<String>, shown: Boolean, onReveal: () -> Unit, onTap: (Boolean) -> Unit) {
    val c = LocalPalette.current
    val r = b.result?.takeIf { shown && it.winner.isNotBlank() }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card).padding(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(b.a to true, b.b to false).forEach { (f, isA) ->
                val won = r?.let { (it.winner == "a") == isA }
                val ink = if (won == false) c.text3 else if (f.name in followed) c.gold else c.text
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = "About ${f.name}") { onTap(isA) }.padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isA) FighterPhoto(f, 44.dp)
                    Column(
                        Modifier.weight(1f).padding(start = if (isA) 9.dp else 0.dp, end = if (isA) 0.dp else 9.dp),
                        horizontalAlignment = if (isA) Alignment.Start else Alignment.End,
                    ) {
                        Text(
                            f.name, color = ink, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = if (isA) TextAlign.Start else TextAlign.End,
                        )
                        val sub = listOfNotNull(
                            if (won == true) "Winner" else null,
                            if (f.rank == "C") "Champion" else f.rank.ifBlank { null },
                            tidyRecord(f.record).ifBlank { null },
                        ).joinToString(", ")
                        if (sub.isNotEmpty()) Text(sub, color = if (won == true) c.green else c.text3, fontSize = 13.sp)
                    }
                    if (!isA) FighterPhoto(f, 44.dp)
                }
            }
        }
        val a = b.odds(true)
        val z = b.odds(false)
        if (b.result == null && a != null && z != null && a.second >= 0) WinBar(a.second, z.second)
        val info = listOfNotNull(b.weight.ifBlank { null }, if (b.title) "title fight" else null).joinToString(", ")
        if (info.isNotEmpty()) {
            Text(
                info, color = if (b.title) c.gold else c.text3, fontSize = 13.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
            )
        }
        ResultLine(b, shown, onReveal)
    }
}

/** Each fighter's chance to win; the favourite's share is the bright one. */
@Composable
fun WinBar(a: Int, b: Int) {
    val c = LocalPalette.current
    @Composable
    fun pct(n: Int, best: Boolean) = Text(
        "$n%", color = if (best) c.blue else c.text3, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
    )
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        pct(a, a >= b)
        Row(Modifier.weight(1f).height(6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf(a to (a >= b), b to (b > a)).forEach { (n, best) ->
                Box(Modifier.weight(n.coerceIn(1, 99).toFloat()).fillMaxHeight().clip(CircleShape).background(if (best) c.blue else c.track))
            }
        }
        pct(b, b > a)
    }
}

/** Photo, else the flag, else initials. */
@Composable
fun FighterPhoto(f: Fighter, size: Dp) {
    val c = LocalPalette.current
    // official photos are cut out, so the flag behind has to go once one is showing
    var loaded by remember(f.photo) { mutableStateOf(false) }
    Box(Modifier.size(size).clip(CircleShape).background(c.track), contentAlignment = Alignment.Center) {
        if (loaded) {
            // the photo covers it
        } else if (f.flag.isNotBlank()) {
            // the flag emoji, enlarged until it fills the circle
            Text(
                f.flag, fontSize = (size.value * 1.45f / LocalDensity.current.fontScale).sp,
                softWrap = false, overflow = TextOverflow.Visible,
                modifier = Modifier.wrapContentSize(unbounded = true).offset(y = -size * 0.03f),
            )
        } else {
            val initials = f.name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
            Text(initials, color = c.text2, fontSize = (size.value * 0.34f).sp, fontWeight = FontWeight.Bold)
        }
        if (f.photo.isNotBlank()) {
            AsyncImage(
                model = f.photo, contentDescription = f.name, contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter, modifier = Modifier.size(size).clip(CircleShape), onSuccess = { loaded = true },
            )
        }
    }
}
