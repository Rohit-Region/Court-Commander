package com.courtcommander.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The broadcast palette: a night-stadium navy, one cyan for everything live or
 * chosen, and the three call colours. The call colours differ in lightness as
 * well as hue, so they still read apart for colour-blind players.
 */
object Palette {
    val Ground = Color(0xFF04060B)
    val Panel = Color(0xFF0A1220)
    val Raised = Color(0xFF111C2E)
    val Hairline = Color(0xFF1C2A40)
    /** Text field and button borders: a hairline is too faint to find a field by. */
    val Outline = Color(0xFF2F4563)
    val Chalk = Color(0xFFF2F7FF)
    val Muted = Color(0xFFA3B4CC)
    /** Court green, kept for drawings of the floor. */
    val Mat = Color(0xFF0F4A3A)
    val Accent = Color(0xFF1FE0FF)
    /** The darker end of the cyan strips on score bugs and banners. */
    val AccentDeep = Color(0xFF0B8FB3)
    val OnAccent = Color(0xFF021018)
    val In = Color(0xFF3FF0B2)
    val Out = Color(0xFFFF4A64)
    val TooClose = Color(0xFFFFB627)
    /** Dark text on a solid IN, OUT or TOO CLOSE fill. */
    val OnCall = Color(0xFF05090F)
    /** The light plate of a lower-third banner, top to bottom, and the ink printed on it. */
    val Plate = Color(0xFFF2F8FF)
    val PlateShade = Color(0xFFD5E3F2)
    val PlateInk = Color(0xFF06101C)
    val PlateMuted = Color(0xFF36506E)
    /** Glass behind graphics laid over the camera picture. */
    val Glass = Color(0xEB070C16)
}

/** The colour of a call label; labels may carry a suffix ("OUT 3 cm"), so only the start is matched. */
fun callColor(label: String?): Color = when {
    label == null -> Palette.Muted
    label == "TOO CLOSE" -> Palette.TooClose
    label.startsWith("IN") -> Palette.In
    label.startsWith("OUT") -> Palette.Out
    else -> Palette.Muted
}

/**
 * Barlow Condensed for scores, call words and headings: narrow digits let a
 * score fill more of its card, and it gives the broadcast look. Bundled (OFL,
 * licence in android/licenses) so every phone shows the same face.
 */
val DisplayFamily: FontFamily = FontFamily(
    Font(R.font.barlow_condensed_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_condensed_bold, FontWeight.Bold),
    Font(R.font.barlow_condensed_extrabold, FontWeight.ExtraBold),
    Font(R.font.barlow_condensed_extrabold_italic, FontWeight.ExtraBold, FontStyle.Italic),
)

/** Scores must not jiggle sideways as digits change. */
private const val TABULAR = "tnum"

object CourtType {
    /** A score read from across the court; callers set fontSize to fit their card. */
    val score = TextStyle(
        fontFamily = DisplayFamily, fontWeight = FontWeight.ExtraBold, fontFeatureSettings = TABULAR,
        letterSpacing = (-0.02).em, lineHeight = 1.em,
    )

    /** IN, OUT, TOO CLOSE as a headline. */
    val call = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.ExtraBold, fontStyle = FontStyle.Italic, letterSpacing = 0.01.em, lineHeight = 1.em)

    /** Small uppercase label above a group. */
    val eyebrow = TextStyle(fontFamily = DisplayFamily, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.16.em)

    /** Measured values: distances, frame rates, sizes, times. */
    val number = TextStyle(fontFeatureSettings = TABULAR)
}

private val ColorScheme = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Color(0xFF0B3A4A),
    onPrimaryContainer = Palette.Chalk,
    secondary = Palette.Muted,
    onSecondary = Palette.Ground,
    secondaryContainer = Color(0xFF12304A),
    onSecondaryContainer = Palette.Chalk,
    tertiary = Palette.TooClose,
    onTertiary = Palette.OnCall,
    background = Palette.Ground,
    onBackground = Palette.Chalk,
    surface = Palette.Ground,
    onSurface = Palette.Chalk,
    surfaceVariant = Palette.Raised,
    onSurfaceVariant = Palette.Muted,
    surfaceTint = Palette.Accent,
    surfaceContainerLowest = Palette.Ground,
    surfaceContainerLow = Palette.Panel,
    surfaceContainer = Palette.Panel,
    surfaceContainerHigh = Palette.Raised,
    surfaceContainerHighest = Palette.Raised,
    outline = Palette.Outline,
    outlineVariant = Palette.Hairline,
    error = Palette.Out,
    onError = Palette.OnCall,
    inverseSurface = Palette.Chalk,
    inverseOnSurface = Palette.Ground,
)

private val Type = Typography(
    displayLarge = CourtType.score.copy(fontSize = 96.sp),
    displayMedium = CourtType.score.copy(fontSize = 64.sp),
    displaySmall = CourtType.score.copy(fontSize = 44.sp),
    headlineLarge = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 38.sp),
    headlineMedium = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = 0.04.em),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = DisplayFamily, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 20.sp, letterSpacing = 0.04.em),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

private val ShapeScale = Shapes(
    extraSmall = RoundedCornerShape(3.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(10.dp),
)

// Broadcast graphics have hard edges; a small radius keeps them from looking chipped on screen.
val PanelShape: Shape = RoundedCornerShape(8.dp)
val RowShape: Shape = RoundedCornerShape(4.dp)

@Composable
fun CourtCommanderTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = ColorScheme, typography = Type, shapes = ShapeScale, content = content)
}

/** Panel fill with a hairline edge; [border] in a call or accent colour marks the panel as the active one. */
fun Modifier.panel(raised: Boolean = false, border: Color = Palette.Hairline, borderWidth: Dp = 1.dp, shape: Shape = PanelShape): Modifier =
    this
        .background(if (raised) Palette.Raised else Palette.Panel, shape)
        .border(borderWidth, border, shape)

/** A grouped block of content on a panel surface. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    raised: Boolean = false,
    border: Color = Palette.Hairline,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    spacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.panel(raised, border).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/** Small uppercase heading over a group, with an optional control at its end. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(width = 4.dp, height = 14.dp).background(Palette.Accent))
        Text(text.uppercase(), style = CourtType.eyebrow, color = Palette.Chalk, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** Secondary explanatory text. */
@Composable
fun SupportingText(text: String, modifier: Modifier = Modifier, color: Color = Palette.Muted) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier)
}

/** A tinted chip with coloured text: readable on any panel without shouting. */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier, fontSize: TextUnit = 15.sp, dimmed: Boolean = false) {
    val c = if (dimmed) color.copy(alpha = 0.45f) else color
    Text(
        text,
        color = c,
        fontFamily = DisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = fontSize,
        lineHeight = fontSize,
        style = CourtType.number,
        maxLines = 1,
        modifier = modifier
            .background(c.copy(alpha = if (dimmed) 0.08f else 0.16f), RoundedCornerShape(3.dp))
            .padding(horizontal = (fontSize.value * 0.55f).dp, vertical = (fontSize.value * 0.22f).dp),
    )
}

/** IN, OUT, TOO CLOSE or NO CALL in its call colour, optionally with a count ("IN 4"). */
@Composable
fun CallPill(label: String, modifier: Modifier = Modifier, count: Int? = null, fontSize: TextUnit = 15.sp) {
    StatusPill(
        if (count == null) label else "$label  $count",
        callColor(label),
        modifier,
        fontSize = fontSize,
        dimmed = count == 0,
    )
}

private val ButtonShape = RoundedCornerShape(4.dp)
private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)

/** The one main action on a screen. [color] lets a record or stop button take the call red. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    color: Color = Palette.Accent,
    contentColor: Color = Palette.OnAccent,
    large: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        contentPadding = ButtonPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = contentColor,
            disabledContainerColor = Palette.Raised,
            disabledContentColor = Palette.Muted,
        ),
        modifier = modifier.defaultMinSize(minHeight = if (large) 56.dp else 48.dp),
    ) { ButtonContent(text, icon, large) }
}

/**
 * Everything else. [armed] shows a destructive two-tap button waiting for its
 * second tap, in the OUT colour so it reads as a warning.
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    armed: Boolean = false,
    large: Boolean = false,
) {
    val tone = if (armed) Palette.Out else Palette.Chalk
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = ButtonShape,
        contentPadding = ButtonPadding,
        border = BorderStroke(1.dp, if (!enabled) Palette.Hairline else if (armed) Palette.Out else Palette.Outline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (armed) Palette.Out.copy(alpha = 0.12f) else Color.Transparent,
            contentColor = tone,
            disabledContentColor = Palette.Muted.copy(alpha = 0.6f),
        ),
        modifier = modifier.defaultMinSize(minHeight = if (large) 56.dp else 48.dp),
    ) { ButtonContent(text, icon, large) }
}

@Composable
private fun ButtonContent(text: String, icon: ImageVector?, large: Boolean) {
    if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(if (large) 22.dp else 18.dp))
        Spacer(Modifier.width(if (large) 10.dp else 8.dp))
    }
    Text(
        text,
        style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** One choice in a set of options, lit in the accent colour when chosen. */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Set when the chip sits over video, where a see-through chip would be unreadable. */
    containerColor: Color = Color.Transparent,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        shape = RoundedCornerShape(4.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = containerColor,
            labelColor = Palette.Chalk,
            disabledContainerColor = containerColor,
            selectedContainerColor = Palette.Accent.copy(alpha = 0.16f),
            selectedLabelColor = Palette.Accent,
            disabledLabelColor = Palette.Muted.copy(alpha = 0.6f),
            disabledSelectedContainerColor = Palette.Raised,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = Palette.Outline,
            selectedBorderColor = Palette.Accent,
            selectedBorderWidth = 1.dp,
        ),
        modifier = modifier.defaultMinSize(minHeight = 40.dp),
    )
}

/** A label and its measured value on one line; the value uses tabular digits so columns line up. */
@Composable
fun ValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Palette.Chalk,
    labelWidth: Dp = 140.dp,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted, modifier = Modifier.width(labelWidth))
        Text(value, style = MaterialTheme.typography.bodyMedium.merge(CourtType.number), color = valueColor, modifier = Modifier.weight(1f))
    }
}

/**
 * A panel whose body folds away behind its header, for optional groups that
 * should not take height until wanted. [summary] says what is inside while folded.
 */
@Composable
fun CollapsiblePanel(
    title: String,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.clip(PanelShape).panel()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title.uppercase(), style = CourtType.eyebrow, color = Palette.Muted)
                if (!open && summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = Palette.Chalk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(if (open) CourtIcons.ChevronDown else CourtIcons.ChevronRight, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(20.dp))
        }
        if (open) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

/** True when the window is taller than wide; the app follows the phone in both orientations. */
@Composable
fun isPortrait(): Boolean {
    val c = LocalConfiguration.current
    return c.screenHeightDp > c.screenWidthDp
}

/**
 * Two panes: side by side in landscape, stacked in portrait. Both orientations
 * go through this one Layout, so turning the phone only moves the panes and
 * never rebuilds them: a camera keeps running, a recording or a phone check in
 * progress keeps its state.
 *
 * Landscape: [firstWidth] or [secondWidth] fixes one pane's width and the other
 * takes the rest; with neither, the first pane takes its natural width at full
 * height (a camera box sized by its aspect ratio). Portrait: the first pane gets
 * [firstHeightFraction] of the height, or its natural height when null, and the
 * second pane the rest. A pane narrower than the window is centred.
 */
@Composable
fun SplitPanes(
    portrait: Boolean,
    modifier: Modifier = Modifier,
    firstWidth: Dp? = null,
    secondWidth: Dp? = null,
    firstHeightFraction: Float? = null,
    spacing: Dp = 12.dp,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    Layout(
        contents = listOf(
            { Box(propagateMinConstraints = true) { first() } },
            { Box(propagateMinConstraints = true) { second() } },
        ),
        modifier = modifier,
    ) { (a, b), c ->
        val gap = spacing.roundToPx()
        val w = c.maxWidth
        val h = c.maxHeight
        if (!portrait) {
            val fp: Placeable
            val sp: Placeable
            when {
                firstWidth != null -> {
                    val fw = firstWidth.roundToPx().coerceAtMost(w)
                    fp = a.first().measure(Constraints.fixed(fw, h))
                    sp = b.first().measure(Constraints.fixed((w - fw - gap).coerceAtLeast(0), h))
                }
                secondWidth != null -> {
                    val sw = secondWidth.roundToPx().coerceAtMost(w)
                    fp = a.first().measure(Constraints.fixed((w - sw - gap).coerceAtLeast(0), h))
                    sp = b.first().measure(Constraints.fixed(sw, h))
                }
                else -> {
                    fp = a.first().measure(Constraints(minWidth = 0, maxWidth = w, minHeight = h, maxHeight = h))
                    sp = b.first().measure(Constraints.fixed((w - fp.width - gap).coerceAtLeast(0), h))
                }
            }
            layout(w, h) {
                fp.place(0, 0)
                sp.place(fp.width + gap, 0)
            }
        } else {
            val fp = if (firstHeightFraction != null) {
                val fh = (h * firstHeightFraction).toInt()
                a.first().measure(Constraints(minWidth = 0, maxWidth = w, minHeight = fh, maxHeight = fh))
            } else {
                a.first().measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = h))
            }
            val sh = (h - fp.height - gap).coerceAtLeast(0)
            val sp = b.first().measure(Constraints.fixed(w, sh))
            layout(w, h) {
                fp.place((w - fp.width) / 2, 0)
                sp.place(0, fp.height + gap)
            }
        }
    }
}
