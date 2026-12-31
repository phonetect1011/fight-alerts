package com.fightalerts.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)

/** "UFC 314, Apr 2025" */
fun pastFightLine(p: PastFight): String {
    val month = runCatching { MONTH.format(LocalDate.parse(p.date)) }.getOrDefault("")
    return listOf(p.event, month).filter { it.isNotBlank() }.joinToString(", ")
}

/** Everything known about a fighter beyond the record: how they win, last fights, body and averages. */
@Composable
fun ProfileStats(f: Fighter) {
    val c = LocalPalette.current
    f.wins?.takeIf { it.first + it.second + it.third > 0 }?.let { (ko, sub, dec) ->
        Section("How they win") {
            val total = ko + sub + dec
            val parts = listOf(Triple("Knockout", ko, c.accent), Triple("Submission", sub, c.blue), Triple("Decision", dec, c.text3))
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).height(10.dp).clip(RoundedCornerShape(5.dp)),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                parts.filter { it.second > 0 }.forEach { (_, n, color) ->
                    Box(Modifier.weight(n.toFloat() / total).fillMaxHeight().background(color))
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                parts.forEach { (label, n, color) ->
                    Column(Modifier.weight(1f)) {
                        BigText("$n", 26.sp, c.text)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
                            Text(label, color = c.text2, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
    if (f.recent.isNotEmpty()) {
        Section("Last fights") {
            f.recent.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider(color = c.divider)
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val (word, color) = when (p.result) {
                        "W" -> "Win" to c.green
                        "L" -> "Loss" to c.accent
                        "D" -> "Draw" to c.text2
                        else -> "No contest" to c.text2
                    }
                    Text(word, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.2f))
                    Column(Modifier.weight(0.8f)) {
                        Text(p.opponent, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (p.how.isNotBlank()) Text(p.how, color = c.text2, fontSize = 13.sp)
                        pastFightLine(p).takeIf { it.isNotBlank() }?.let { Text(it, color = c.text3, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
    if (f.stats.isNotEmpty()) Section("About") { Rows(f.stats) }
    if (f.numbers.isNotEmpty()) Section("Fight numbers") { Rows(f.numbers) }
    if (f.statsMs > 0) {
        Text(
            "Stats checked ${DAY_MONTH.format(Instant.ofEpochMilli(f.statsMs).atZone(ZoneId.systemDefault()))}, updated weekly",
            color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text(title, color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.card)
                .border(1.dp, c.cardBorder, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
private fun Rows(rows: List<Pair<String, String>>) {
    val c = LocalPalette.current
    rows.forEachIndexed { i, (label, value) ->
        if (i > 0) HorizontalDivider(color = c.divider)
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, color = c.text2, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(value, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
