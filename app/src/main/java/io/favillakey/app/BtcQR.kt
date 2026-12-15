// BtcQR.kt - drawing a QR code for Receive (an address) and later for a PSBT.
// Encodes with zxing's low-level Encoder so we get the exact module matrix and
// render it crisply in a Compose Canvas, on a light panel the camera reads well.
package io.favillakey.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/** The QR module matrix for [text] (true = dark), or null when it cannot be encoded. */
private fun qrModules(text: String): Array<BooleanArray>? = try {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8")
    val m = Encoder.encode(text, ErrorCorrectionLevel.M, hints).matrix ?: return null
    Array(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y).toInt() == 1 } }
} catch (e: Exception) { null }

/** A QR code on a light rounded panel, sized to its container's width. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier, pad: Dp = 16.dp) {
    val mods = remember(text) { qrModules(text) }
    Box(
        modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(pad),
    ) {
        if (mods != null) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val n = mods.size
                val cell = size.width / n
                val dark = Color(0xFF0E0D0C)
                for (y in 0 until n) for (x in 0 until mods[y].size) {
                    if (mods[y][x]) drawRect(dark, Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
                }
            }
        }
    }
}
