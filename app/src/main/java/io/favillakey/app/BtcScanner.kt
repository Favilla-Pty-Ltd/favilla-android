// BtcScanner.kt - the camera reading QR codes until one whole thing is in: a
// single code, or every part of an animated UR (the KEY's wallet exports and
// signed PSBTs come as animated UR). Twin of the scanner in favilla-ios
// App/Bitcoin/QRViews.swift. Uses zxing-android-embedded (offline, no Play
// services). The decode runs against the ported :protocol URDecoder.
package io.favillakey.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import io.favillakey.protocol.URDecoder

/** What a scan gave: plain text from one code, or a finished UR (its type and CBOR payload). */
sealed class Scanned {
    data class Text(val text: String) : Scanned()
    data class Ur(val type: String, val cbor: ByteArray) : Scanned()
}

/**
 * The scanner. Shows the camera, accumulates an animated UR, and calls [onResult] once with the whole thing.
 * [prompt] is the line under the viewfinder; [onCancel] backs out.
 */
@Composable
fun BtcScanner(prompt: String, onCancel: () -> Unit, onResult: (Scanned) -> Unit) {
    val c = Brand.c
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    // UR accumulation; progress drives the little bar.
    val decoder = remember { URDecoder() }
    var progress by remember { mutableStateOf(0.0) }
    var done by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TopBar(left = { RoundButton(label = "Cancel", onClick = onCancel) { Icon(Glyph.Close, c.brass, 18.dp) } })
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (granted) {
                    AndroidView(factory = { context ->
                        BarcodeView(context).apply {
                            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
                            decodeContinuous(object : BarcodeCallback {
                                override fun barcodeResult(result: BarcodeResult) {
                                    if (done) return
                                    val s = result.text ?: return
                                    if (s.lowercase().startsWith("ur:")) {
                                        decoder.receive(s)
                                        progress = decoder.progress
                                        if (decoder.isComplete) {
                                            val type = decoder.type; val cbor = decoder.result
                                            if (type != null && cbor != null) { done = true; pause(); onResult(Scanned.Ur(type, cbor)) }
                                        }
                                    } else { done = true; pause(); onResult(Scanned.Text(s)) }
                                }
                                override fun possibleResultPoints(points: MutableList<ResultPoint>) {}
                            })
                            resume()
                        }
                    }, modifier = Modifier.fillMaxSize(), onRelease = { it.pause() })
                } else {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                        Text(
                            if (denied) "Camera access is off. Turn it on for Favilla in Settings, then come back." else "Waiting for camera…",
                            style = Brand.body, color = c.grey, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp),
                        )
                    }
                }
                // Corner marks: where the KEY's code should sit in the frame (as on iPhone).
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize().padding(18.dp)) {
                    val leg = size.minDimension * 0.18f
                    val stroke = 3.dp.toPx()
                    val w = size.width; val h = size.height
                    for ((x, y, dx, dy) in listOf(
                        listOf(0f, 0f, 1f, 1f), listOf(w, 0f, -1f, 1f), listOf(w, h, -1f, -1f), listOf(0f, h, 1f, -1f),
                    )) {
                        drawLine(c.brass, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x + dx * leg, y), stroke, StrokeCap.Round)
                        drawLine(c.brass, androidx.compose.ui.geometry.Offset(x, y), androidx.compose.ui.geometry.Offset(x, y + dy * leg), stroke, StrokeCap.Round)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(prompt, style = Brand.body, color = c.grey, textAlign = TextAlign.Center)
            if (progress > 0.0 && progress < 1.0) {
                Spacer(Modifier.height(12.dp))
                ProgressBar(progress)
                Text("${(progress * 100).toInt()}%", style = Brand.small, color = c.brass, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun ProgressBar(progress: Double) {
    val c = Brand.c
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(c.line, cornerRadius = r)
        drawRoundRect(c.brass, size = androidx.compose.ui.geometry.Size((size.width * progress).toFloat(), size.height), cornerRadius = r)
    }
}
