// Ui.kt - the small parts the screens share: line icons drawn here (no icon
// library), pills, the three-step list of the sign-in sheet, text boxes.
package io.favillakey.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Glyph { Settings, Plus, Chevron, Check, Key, Close, Down, Refresh, Info }

/** A line icon on a 24 grid. */
@Composable
fun Icon(g: Glyph, tint: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val u = this.size.width / 24f
        val w = 1.9f * u
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), strokeWidth = w, cap = StrokeCap.Round)
        fun ring(cx: Float, cy: Float, r: Float) = drawCircle(tint, r * u, Offset(cx * u, cy * u), style = Stroke(w))
        when (g) {
            // Three sliders: the settings of the app.
            Glyph.Settings -> {
                line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f)
                knob(9f, 7f, u, tint); knob(15f, 12f, u, tint); knob(8f, 17f, u, tint)
            }
            Glyph.Plus -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            Glyph.Chevron -> { line(9.5f, 6f, 15.5f, 12f); line(15.5f, 12f, 9.5f, 18f) }
            Glyph.Down -> { line(6f, 9.5f, 12f, 15.5f); line(12f, 15.5f, 18f, 9.5f) }
            Glyph.Check -> { line(5f, 12.5f, 10f, 17.5f); line(10f, 17.5f, 19f, 7f) }
            Glyph.Close -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            Glyph.Key -> { ring(7.5f, 12f, 3.6f); line(11.2f, 12f, 21f, 12f); line(17f, 12f, 17f, 15.5f); line(20.5f, 12f, 20.5f, 14.5f) }
            Glyph.Refresh -> {
                drawArc(tint, 30f, 290f, false, topLeft = Offset(5f * u, 5f * u), size = Size(14f * u, 14f * u), style = Stroke(w, cap = StrokeCap.Round))
                line(18.6f, 4.5f, 18.6f, 9f); line(18.6f, 9f, 14.2f, 9f)
            }
            // An "i" in a circle: wallet details.
            Glyph.Info -> { ring(12f, 12f, 9f); drawCircle(tint, 1.1f * u, Offset(12f * u, 7.8f * u)); line(12f, 11f, 12f, 16.5f) }
        }
    }
}

private fun DrawScope.knob(x: Float, y: Float, u: Float, tint: Color) {
    drawCircle(tint, 2.6f * u, Offset(x * u, y * u))
}

@Composable
fun Spinner(size: Dp = 22.dp) {
    CircularProgressIndicator(Modifier.size(size), color = Brand.c.brass, strokeWidth = 2.5.dp, trackColor = Brand.c.line)
}

enum class Tone { Bad, Warn, Quiet, Brass }

/** A small rounded word on a row: "Breached", "KEY IS HERE". */
@Composable
fun Pill(text: String, tone: Tone) {
    val c = Brand.c
    val (bg, fg) = when (tone) {
        Tone.Bad -> c.danger.copy(alpha = 0.16f) to c.danger
        Tone.Warn -> c.brass.copy(alpha = 0.18f) to c.brass
        Tone.Quiet -> c.line to c.grey
        Tone.Brass -> c.brassFill to c.onBrass
    }
    Text(
        text, style = if (tone == Tone.Brass) Brand.font(11, FontWeight.Bold, 1.6) else Brand.font(13, FontWeight.SemiBold), color = fg, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 11.dp, vertical = 5.dp),
    )
}

/** The letter tile at the head of an account row, tinted by the site's name. */
@Composable
fun SiteTile(site: String, size: Dp = 44.dp) {
    val tints = listOf(0xFF2C2740, 0xFF3A2430, 0xFF1F3A34, 0xFF2A2A44, 0xFF3A3324, 0xFF38281F, 0xFF22363D)
    val letter = site.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
    val i = (site.fold(7) { a, ch -> (a * 31 + ch.code) and 0xFFFF }) % tints.size
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 4.4f)).background(Color(tints[i])), contentAlignment = Alignment.Center) {
        Text(letter, style = Brand.font((size.value * 0.42f).toInt(), FontWeight.Bold), color = Color(0xFFF4F2EE))
    }
}

enum class StepState { Waiting, Doing, Done, Failed }

/** One line of the sign-in sheet's list: a ring that spins, ticks or stops. */
@Composable
fun StepRow(text: String, state: StepState) {
    val c = Brand.c
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(vertical = 7.dp)) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            when (state) {
                StepState.Doing -> Spinner(24.dp)
                StepState.Done -> Box(Modifier.size(26.dp).clip(CircleShape).background(c.brassFill), contentAlignment = Alignment.Center) { Icon(Glyph.Check, c.onBrass, 16.dp) }
                StepState.Failed -> Box(Modifier.size(26.dp).border(2.dp, c.danger, CircleShape), contentAlignment = Alignment.Center) { Icon(Glyph.Close, c.danger, 14.dp) }
                StepState.Waiting -> Box(Modifier.size(26.dp).border(2.dp, c.line, CircleShape))
            }
        }
        Text(
            text, style = Brand.font(16, if (state == StepState.Doing) FontWeight.SemiBold else FontWeight.Normal),
            color = if (state == StepState.Waiting) c.grey else c.ink,
        )
    }
}

/** A text box in the house style, with its label above. */
@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "", password: Boolean = false, reveal: Boolean = false) {
    val c = Brand.c
    Column(modifier) {
        SectionLabel(label, color = c.grey)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 14.dp)) {
            if (value.isEmpty()) Text(hint, style = Brand.body, color = c.faint)
            BasicTextField(
                value, onChange, singleLine = true, textStyle = Brand.body.copy(color = c.ink), cursorBrush = SolidColor(c.brass),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (password) KeyboardType.Password else KeyboardType.Uri),
                visualTransformation = if (password && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}

/** A row of a settings-style list: a title, a line under it, a chevron. */
@Composable
fun ListRow(title: String, sub: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    val c = Brand.c
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Brand.font(16), color = if (danger) c.danger else c.ink)
            if (sub != null) Text(sub, style = Brand.small, color = c.grey, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Glyph.Chevron, c.grey, 18.dp)
    }
}

@Composable
fun Hairline() { Box(Modifier.fillMaxWidth().height(1.dp).background(Brand.c.line.copy(alpha = 0.6f))) }
