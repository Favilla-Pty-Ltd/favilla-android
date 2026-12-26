// BtcAnimatedQr.kt - an animated UR for the KEY's camera: the parts in turn, over
// and over. The owner sets the pace and the size of the squares; a slower run and
// bigger squares are easier for a small camera, at the cost of more frames. Twin
// of the AnimatedQR view in favilla-ios App/Bitcoin/QRViews.swift.
package io.favillakey.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.favillakey.protocol.UREncoder
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * [make] builds the encoder for a frame size in bytes. [maxFrames] is the reader's limit (the KEY takes 32);
 * the frame size is raised to stay inside it. The sliders set the pace and the square size, kept between uses.
 */
@Composable
fun AnimatedQr(maxFrames: Int = 32, plainOnly: Boolean = false, bare: Boolean = false, make: (Int) -> UREncoder) {
    // bare (the simpler pages, 26 Dec 2026): the code alone. A tap on it shows the speed and size sliders.
    var controls by remember { mutableStateOf(!bare) }
    val c = Brand.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("favilla_btc", android.content.Context.MODE_PRIVATE) }
    var seconds by remember { mutableStateOf(prefs.getFloat("qrSeconds", 0.3f).toDouble()) }
    var bytes by remember { mutableStateOf(prefs.getFloat("qrBytes", 150f).toDouble()) }

    var encoder by remember { mutableStateOf<UREncoder?>(null) }
    var made by remember { mutableStateOf(150) }
    var part by remember { mutableStateOf("") }
    var frame by remember { mutableStateOf(0) }

    fun rebuild() {
        var size = bytes.toInt()
        var e = make(size)
        while (e.seqLen > maxFrames && size < 400) { size += 10; e = make(size) }
        made = size; encoder = e; frame = 0; part = e.nextPart()
    }

    LaunchedEffect(Unit) { if (encoder == null) rebuild() }
    // Cycle the frames while this is on screen.
    LaunchedEffect(seconds, encoder) {
        while (true) {
            delay(max(100L, (seconds * 1000).toLong()))
            var e = encoder ?: continue
            if (e.isSinglePart) continue
            if (plainOnly && frame + 1 >= e.seqLen) { e = make(made); encoder = e; frame = 0 } else frame += 1
            part = e.nextPart()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QrImage(part.uppercase(), if (bare) Modifier.clickable { controls = !controls } else Modifier, pad = 10.dp)
        val e = encoder
        if (controls) Text(
            if (e == null || e.isSinglePart) "One code" else "Frame ${(frame % max(1, e.seqLen)) + 1} of ${e.seqLen}, repeating",
            style = Brand.small, color = c.grey,
        )
        // Speed slider (left is slow): holds frames a second, stored as seconds a frame.
        if (controls) SliderRow("Speed", "Slow", "Fast", (1.0 / seconds).toFloat(), 0.5f, 8f) {
            seconds = 1.0 / it; prefs.edit().putFloat("qrSeconds", seconds.toFloat()).apply()
        }
        if (controls) SliderRow("Squares", "Big", "Small", bytes.toFloat(), 40f, 250f) {
            bytes = (it / 10).roundToInt() * 10.0; prefs.edit().putFloat("qrBytes", bytes.toFloat()).apply(); rebuild()
        }
        if (controls) Text("%.1f frames a second  ·  ${bytes.toInt()} bytes a frame".format(1.0 / seconds), style = Brand.font(11), color = c.faint)
    }
}

@Composable
private fun SliderRow(name: String, lo: String, hi: String, value: Float, from: Float, to: Float, onChange: (Float) -> Unit) {
    val c = Brand.c
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, style = Brand.small, color = c.grey, modifier = Modifier.width(58.dp))
        Text(lo, style = Brand.font(11), color = c.faint)
        Slider(
            value = value.coerceIn(from, to), onValueChange = onChange, valueRange = from..to,
            colors = SliderDefaults.colors(thumbColor = c.brass, activeTrackColor = c.brassFill, inactiveTrackColor = c.line),
            modifier = Modifier.weight(1f),
        )
        Text(hi, style = Brand.font(11), color = c.faint)
    }
}
