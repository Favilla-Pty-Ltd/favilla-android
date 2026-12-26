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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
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
fun BtcScanner(
    prompt: String = "", onCancel: () -> Unit,
    /** The simpler page (26 Dec 2026, firmware issue #164): a title, the "On your KEY" strip where the code is on
     *  the KEY, the camera with its corner marks, one short line, and the longer words behind the (i). */
    title: String = "Scan", route: io.favillakey.protocol.KeyMenu.Route? = null, batch: String = "0 to 99",
    info: BtcInfo? = null, bar: Pair<Int, Int>? = null, startInfo: Boolean = false,
    /** A strip that is not a KEY menu path (the browser link, firmware issue #165). */
    keyPrompt: io.favillakey.protocol.KeyMenu.Prompt? = null,
    onResult: (Scanned) -> Unit,
) {
    val c = Brand.c
    val ctx = LocalContext.current
    val sample = Demo.mode != null
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
    LaunchedEffect(Unit) { if (!granted && !sample) ask.launch(Manifest.permission.CAMERA) }
    var showing by remember { mutableStateOf(if (startInfo) info else null) }

    // UR accumulation; progress drives the little bar.
    val decoder = remember { URDecoder() }
    var progress by remember { mutableStateOf(0.0) }
    var done by remember { mutableStateOf(false) }

    androidx.activity.compose.BackHandler(enabled = true) { onCancel() }
    Column(Modifier.fillMaxSize().background(c.bg)) {
        TopBar(left = { BackRound("Back", onCancel) }, right = { if (info != null) InfoButton { showing = info } else Spacer(Modifier.size(48.dp)) })
        Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (bar != null) StepBar(bar.second, bar.first)
            Text(title, style = Simple.title, color = c.ink)
            if (route != null) OnYourKey(route, batch)
            if (keyPrompt != null) OnYourKey(keyPrompt)
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp)).background(c.card),
                contentAlignment = Alignment.Center,
            ) {
                if (sample) Text("The camera shows here", style = Brand.font(15), color = c.grey)
                else if (granted) {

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
                    Text(
                        if (denied) "Camera access is off. Turn it on for Favilla in Settings, then come back." else "Waiting for the camera",
                        style = Brand.font(15), color = c.grey, textAlign = TextAlign.Center, modifier = Modifier.padding(40.dp),
                    )
                }
                CornerMarks(Modifier.fillMaxSize().padding(24.dp))
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (progress > 0.0 && progress < 1.0) {
                    ProgressBar(progress)
                    Text("Reading: ${(progress * 100).toInt()}%. Hold steady.", style = Brand.font(15), color = c.grey, modifier = Modifier.padding(top = 6.dp))
                } else {
                    Text(prompt.ifEmpty { "Point this phone at the KEY." }, style = Brand.font(15), color = c.grey, textAlign = TextAlign.Center)
                }
            }
        }
    }
    showing?.let { InfoSheet(it) { showing = null } }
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
