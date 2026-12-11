package com.courtcommander.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.courtcommander.court.MatchState
import com.courtcommander.court.SpeedConfidence
import com.courtcommander.court.Team
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * TV-sports graphics laid over the camera picture: the score bug, the tag that
 * names what is on screen, the lower-third banner that carries a call, and the
 * stamp after a challenge. Sharp slanted edges are what make them read as
 * broadcast graphics rather than app cards.
 */

/** A strip whose right edge leans, and optionally whose left edge leans the same way to dovetail with the strip before it. */
class SlantShape(private val slant: Dp, private val leftSlant: Boolean = false) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val s = with(density) { slant.toPx() }.coerceAtMost(size.width / 2)
        return Outline.Generic(Path().apply {
            moveTo(if (leftSlant) s else 0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width - s, size.height)
            lineTo(0f, size.height)
            close()
        })
    }
}

/** The cyan strip on score bugs and the serving side's name. */
internal val CyanStrip = Brush.horizontalGradient(listOf(Color(0xFF16C6EA), Palette.AccentDeep))
private val PlateBrush = Brush.verticalGradient(listOf(Palette.Plate, Palette.PlateShade))

internal fun bfont(size: TextUnit, weight: FontWeight = FontWeight.Bold, spacing: Double = 0.06, italic: Boolean = false) =
    CourtType.number.copy(
        fontFamily = DisplayFamily, fontWeight = weight, fontSize = size, lineHeight = size,
        letterSpacing = spacing.em, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    )

/**
 * The corner score: game number on a cyan strip, then one row per side with a
 * serve light, the name, games won and the points on a white block. [live]
 * lights the strip's dot while a rally is being filmed.
 */
@Composable
fun ScoreBug(state: MatchState, nameA: String, nameB: String, modifier: Modifier = Modifier, live: Boolean = false, nearTeam: Team? = null) {
    val game = state.finished.size + 1
    val said = "Score: $nameA ${state.current.a}, $nameB ${state.current.b}, game $game"
    Column(
        modifier
            .width(IntrinsicSize.Max)
            .widthIn(min = 196.dp)
            .shadow(10.dp, RowShape)
            .semantics(mergeDescendants = true) { contentDescription = said },
    ) {
        Row(
            Modifier.fillMaxWidth().clip(SlantShape(8.dp)).background(CyanStrip).padding(start = 10.dp, end = 16.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("GAME $game", style = bfont(12.sp, FontWeight.ExtraBold, 0.18), color = Palette.OnAccent, modifier = Modifier.weight(1f))
            if (live) {
                Box(Modifier.size(6.dp).background(Palette.Out, CircleShape))
                Text("LIVE", style = bfont(12.sp, FontWeight.ExtraBold, 0.18), color = Palette.OnAccent)
            }
        }
        Team.entries.forEach { t ->
            val serving = state.server == t && state.winner == null
            Row(
                Modifier.fillMaxWidth().height(32.dp).background(Palette.Glass),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) {
                    if (serving) Box(Modifier.size(7.dp).shadow(4.dp, CircleShape, ambientColor = Palette.TooClose, spotColor = Palette.TooClose).background(Palette.TooClose, CircleShape))
                }
                Text(
                    (if (t == Team.A) nameA else nameB).uppercase(),
                    style = bfont(17.sp), color = Palette.Chalk, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = nearTeam == null).padding(end = 8.dp),
                )
                // Which end each team is at, nearest the phone or the far one, so a name says who is who on court.
                if (nearTeam != null) Text(
                    if (t == nearTeam) "NEAR" else "FAR",
                    style = bfont(11.sp, FontWeight.ExtraBold, 0.14), color = Palette.Muted, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Box(Modifier.width(28.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                    Text("${state.gamesWon(t)}", style = bfont(16.sp), color = Palette.Muted)
                }
                Box(Modifier.width(44.dp).fillMaxHeight().background(Palette.Plate), contentAlignment = Alignment.Center) {
                    RollingNumber(state.current.of(t), bfont(24.sp, FontWeight.ExtraBold, 0.0), Palette.PlateInk)
                }
            }
        }
    }
}

/** Names what is on screen, "LINE CALL | R12": a coloured slanted label dovetailed with a dark one. */
@Composable
fun TagBug(label: String, detail: String?, modifier: Modifier = Modifier, color: Color = Palette.Accent) {
    Row(modifier.shadow(8.dp, RowShape), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, style = bfont(18.sp, FontWeight.ExtraBold, 0.12, italic = true), color = Palette.OnAccent, maxLines = 1,
            modifier = Modifier.clip(SlantShape(10.dp)).background(color).padding(start = 12.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
        )
        if (detail != null) Text(
            detail, style = bfont(15.sp, spacing = 0.14), color = Palette.Chalk, maxLines = 1,
            modifier = Modifier.padding(start = 0.dp).clip(SlantShape(10.dp, leftSlant = true)).background(Palette.Glass)
                .padding(start = 16.dp, end = 18.dp, top = 9.dp, bottom = 9.dp),
        )
    }
}

/** What the honesty label says on the banner: exact speeds get no qualifier worth shouting about. */
private fun speedTag(c: SpeedConfidence) = when (c) {
    SpeedConfidence.EXACT -> "MEASURED"
    SpeedConfidence.APPROXIMATE -> "APPROX"
    SpeedConfidence.AT_LEAST -> "AT LEAST"
}

/**
 * The call as a lower-third banner: the verdict on a block in its call colour,
 * a dark strip with the line and rally, and a light plate with the margin, its
 * uncertainty and the speed with its honesty tag. Slides in from the left.
 */
@Composable
fun LowerThird(call: RallyCall, modifier: Modifier = Modifier, compact: Boolean = false) {
    val color = callColor(call.label)
    val slide = remember(call) { Animatable(-1.08f) }
    val sheen = remember(call) { Animatable(-1.2f) }
    LaunchedEffect(call) {
        slide.animateTo(0f, spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow))
        sheen.animateTo(1.8f, tween(1000))
    }
    // The line, and whose half it came down in: "far" and "near" are from the phone's end.
    val line = if (call.landingX != null && call.landingY != null) nearestLine(call.landingX, call.landingY, call.singles).name + " · " + Scoreboard.halfOf(call.landingY) else null
    val side = if (call.marginCm >= 0) "IN" else "OUT"
    val verdictSize = when {
        call.label.length > 4 -> if (compact) 28.sp else 34.sp
        else -> if (compact) 46.sp else 58.sp
    }
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat()
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .graphicsLayer { translationX = slide.value * w }
                .shadow(14.dp, RowShape)
                .semantics(mergeDescendants = true) {},
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .clip(SlantShape(14.dp))
                    .background(color)
                    .drawWithContent {
                        drawContent()
                        // One pass of light across the block as it lands, like a broadcast graphic's reveal.
                        val x = sheen.value * size.width
                        drawRect(
                            Brush.linearGradient(
                                listOf(Color.Transparent, Color.White.copy(alpha = 0.5f), Color.Transparent),
                                start = Offset(x - size.width * 0.3f, 0f), end = Offset(x + size.width * 0.3f, size.height),
                            ),
                        )
                    }
                    .padding(start = 16.dp, end = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (call.label == "TOO CLOSE") "TOO\nCLOSE" else call.label,
                    style = bfont(verdictSize, FontWeight.ExtraBold, 0.02, italic = true).copy(lineHeight = verdictSize * 0.92f),
                    color = Palette.OnCall,
                )
            }
            Column(Modifier.weight(1f).padding(start = 0.dp)) {
                Row(
                    Modifier.fillMaxWidth().background(Palette.Glass).drawWithContent {
                        drawContent()
                        drawRect(color, size = Size(size.width, 2.dp.toPx()))
                    }.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        listOfNotNull(call.landingSource, line).joinToString(" · ").uppercase(),
                        style = bfont(14.sp, spacing = 0.1),
                        color = if (call.landingHidden) Palette.TooClose else Palette.Muted,
                        maxLines = 1, modifier = Modifier.weight(1f),
                    )
                    Text("R${call.rally}", style = bfont(14.sp, spacing = 0.1), color = Palette.Chalk)
                }
                Row(
                    Modifier.fillMaxWidth().clip(SlantShape(14.dp)).background(PlateBrush).padding(start = 12.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("%.1f".format(kotlin.math.abs(call.marginCm)), style = bfont(if (compact) 24.sp else 30.sp, FontWeight.ExtraBold, 0.0), color = Palette.PlateInk, maxLines = 1, softWrap = false)
                            Text(" CM $side", style = bfont(14.sp), color = Palette.PlateInk, maxLines = 1, softWrap = false, modifier = Modifier.padding(bottom = 2.dp))
                        }
                        Text("± %.1f CM".format(call.sigmaCm), style = bfont(12.sp, spacing = 0.12), color = Palette.PlateMuted, maxLines = 1, softWrap = false)
                    }
                    call.speedKmh?.let {
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(call.speedText() ?: "", style = bfont(if (compact) 22.sp else 26.sp, FontWeight.ExtraBold, 0.0), color = Palette.PlateInk, maxLines = 1)
                            Text(
                                speedTag(call.speedLabel), style = bfont(11.sp, FontWeight.ExtraBold, 0.14),
                                color = Color.White,
                                modifier = Modifier
                                    .background(if (call.speedLabel == SpeedConfidence.EXACT) Palette.PlateInk else Color(0xFF8A5A00))
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * "CALL STANDS" after a challenge: lands from large to its size with a small
 * bounce, tilted like an ink stamp, [delayMs] after the banner.
 */
@Composable
fun CallStamp(text: String, sub: String, modifier: Modifier = Modifier, delayMs: Long = 700, color: Color = Palette.TooClose) {
    val k = remember { Animatable(0f) }
    val context = LocalContext.current
    val view = LocalView.current
    LaunchedEffect(Unit) {
        delay(delayMs)
        launch {
            // Timed to the moment the stamp hits its size, not when it starts falling.
            delay(120)
            Stings.play(context, Sting.STAMP)
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
        k.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium))
    }
    Column(
        modifier
            .wrapContentWidth(unbounded = true)
            .graphicsLayer {
                val scale = 2.6f - 1.6f * k.value
                scaleX = scale; scaleY = scale
                rotationZ = -9f
                alpha = k.value.coerceIn(0f, 1f)
            }
            .background(Palette.Ground.copy(alpha = 0.55f))
            .border(4.dp, color)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = bfont(40.sp, FontWeight.ExtraBold, 0.06, italic = true), color = color, maxLines = 1, softWrap = false)
        Text(sub, style = bfont(13.sp, spacing = 0.2), color = Palette.Chalk, maxLines = 1, softWrap = false)
    }
}

/**
 * A score that rolls: a new point slides up into place and an undo slides
 * back down, so a glance at the board shows which way it just changed.
 */
@Composable
fun RollingNumber(value: Int, style: TextStyle, color: Color, modifier: Modifier = Modifier, fontSize: TextUnit = TextUnit.Unspecified) {
    AnimatedContent(
        value,
        modifier,
        transitionSpec = {
            val up = targetState > initialState
            (slideInVertically { h -> if (up) h else -h } + fadeIn()) togetherWith (slideOutVertically { h -> if (up) -h else h } + fadeOut())
        },
        label = "score",
    ) { n -> Text("$n", style = style, color = color, fontSize = fontSize, maxLines = 1) }
}
