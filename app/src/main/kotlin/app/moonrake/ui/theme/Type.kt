package app.moonrake.ui.theme

import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import app.moonrake.R

val Figtree = FontFamily(
    Font(R.font.figtree_light, FontWeight.Light),
    Font(R.font.figtree_regular, FontWeight.Normal),
    Font(R.font.figtree_medium, FontWeight.Medium),
)

/**
 * Text styles of the approved design. In running text all digits are equally wide, so countdowns do not wobble. The large
 * figures keep the font's natural spacing, as in the design.
 */
object Type {
    private fun style(size: TextUnit, line: TextUnit, weight: FontWeight, digits: String? = "tnum") = TextStyle(
        color = Ink.Text, fontFamily = Figtree, fontSize = size, lineHeight = line, fontWeight = weight, fontFeatureSettings = digits,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

    /** The percentage in the ring. */
    val Huge = style(72.sp, 76.sp, FontWeight.Light, null)

    /** Temperatures and other main figures. */
    val Figure = style(34.sp, 40.sp, FontWeight.Light, null)

    /** Title of a sheet, a dialog or a message that fills the screen. */
    val Heading = style(22.sp, 28.sp, FontWeight.Normal)

    /** Small figures such as fan and speed, and the main line of a list row. */
    val Value = style(18.sp, 24.sp, FontWeight.Medium, null)
    val Button = style(17.sp, 22.sp, FontWeight.Medium)
    val Row = style(17.sp, 23.sp, FontWeight.Normal)
    val Body = style(16.sp, 23.sp, FontWeight.Normal)

    /** Screen title. */
    val Title = style(16.sp, 22.sp, FontWeight.Medium).copy(color = Ink.Dim)
    val Label = style(15.sp, 21.sp, FontWeight.Normal).copy(color = Ink.Dim)
    val Small = style(13.sp, 18.sp, FontWeight.Normal).copy(color = Ink.Dim)
    val Tab = style(12.sp, 16.sp, FontWeight.Normal)

    /** Console text. */
    val Mono = style(13.sp, 19.sp, FontWeight.Normal).copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null)
}
