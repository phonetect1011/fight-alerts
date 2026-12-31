package com.fightalerts.app

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

val WIDGET_SWATCHES = listOf(0xFF000000, 0xFF0C0C0C, 0xFF1E293B, 0xFF7F1D1D, 0xFFE53935, 0xFF1E88E5, 0xFF43A047, 0xFFFFB300, 0xFFFFFFFF)

/** "#1E88E5", "1e88e5", "#18E" or "#CC1E88E5" (see-through amount first) -> colour, or null while it isn't one yet. */
fun parseHex(text: String, alphaIfMissing: Int = 255): Int? {
    var h = text.trim().removePrefix("#")
    if (!h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
    return when (h.length) {
        6 -> (alphaIfMissing shl 24) or h.toInt(16)
        8 -> h.toLong(16).toInt()
        else -> null
    }
}

fun hexOf(color: Int): String = "#%06X".format(color and 0xFFFFFF)

/** Opened by long-pressing the widget and choosing its settings. */
class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // older launchers only keep the widget if this screen says OK, so say it straight away
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        setContent {
            FightTheme(this, Prefs(this).theme) {
                val c = LocalPalette.current
                Column(
                    Modifier.fillMaxSize().systemBarsPadding().imePadding()
                        .verticalScroll(rememberScrollState()).padding(16.dp),
                ) {
                    Text("Widget colour", fontSize = 24.sp, fontWeight = FontWeight.Black, color = c.text)
                    Spacer(Modifier.height(16.dp))
                    SettingsCard { WidgetColorPicker(Prefs(this@WidgetConfigActivity)) }
                    Spacer(Modifier.height(16.dp))
                    RedButton("Done") { finish() }
                }
            }
        }
    }
}

@Composable
fun RedButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = RED, contentColor = Color.White),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

/** The card shown in the app's settings. */
@Composable
fun WidgetSettings(prefs: Prefs) {
    val ctx = LocalContext.current
    WidgetColorPicker(prefs)
    val mgr = AppWidgetManager.getInstance(ctx)
    if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
        Spacer(Modifier.height(14.dp))
        RedButton("Add widget to home screen") {
            mgr.requestPinAppWidget(ComponentName(ctx, FightWidget::class.java), null, null)
        }
    }
}

@Composable
fun WidgetColorPicker(prefs: Prefs) {
    val c = LocalPalette.current
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val start = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(prefs.widgetColor, it) } }
    // hue is kept on its own: black and white have none, and the slider mustn't jump back to red
    var hue by remember { mutableFloatStateOf(start[0]) }
    var sat by remember { mutableFloatStateOf(start[1]) }
    var bright by remember { mutableFloatStateOf(start[2]) }
    var alpha by remember { mutableFloatStateOf(android.graphics.Color.alpha(prefs.widgetColor) / 255f) }
    var hex by remember { mutableStateOf(hexOf(prefs.widgetColor)) }

    val color = android.graphics.Color.HSVToColor((alpha * 255).roundToInt(), floatArrayOf(hue, sat, bright))

    fun fromSliders() {
        hex = hexOf(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, bright)))
    }

    fun use(argb: Int) {
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(argb, it) }
        if (hsv[1] > 0f && hsv[2] > 0f) hue = hsv[0]
        sat = hsv[1]
        bright = hsv[2]
        alpha = android.graphics.Color.alpha(argb) / 255f
    }

    LaunchedEffect(color) {
        prefs.widgetColor = color
        delay(200)   // not on every step of a drag
        FightWidget.updateAll(ctx)
    }
    DisposableEffect(Unit) { onDispose { FightWidget.updateAll(ctx) } }

    Text("Background colour", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    Text("Drag to pick, or type a hex code. The text turns black or white to suit.", color = c.text3, fontSize = 12.sp)
    Spacer(Modifier.height(12.dp))
    WidgetPreview(color)
    Spacer(Modifier.height(14.dp))

    // colour square: left-right is how strong the colour is, up-down how bright
    val pureHue = Color.hsv(hue.coerceIn(0f, 360f), 1f, 1f)
    Canvas(
        Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).testTag("square")
            .slide { x, y -> sat = x; bright = 1f - y; fromSliders() },
    ) {
        drawRect(Brush.horizontalGradient(listOf(Color.White, pureHue)))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
        knob(Offset(sat * size.width, (1f - bright) * size.height))
    }
    Spacer(Modifier.height(12.dp))
    Canvas(
        Modifier.fillMaxWidth().height(30.dp).clip(RoundedCornerShape(15.dp)).testTag("hue")
            .slide { x, _ -> hue = x * 360f; fromSliders() },
    ) {
        drawRect(Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }))
        knob(Offset(hue / 360f * size.width, size.height / 2))
    }
    Spacer(Modifier.height(12.dp))
    Text("See-through: ${((1f - alpha) * 100).roundToInt()}%", color = c.text2, fontSize = 13.sp)
    Spacer(Modifier.height(6.dp))
    Canvas(
        Modifier.fillMaxWidth().height(30.dp).clip(RoundedCornerShape(15.dp)).testTag("alpha")
            .slide { x, _ -> alpha = 1f - x },
    ) {
        val solid = Color(color).copy(alpha = 1f)
        drawRect(Color.Gray)
        drawRect(Brush.horizontalGradient(listOf(solid, solid.copy(alpha = 0f))))
        knob(Offset((1f - alpha) * size.width, size.height / 2))
    }
    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        WIDGET_SWATCHES.forEach { sw ->
            val picked = hexOf(sw.toInt()) == hexOf(color)
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(Color(sw))
                    .border(if (picked) 3.dp else 1.dp, if (picked) RED else c.text3, CircleShape)
                    .clickable { use((sw.toInt() and 0xFFFFFF) or ((alpha * 255).roundToInt() shl 24)); hex = hexOf(sw.toInt()) },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    val valid = parseHex(hex) != null
    OutlinedTextField(
        value = hex,
        onValueChange = { t ->
            hex = t.take(9)
            parseHex(hex, (alpha * 255).roundToInt())?.let { use(it) }
        },
        label = { Text("Hex code") },
        singleLine = true,
        isError = !valid,
        supportingText = if (valid) null else ({ Text("Six letters or numbers, like #1E88E5") }),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().testTag("hex"),
    )
}

/** Reports the finger's position as 0..1 across and down, from first touch, without scrolling the page. */
@Composable
private fun Modifier.slide(onMove: (Float, Float) -> Unit): Modifier {
    val move by rememberUpdatedState(onMove)
    return pointerInput(Unit) {
        fun report(p: Offset) = move((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            report(down.position)
            drag(down.id) { it.consume(); report(it.position) }
        }
    }
}

private fun DrawScope.knob(at: Offset) {
    val r = 11.dp.toPx()
    val p = Offset(at.x.coerceIn(r, size.width - r), at.y.coerceIn(r, size.height - r))
    drawCircle(Color.Black.copy(alpha = 0.5f), r + 1.dp.toPx(), p, style = Stroke(1.dp.toPx()))
    drawCircle(Color.White, r - 1.dp.toPx(), p, style = Stroke(3.dp.toPx()))
}

@Composable
private fun WidgetPreview(background: Int) {
    val text = Color(FightWidget.textColorOn(background))
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF3B4A6B), Color(0xFF8A5A6B)))).padding(14.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(background))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Pill("UFC", promoColor("UFC"), filled = true)
                Spacer(Modifier.weight(1f).width(1.dp))
                Text("2d 5h", color = text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Text("Your next fight", color = text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("Main card  ·  Sun 12:00 pm", color = text.copy(alpha = 0.84f), fontSize = 13.sp)
        }
    }
}
