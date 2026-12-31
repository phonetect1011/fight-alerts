package com.fightalerts.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils

private const val HOUR = 3_600_000L

/** Home screen widget: the next fight card and a countdown to its first fight. */
class FightWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = updateAll(ctx)

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) = updateAll(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == TICK) updateAll(ctx) else super.onReceive(ctx, intent)
    }

    companion object {
        private const val TICK = "com.fightalerts.app.WIDGET_TICK"

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, FightWidget::class.java))
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis()
            val prefs = Prefs(ctx)
            val data = Repo.loadCached(ctx)
            val fights = upcoming(data, prefs.promotions, now)
            for (id in ids) {
                val size = mgr.getAppWidgetOptions(id)
                val height = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                val width = size.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                mgr.updateAppWidget(id, views(ctx, fights, data != null, prefs.widgetColor, height, now, width))
            }
            scheduleTick(ctx, fights.firstOrNull(), now)
        }

        /** Fights that are on now or still to come, soonest first. */
        fun upcoming(data: FightData?, promotions: Set<String>, now: Long): List<FightEvent> =
            data?.events.orEmpty()
                .filter { it.promotion in promotions && !it.finished && (it.firstStart > now || isLive(it, now)) }
                .sortedBy { it.firstStart }

        private fun shortTitle(e: FightEvent) = e.title.removePrefix("${e.promotion} Fight Night: ")

        /** White or near-black, whichever reads better on the chosen background. */
        fun textColorOn(background: Int): Int {
            val seeThrough = Color.alpha(background) < 90   // mostly wallpaper showing: white, like the launcher's labels
            val light = ColorUtils.calculateLuminance(ColorUtils.setAlphaComponent(background, 255)) > 0.4
            return if (light && !seeThrough) 0xFF111111.toInt() else Color.WHITE
        }

        fun views(
            ctx: Context, fights: List<FightEvent>, loaded: Boolean, background: Int, heightDp: Int, now: Long, widthDp: Int = 0,
        ): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_fight)
            val text = textColorOn(background)
            v.setInt(R.id.widget_bg, "setColorFilter", ColorUtils.setAlphaComponent(background, 255))
            v.setInt(R.id.widget_bg, "setImageAlpha", Color.alpha(background))
            for (id in listOf(R.id.widget_countdown, R.id.widget_clock, R.id.widget_title)) v.setTextColor(id, text)
            v.setTextColor(R.id.widget_times, ColorUtils.setAlphaComponent(text, 215))
            v.setTextColor(R.id.widget_next, ColorUtils.setAlphaComponent(text, 175))
            v.setOnClickPendingIntent(
                android.R.id.background,
                PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )

            val e = fights.firstOrNull()
            if (e == null) {
                v.setViewVisibility(R.id.widget_promo, View.GONE)
                v.setViewVisibility(R.id.widget_clock, View.GONE)
                v.setViewVisibility(R.id.widget_countdown, View.GONE)
                v.setViewVisibility(R.id.widget_next, View.GONE)
                v.setTextViewText(R.id.widget_title, if (loaded) "No upcoming fights" else "Fight Alerts")
                v.setTextViewText(R.id.widget_times, if (loaded) "For the promotions you picked" else "Tap to load the fights")
                return v
            }

            v.setViewVisibility(R.id.widget_promo, View.VISIBLE)
            v.setTextViewText(R.id.widget_promo, e.promotion)
            val promo = promoColor(e.promotion).toArgb()
            if (Build.VERSION.SDK_INT >= 31) {
                v.setColorStateList(R.id.widget_promo, "setBackgroundTintList", ColorStateList.valueOf(promo))
            } else {
                v.setInt(R.id.widget_promo, "setBackgroundColor", promo)
            }

            // under a day to go: a clock that ticks by itself; otherwise days and hours
            val left = e.firstStart - now
            val ticking = left in 1 until 24 * HOUR
            v.setViewVisibility(R.id.widget_clock, if (ticking) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.widget_countdown, if (ticking) View.GONE else View.VISIBLE)
            if (ticking) {
                v.setChronometerCountDown(R.id.widget_clock, true)
                v.setChronometer(R.id.widget_clock, SystemClock.elapsedRealtime() + left, null, true)
            } else {
                v.setChronometer(R.id.widget_clock, 0, null, false)
                v.setTextViewText(R.id.widget_countdown, countdown(e, now).removePrefix("IN ").lowercase().let {
                    if (left <= 0) it.uppercase() else it
                })
            }

            v.setTextViewText(R.id.widget_title, shortTitle(e))
            // heights are what the launcher reports; 0 means it hasn't said, so assume a normal 2-row widget
            val roomy = heightDp == 0 || heightDp >= 110
            val tight = heightDp in 1 until 95
            val px = ctx.resources.displayMetrics.density
            val (side, top) = (16 * px).toInt() to ((if (tight) 2 else 10) * px).toInt()
            v.setViewPadding(R.id.widget_content, side, top, side, top)
            v.setViewVisibility(R.id.widget_times, if (heightDp in 1 until 74) View.GONE else View.VISIBLE)
            val slots = if (roomy) e.slots() else listOf(e.slots().first())
            v.setTextViewText(R.id.widget_times, slots.joinToString("\n") { (label, time, estimated) ->
                // a narrow widget only has room for the short version on one line
                if (widthDp in 1 until 260) "${label.removeSuffix(" card")} ${if (estimated) "~" else ""}${fmt(time).replace(" · ", " ")}"
                else "$label  ·  ${fmt(time)}" + if (estimated) " (approx.)" else ""
            })
            val next = fights.getOrNull(1)
            val showNext = next != null && heightDp >= 150
            v.setViewVisibility(R.id.widget_next, if (showNext) View.VISIBLE else View.GONE)
            if (next != null) v.setTextViewText(R.id.widget_next, "Then ${fmt(next.firstStart)}  ·  ${shortTitle(next)}")
            return v
        }

        /** Refreshes the widget when it needs to change: every hour, or sooner when a card starts or ends. */
        private fun scheduleTick(ctx: Context, e: FightEvent?, now: Long) {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, FightWidget::class.java).setAction(TICK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val moments = if (e == null) emptyList() else
                listOf(e.firstStart - 24 * HOUR, e.firstStart, e.start, e.start + 8 * HOUR)
            val at = (moments.filter { it > now } + (now + HOUR)).min() + 1_000
            // RTC, not RTC_WAKEUP: no point waking the phone, nobody is looking at it
            if (Alarms.canExact(ctx)) am.setExact(AlarmManager.RTC, at, pi) else am.set(AlarmManager.RTC, at, pi)
        }
    }
}
