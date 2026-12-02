// Brand.kt - Favilla's look in the app, taken from favillakey.io: Archivo,
// brass #C9A45C, ink #F4F2EE, the Entropy Ember mark and the FAVILLA KEY wordmark.
// The twin of the iPhone app's Shared/Brand.swift: the same colours and type scale.
package io.favillakey.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dark and light: the app follows the phone's appearance. */
class Palette(
    val bg: Color, val card: Color, val line: Color,
    /** Brass as text, icons and thin strokes. On white the brand brass is too faint to read, so light mode uses a deeper one. */
    val brass: Color,
    val ink: Color, val grey: Color, val faint: Color, val danger: Color, val good: Color,
    val dark: Boolean,
) {
    /** Brass as a filled shape with dark text on it: the same in both modes. */
    val brassFill = Color(0xFFC9A45C)
    val onBrass = Color(0xFF0E0D0C)
}

val DarkPalette = Palette(
    bg = Color(0xFF0E0D0C), card = Color(0xFF1A1817), line = Color(0xFF2A2725), brass = Color(0xFFC9A45C),
    ink = Color(0xFFF4F2EE), grey = Color(0xFFA8A29A), faint = Color(0xFF6F6A64), danger = Color(0xFFF2A08A), good = Color(0xFF9CCBA0), dark = true,
)
val LightPalette = Palette(
    bg = Color(0xFFF4F2EE), card = Color(0xFFFCFBF8), line = Color(0xFFDDD8CE), brass = Color(0xFF765A1C),
    ink = Color(0xFF0E0D0C), grey = Color(0xFF5A564E), faint = Color(0xFF9A958B), danger = Color(0xFF8A2E1B), good = Color(0xFF2F6B3A), dark = false,
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

object Brand {
    val c: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

    val archivo = FontFamily(
        Font(R.font.archivo_light, FontWeight.Light),
        Font(R.font.archivo_regular, FontWeight.Normal),
        Font(R.font.archivo_semibold, FontWeight.SemiBold),
        Font(R.font.archivo_bold, FontWeight.Bold),
    )

    /** Archivo at a size. Sizes are the iPhone app's points, as sp. */
    fun font(size: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
        TextStyle(fontFamily = archivo, fontWeight = weight, fontSize = size.sp, letterSpacing = tracking.sp, lineHeight = (size * 1.3).sp)

    val label = font(11, FontWeight.SemiBold, 2.0)
    val body = font(15)
    val small = font(13)
    val headline = font(22, FontWeight.Bold)
    val button = font(14, FontWeight.SemiBold, 2.0)
}

@Composable
fun FavillaTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides if (isSystemInDarkTheme()) DarkPalette else LightPalette, content = content)
}

/** The Entropy Ember: a 5x5 grid, cells 14 on a 100 grid with 4 gaps (as the site's SVG). */
@Composable
fun EmberMark(size: Dp = 22.dp) {
    // Rows top to bottom; 0 dark corner, 1 outer spark, 2 diagonal, 3 inner, 4 centre.
    val cells = remember5x5
    val colours = listOf(Color(0xFF262626), Color(0xFF5C4A2C), Color(0xFF7A6238), Color(0xFFC9A45C), Color(0xFFF4F2EE))
    Canvas(Modifier.size(size).semantics { contentDescription = "Favilla KEY" }) {
        val u = this.size.width / 100f
        for ((r, row) in cells.withIndex()) for ((col, v) in row.withIndex()) {
            drawRect(colours[v], topLeft = Offset((7 + col * 18) * u, (7 + r * 18) * u), size = Size(14 * u, 14 * u))
        }
    }
}

private val remember5x5 = listOf(
    listOf(0, 0, 1, 0, 0),
    listOf(0, 2, 3, 2, 0),
    listOf(1, 3, 4, 3, 1),
    listOf(0, 2, 3, 2, 0),
    listOf(0, 0, 1, 0, 0),
)

/** FAVILLA (bold, ink) KEY (light, brass, tracked), as on favillakey.io. */
@Composable
fun Wordmark(size: Int = 15) {
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Favilla KEY" }, horizontalArrangement = Arrangement.spacedBy((size * 0.32).dp)) {
        Text("FAVILLA", style = Brand.font(size, FontWeight.Bold, size * 0.02), color = Brand.c.ink, modifier = Modifier.alignByBaseline())
        Text("KEY", style = Brand.font(size, FontWeight.Light, size * 0.18), color = Brand.c.brass, modifier = Modifier.alignByBaseline())
    }
}

/** The mark and the wordmark side by side (sheet header 22/15, app home 28/17). */
@Composable
fun Lockup(mark: Int = 22, word: Int = 15) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((mark * 0.45).dp)) {
        EmberMark(mark.dp)
        Wordmark(word)
    }
}

/** A full-width button in the house style. */
@Composable
fun BrandButton(title: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Brand.c
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .alpha(if (enabled) 1f else 0.35f)       // a button that can't be pressed yet looks it
            .clip(shape)
            .background(if (filled) c.brassFill else c.card)
            .then(if (filled) Modifier else Modifier.border(1.dp, c.line, shape))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, style = Brand.button, color = if (filled) c.onBrass else c.ink, textAlign = TextAlign.Center)
    }
}

/** A small tracked heading above a card: "YOUR KEY". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color = Brand.c.brass) {
    Text(text.uppercase(), style = Brand.label, color = color, modifier = modifier)
}

/** A card: the app's rounded panel. */
@Composable
fun Card(modifier: Modifier = Modifier, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Brand.c.card).padding(padding), content = content)
}

/** A round icon button with a hairline, as the gear on the home page. */
@Composable
fun RoundButton(modifier: Modifier = Modifier, label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    val c = Brand.c
    Box(
        modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).background(c.card).border(1.dp, c.line, RoundedCornerShape(24.dp))
            .clickable(onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}
