package com.courtcommander.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.courtcommander.court.OrbitCamera
import com.courtcommander.court.Replay3D
import com.courtcommander.court.Sport
import com.courtcommander.court.Vec3
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val REPLAY_MS = 4800
private val FloorOutside = Color(0xFF0A2526)
private val Shadow = Color(0x66000000)

/**
 * The challenge replay: the court drawn in 3D from the call's own geometry, the
 * fitted flight drawing itself as a glowing arc while the camera swings out
 * over the line in question, rings where the cork landed, then a dive down to
 * the landing with its uncertainty ring. Every point comes from the fit, so the
 * arc lands exactly where the call says. [replayKey] restarts it.
 */
@Composable
fun ReplayView(
    path: List<Vec3>,
    sigmaM: Double,
    color: Color,
    modifier: Modifier = Modifier,
    replayKey: Int = 0,
    phone: Vec3? = null,
    onFinished: () -> Unit = {},
) {
    val t = remember(path, replayKey) { Animatable(0f) }
    val context = LocalContext.current
    LaunchedEffect(path, replayKey) {
        Stings.play(context, Sting.SWOOSH)
        launch {
            delay((REPLAY_MS * Replay3D.ORBIT_END).toLong())
            Stings.play(context, Sting.LAND)
        }
        t.animateTo(1f, tween(REPLAY_MS, easing = LinearEasing))
        onFinished()
    }
    val landing = path.last()
    val text = androidx.compose.ui.text.rememberTextMeasurer()
    Canvas(modifier.semantics { contentDescription = "3D replay of the shuttle's flight to the landing" }) {
        val p = t.value.toDouble()
        val cam = Replay3D.cameraAt(p, landing)
        drawRect(Brush.verticalGradient(listOf(Color(0xFF07101E), Palette.Ground)))
        drawCourt(cam)
        phone?.let { drawPhone(cam, it, text) }
        val drawn = (p / Replay3D.ORBIT_END).coerceAtMost(1.0)
        // The glow fades on the dive so it cannot hide the gap between the cork and the line.
        val zoom = ((p - Replay3D.ZOOM_START) / (1 - Replay3D.ZOOM_START)).coerceIn(0.0, 1.0).toFloat()
        drawArc(cam, path, drawn, glow = 1 - 0.85f * zoom)
        if (p >= Replay3D.ORBIT_END) drawLanding(cam, landing, sigmaM, color, (p - Replay3D.ORBIT_END) / (Replay3D.ZOOM_START - Replay3D.ORBIT_END))
    }
}

private fun DrawScope.at(cam: OrbitCamera, p: Vec3): Offset? =
    cam.project(p, size.width.toDouble(), size.height.toDouble())?.let { Offset(it.first.toFloat(), it.second.toFloat()) }

/** A floor or vertical polygon, cut where it passes behind the camera. */
private fun DrawScope.polygon(cam: OrbitCamera, pts: List<Vec3>, color: Color) {
    val screen = cam.clipPolygon(pts).map { at(cam, it) ?: return }
    if (screen.size < 3) return
    drawPath(Path().apply { moveTo(screen[0].x, screen[0].y); screen.drop(1).forEach { lineTo(it.x, it.y) }; close() }, color)
}

/** An open line through [points], cut where it passes behind the camera. */
private fun DrawScope.polyline(cam: OrbitCamera, points: List<Vec3>): Path {
    val path = Path()
    var end: Vec3? = null
    points.zipWithNext().forEach { (a, b) ->
        val (from, to) = cam.clipSegment(a, b) ?: return@forEach
        val s = at(cam, from) ?: return@forEach
        val e = at(cam, to) ?: return@forEach
        if (from != end) path.moveTo(s.x, s.y)
        path.lineTo(e.x, e.y)
        end = to
    }
    return path
}

private fun DrawScope.drawCourt(cam: OrbitCamera) {
    val s = Sport.BADMINTON
    polygon(cam, listOf(Vec3(-2.5, -3.0, 0.0), Vec3(s.width + 2.5, -3.0, 0.0), Vec3(s.width + 2.5, s.length + 3.0, 0.0), Vec3(-2.5, s.length + 3.0, 0.0)), FloorOutside)
    polygon(cam, s.outline.map { (x, y) -> Vec3(x, y, 0.0) }, Palette.Mat)
    s.lines.forEach { r ->
        polygon(cam, listOf(Vec3(r.x0, r.y0, 0.0), Vec3(r.x1, r.y0, 0.0), Vec3(r.x1, r.y1, 0.0), Vec3(r.x0, r.y1, 0.0)), Color.White.copy(alpha = 0.92f))
    }
    // Net: mesh from 0.79 m (its bottom edge on a standard 0.76 m deep net) to the tape, sagging to the centre height.
    val (left, right) = s.netPostX.first() to s.netPostX.last()
    val y = s.netY
    val top = s.netHeightAtPostsM
    val mid = s.netHeightAtCentreM
    val bottom = top - 0.76
    polygon(
        cam,
        listOf(Vec3(left, y, bottom), Vec3(left, y, top), Vec3((left + right) / 2, y, mid), Vec3(right, y, top), Vec3(right, y, bottom)),
        Color.White.copy(alpha = 0.16f),
    )
    drawPath(polyline(cam, listOf(Vec3(left, y, top), Vec3((left + right) / 2, y, mid), Vec3(right, y, top))), Color.White, style = Stroke(2.5f * density))
    listOf(left, right).forEach { x ->
        drawPath(polyline(cam, listOf(Vec3(x, y, 0.0), Vec3(x, y, top))), Palette.Chalk, style = Stroke(4f * density, cap = StrokeCap.Round))
    }
}

/**
 * The phone on its tripod where it stood, so the replay says at a glance which end and side it was
 * filmed from: three legs to the floor, the phone at the top turned towards the court, a faint wedge
 * on the floor the way it looked, and its name. Drawn small and dim: it is a landmark, not the subject.
 */
private fun DrawScope.drawPhone(cam: OrbitCamera, phone: Vec3, text: androidx.compose.ui.text.TextMeasurer) {
    val s = Sport.BADMINTON
    val foot = Vec3(phone.x, phone.y, 0.0)
    // Towards the middle of the court across the floor: where a phone set up for the court looks.
    val dx = s.width / 2 - phone.x
    val dy = s.length / 2 - phone.y
    val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1e-6)
    val fx = dx / len
    val fy = dy / len
    val tint = Palette.Accent.copy(alpha = 0.7f)
    // The way it looked, on the floor.
    val reach = 2.5
    val spread = 0.45
    polygon(cam, listOf(
        foot,
        Vec3(phone.x + reach * (fx - spread * fy), phone.y + reach * (fy + spread * fx), 0.0),
        Vec3(phone.x + reach * (fx + spread * fy), phone.y + reach * (fy - spread * fx), 0.0),
    ), Palette.Accent.copy(alpha = 0.12f))
    val head = Vec3(phone.x, phone.y, (phone.z - 0.12).coerceAtLeast(0.2))
    for (k in 0 until 3) {
        val a = 2 * PI * k / 3 + kotlin.math.atan2(fy, fx)
        drawPath(polyline(cam, listOf(head, Vec3(phone.x + 0.35 * cos(a), phone.y + 0.35 * sin(a), 0.0))), tint, style = Stroke(2f * density, cap = StrokeCap.Round))
    }
    // The phone: a short upright slab square to the way it looks.
    val half = 0.09
    val corners = listOf(
        Vec3(phone.x - half * fy, phone.y + half * fx, phone.z - 0.1),
        Vec3(phone.x + half * fy, phone.y - half * fx, phone.z - 0.1),
        Vec3(phone.x + half * fy, phone.y - half * fx, phone.z + 0.1),
        Vec3(phone.x - half * fy, phone.y + half * fx, phone.z + 0.1),
    )
    polygon(cam, corners, Palette.Chalk)
    at(cam, Vec3(phone.x, phone.y, phone.z + 0.25))?.let { top ->
        val laid = text.measure("PHONE", androidx.compose.ui.text.TextStyle(color = Palette.Chalk, fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp)))
        drawText(laid, topLeft = Offset(top.x - laid.size.width / 2f, top.y - laid.size.height))
    }
}

/** The first [fraction] of the flight: its shadow on the floor for depth, then the arc with a cyan glow and the shuttle at its head. */
private fun DrawScope.drawArc(cam: OrbitCamera, path: List<Vec3>, fraction: Double, glow: Float) {
    val last = fraction * (path.size - 1)
    val whole = last.toInt()
    val shown = path.take(whole + 1).toMutableList()
    if (whole < path.size - 1) {
        val a = path[whole]
        val b = path[whole + 1]
        shown += a + (b - a) * (last - whole)
    }
    if (shown.size < 2) return
    val round = { w: Float -> Stroke(w * density, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    drawPath(polyline(cam, shown.map { it.copy(z = 0.0) }), Shadow, style = round(3f))
    val arc = polyline(cam, shown)
    drawPath(arc, Palette.Accent.copy(alpha = 0.22f * glow), style = round(16f * glow))
    drawPath(arc, Palette.Accent.copy(alpha = 0.55f * glow), style = round(7f * glow))
    drawPath(arc, Color.White.copy(alpha = 0.4f + 0.6f * glow), style = round(2.5f))
    if (fraction < 1) at(cam, shown.last())?.let { drawCircle(Color.White, 5f * density, it) }
}

/**
 * The landing: rings spreading on the floor over the first part of [k] (0 to 1
 * and beyond), the cork mark in the call colour and the dashed one-sigma ring.
 */
private fun DrawScope.drawLanding(cam: OrbitCamera, landing: Vec3, sigmaM: Double, color: Color, k: Double) {
    fun ring(radiusM: Double): Path? {
        val pts = cam.clipPolygon((0 until 40).map { i ->
            val a = 2 * PI * i / 40
            Vec3(landing.x + radiusM * cos(a), landing.y + radiusM * sin(a), 0.0)
        }).map { at(cam, it) ?: return null }
        if (pts.size < 3) return null
        return Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
    }
    for (i in 0..2) {
        val phase = (k - i * 0.2).coerceIn(0.0, 1.0)
        if (phase <= 0 || phase >= 1) continue
        ring(0.05 + 0.6 * phase)?.let { drawPath(it, Palette.Accent.copy(alpha = (1 - phase).toFloat()), style = Stroke(2.5f * density)) }
    }
    ring(sigmaM.coerceAtLeast(0.005))?.let {
        drawPath(it, color, style = Stroke(1.5f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * density, 4f * density))))
    }
    // Cork-sized, about 25 mm across, with a dark rim to stand out on the mat; nothing wider,
    // so the gap to the line reads true.
    ring(0.0125)?.let {
        drawPath(it, color)
        drawPath(it, Palette.Ground, style = Stroke(1.5f * density))
    }
}

// Each shot takes this long: the camera moves to it, the arc draws, and the tag can be read.
private const val SHOT_MS = 2600
// Shares of a shot's time: the camera's move to it, then the arc drawing.
private const val MOVE_SHARE = 0.25
private const val DRAW_END = 0.8
// The ending, after the last shot: the dive to the landing and the stamp.
private const val END_MS = 2400

/**
 * The stamp a rally's 3D ends on, as the call replay's: the ending and how far from the line, or
 * null when the ending was not seen.
 */
internal fun rallyStamp(story: com.courtcommander.court.RallyStory): Pair<String, String>? {
    val predicted = if (story.seen == com.courtcommander.court.EndSeen.PREDICTED) " · PREDICTED" else ""
    return when (story.end) {
        com.courtcommander.court.RallyEnd.UNSEEN -> null
        com.courtcommander.court.RallyEnd.NET -> "NET" to "INTO THE NET"
        com.courtcommander.court.RallyEnd.OWN_SIDE -> story.end.label to "DROPPED ON THE HITTER'S SIDE"
        com.courtcommander.court.RallyEnd.TOO_CLOSE -> story.end.label to "TOO CLOSE TO CALL$predicted"
        else -> story.end.label to (story.call?.let { c ->
            "%.1f CM %s".format(kotlin.math.abs(c.marginM) * 100, if (c.marginM >= 0) "INSIDE" else "OUTSIDE")
        } ?: "") + predicted
    }
}

/**
 * A rally in 3D, shot by shot as the call replay shows one flight: the camera moves beside each
 * fitted shot so its arc fills the picture, the arc draws itself, and a tag names it (hitter, shot,
 * speed, angle). Earlier arcs stay, faint, so the rally's pattern builds up. After the last shot the
 * camera dives to where the rally ended and the call is stamped, as for a line call. Shots that
 * could not be fitted have no arc; a note says how many. [replayKey] restarts it.
 */
@Composable
fun RallyArcsView(story: com.courtcommander.court.RallyStory, modifier: Modifier = Modifier, replayKey: Int = 0, phone: Vec3? = null) {
    val shots = story.shots
    val arcs = remember(shots) { Replay3D.rallyPaths(shots) }
    val unfitted = shots.size - arcs.size
    val landing = story.landing?.let { Vec3(it.first, it.second, 0.0) }
    val stamp = remember(story) { rallyStamp(story) }
    val color = callColor(story.end.label)
    val endShare = if (landing != null && arcs.isNotEmpty()) END_MS.toFloat() / SHOT_MS else 0f
    val total = arcs.size + endShare
    val t = remember(arcs, replayKey) { Animatable(0f) }
    val context = LocalContext.current
    LaunchedEffect(arcs, replayKey) {
        if (arcs.isEmpty()) return@LaunchedEffect
        Stings.play(context, Sting.SWOOSH)
        t.animateTo(arcs.size.toFloat(), tween(SHOT_MS * arcs.size, easing = LinearEasing))
        if (endShare > 0f) {
            Stings.play(context, Sting.LAND)
            t.animateTo(total, tween(END_MS, easing = LinearEasing))
        }
    }
    val cams = remember(arcs) { arcs.map { Replay3D.shotCamera(it.second) } }
    val text = androidx.compose.ui.text.rememberTextMeasurer()
    val p = t.value
    val now = kotlin.math.min(p.toInt(), arcs.lastIndex)
    // Only a rally with somewhere to end has an ending; one lost in the air stops on its last shot.
    val ending = landing != null && endShare > 0f && p >= arcs.size
    androidx.compose.foundation.layout.Box(modifier) {
        Canvas(Modifier.matchParentSize().semantics { contentDescription = "3D replay of every shot in the rally" }) {
            drawRect(Brush.verticalGradient(listOf(Color(0xFF07101E), Palette.Ground)))
            if (arcs.isEmpty()) {
                drawCourt(Replay3D.rallyCamera())
                phone?.let { drawPhone(Replay3D.rallyCamera(), it, text) }
            } else {
                val k = (p - now).toDouble()
                val cam = when {
                    ending -> {
                        val e = ((p - arcs.size) / endShare).toDouble().coerceIn(0.0, 1.0)
                        cams.last().towards(Replay3D.landingCamera(landing!!), smoothstep((e / 0.6).coerceAtMost(1.0)))
                    }
                    else -> {
                        val from = if (now == 0) Replay3D.rallyCamera() else cams[now - 1]
                        from.towards(cams[now], smoothstep((k / MOVE_SHARE).coerceAtMost(1.0)))
                    }
                }
                drawCourt(cam)
                phone?.let { drawPhone(cam, it, text) }
                arcs.forEachIndexed { i, (_, path) ->
                    val drawn = when {
                        i < now || ending -> 1.0
                        i == now -> ((k - MOVE_SHARE) / (DRAW_END - MOVE_SHARE)).coerceIn(0.0, 1.0)
                        else -> 0.0
                    }
                    if (drawn <= 0.0) return@forEachIndexed
                    val current = i == now && !ending
                    drawArc(cam, path, drawn, glow = if (current) 1f else 0.2f)
                    if (drawn >= 1.0 && !ending) at(cam, path.last())?.let { drawCircle(if (current) Palette.Accent else Palette.Muted, (if (current) 5f else 3f) * density, it) }
                    // The shot's number where it was hit from, so the tag below is matched to its arc.
                    if (current) at(cam, path.first())?.let { start ->
                        val laid = text.measure("${shots.indexOf(arcs[i].first) + 1}", androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp)))
                        drawCircle(Palette.Accent, 12f * density, start)
                        drawText(laid, topLeft = Offset(start.x - laid.size.width / 2f, start.y - laid.size.height / 2f))
                    }
                }
                if (ending) {
                    val e = ((p - arcs.size) / endShare).toDouble()
                    drawLanding(cam, landing!!, story.call?.sigmaM ?: 0.0, color, e * 1.6)
                }
            }
            val note = when {
                arcs.isEmpty() -> "No shot in this rally could be followed in 3D: each needs a fitted flight (a speed)."
                unfitted > 0 -> "$unfitted of ${shots.size} shots could not be followed in 3D and are not drawn."
                else -> null
            }
            note?.let {
                val laid = text.measure(it, androidx.compose.ui.text.TextStyle(color = Palette.Muted, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)), constraints = androidx.compose.ui.unit.Constraints(maxWidth = (size.width - 24f).toInt().coerceAtLeast(1)))
                drawText(laid, topLeft = Offset(12f, size.height - laid.size.height - 12f))
            }
        }
        if (arcs.isNotEmpty() && !ending) {
            val shot = arcs[now].first
            TagBug(
                "SHOT ${shots.indexOf(shot) + 1}",
                shotFacts(shot),
                Modifier.align(androidx.compose.ui.Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = if (unfitted > 0) 36.dp else 12.dp),
            )
        }
        if (ending && stamp != null) {
            CallStamp(stamp.first, stamp.second, Modifier.align(androidx.compose.ui.Alignment.TopCenter).padding(top = 48.dp), delayMs = 900, color = color)
        }
    }
}

private fun smoothstep(t: Double) = t * t * (3 - 2 * t)
