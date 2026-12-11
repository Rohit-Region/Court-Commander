package com.courtcommander.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.PinCourt
import com.courtcommander.court.Pixel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.ln

/** The ways the court can be set in the lab, as on the Court Setup Lab page. */
internal enum class LabMethod(val title: String, val tag: String, val line: String) {
    TILES("Corner tiles", "ZOOM", "Four magnified tiles, one per corner. Tap the exact crossing in each."),
    GUIDE("One at a time", "GUIDED", "The screen zooms to one corner, you tap it, it moves on to the next."),
    TRACE("Trace the lines", "SWIPE", "Run a finger along four painted lines. No exact points needed."),
    LINES("Move lines", "DRAG LINES", "Grab any drawn line and slide it onto its paint. The others stay put."),
    MAGNET("Magnet corners", "DRAG", "Drop each corner roughly; it jumps onto the paint where two lines cross."),
    STICKER("Move the court", "GESTURE", "Grab the whole court like a sticker: drag to aim, pinch for distance, twist to level."),
    DIALS("Camera dials", "SLIDERS", "Never touch the picture: dial in where the phone stands and the court follows."),
    POSTS("Net posts", "TAP", "Tap the top and foot of both net posts. Four taps, all near the middle."),
    FEET("Stand on the corners", "PLAYERS", "Two players stand still on the near corners of the service box; the phone finds their feet."),
}

/** One try in the lab, for comparing the methods on the same picture. */
private class LabTry(val method: String, val share: Double, val touches: Int, val seconds: Double)

/** A part of the screen showing the picture: [centre] in upright picture pixels, [s] screen pixels per picture pixel. */
private class LabView(val rect: Rect, val centre: Offset, val s: Float, val k: Int = -1) {
    fun toScreen(o: Offset) = rect.center + (o - centre) * s
    fun toUpright(o: Offset) = centre + (o - rect.center) / s
}

private val CORNER_NAMES = listOf("near left", "near right", "net side right", "net side left")

// Where the near service box corners usually sit in a picture from behind the baseline, as shares of
// the upright picture: where the tiles, the guide and the magnet rings look first.
private val PRIOR = listOf(Offset(0.10f, 0.83f), Offset(0.90f, 0.83f), Offset(0.73f, 0.62f), Offset(0.27f, 0.61f))

/**
 * Every way of setting the court from the Court Setup Lab, on the empty court filmed a moment ago, so
 * they can be tried side by side on this hall and the best one kept. Trace the lines and Move lines
 * are Drag court's own, so [onUseDrag] opens it on the same picture.
 */
@Composable
internal fun SetupLabDialog(background: GrayFrame, turn: ViewTurn, onSave: (PinnedCourt) -> Unit, onUseDrag: (moving: Boolean) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val full = remember(background) { PinCourt.Picture.of(background) }
    val img = remember(full) { if (full.w > 1200) full.halved() else full }
    val scale = full.w.toDouble() / img.w
    val upright = remember(img, turn) { uprightBitmap(img, scale, turn) }
    val picture = remember(upright) { upright.asImageBitmap() }
    val uw = upright.width.toFloat()
    val uh = upright.height.toFloat()
    fun toUp(p: Pixel): Offset = turn.toView(Pixel(p.u * scale, p.v * scale)).let { Offset(it.x * uw, it.y * uh) }
    fun fromUp(o: Offset): Pixel = turn.toBuffer(Offset(o.x / uw, o.y / uh)).let { Pixel(it.u / scale, it.v / scale) }
    val scope = rememberCoroutineScope()

    var method by remember { mutableStateOf<LabMethod?>(null) }
    var cam by remember { mutableStateOf(PinCourt.startPose(img)) }
    // Taps on the near service box corners, by their place in PinCourt.BOX.
    var corners by remember { mutableStateOf(mapOf<Int, Pixel>()) }
    var step by remember { mutableStateOf(0) }
    var overview by remember { mutableStateOf(false) }
    var looks by remember { mutableStateOf(PRIOR.map { Offset(it.x * uw, it.y * uh) }) }
    var postTaps by remember { mutableStateOf(listOf<Pixel>()) }
    var placed by remember { mutableStateOf(false) }
    var matched by remember { mutableStateOf<PinCourt.Lens?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var verdict by remember { mutableStateOf<PinCourt.Verdict?>(null) }
    var dragAt by remember { mutableStateOf<Pixel?>(null) }
    var touches by remember { mutableStateOf(0) }
    var startedAt by remember { mutableStateOf(0L) }
    var tries by remember { mutableStateOf(listOf<LabTry>()) }

    fun pins() = corners.entries.sortedBy { it.key }.map { (k, at) -> PinCourt.Pin(at, crossing = PinCourt.CROSSINGS.indexOf(PinCourt.BOX[k])) }
    // The court is drawn once placed; moving it by hand starts from a court already on screen.
    val courtShown = placed || method == LabMethod.STICKER || method == LabMethod.DIALS

    // Judging takes a few tens of milliseconds: it runs after the court has settled, not on every step.
    LaunchedEffect(cam, courtShown) {
        if (!courtShown) { verdict = null; return@LaunchedEffect }
        delay(250)
        verdict = withContext(Dispatchers.Default) { PinCourt.judge(img, cam) }
    }

    fun finish(what: String) {
        val m = method ?: return
        val share = PinCourt.judge(img, cam).share
        note = "$what: ${(share * 100).toInt()}% of lines on paint."
        tries = (listOf(LabTry(m.title, share, touches, (android.os.SystemClock.uptimeMillis() - startedAt) / 1000.0)) + tries).take(12)
    }

    // Fits take up to a few seconds: they run off the main thread and their result is applied on it.
    fun work(label: String, job: () -> (() -> Unit)) {
        if (busy != null) return
        busy = label
        scope.launch {
            val apply = runCatching { withContext(Dispatchers.Default) { job() } }.getOrElse { e -> { note = "$label failed: ${e.message}" } }
            apply()
            busy = null
        }
    }

    fun fitCorners(what: String) {
        val now = pins()
        val from = cam
        work("Fitting the court") {
            val c = PinCourt.fromPins(img, from, now, thorough = true).first
            // Four near corners cannot tell lens width from bend; the far half's paint can.
            val m = PinCourt.matchFar(img, c, now)
            ({ cam = m; matched = PinCourt.lensOf(img, m); placed = true; finish(what) })
        }
    }

    fun start(m: LabMethod) {
        method = m
        cam = PinCourt.startPose(img)
        corners = if (m == LabMethod.MAGNET) PRIOR.indices.associateWith { fromUp(Offset(PRIOR[it].x * uw, PRIOR[it].y * uh)) } else emptyMap()
        step = 0
        overview = false
        looks = PRIOR.map { Offset(it.x * uw, it.y * uh) }
        postTaps = emptyList()
        placed = false
        matched = null
        note = null
        touches = 0
        startedAt = android.os.SystemClock.uptimeMillis()
    }

    fun autoCourt() {
        work("Finding the court") {
            val found = PinCourt.findCourt(img) ?: return@work { note = "No court found in this picture. Try another way." }
            ({ cam = found; matched = PinCourt.lensOf(img, found); placed = true; finish("Auto court") })
        }
    }

    fun findFeet() {
        work("Looking for two players") {
            val px = IntArray(img.w * img.h) { i -> img.at((i % img.w).toDouble(), (i / img.w).toDouble()).coerceAtLeast(0).let { g -> (0xFF shl 24) or (g shl 16) or (g shl 8) or g } }
            val bmp = Bitmap.createBitmap(px, img.w, img.h, Bitmap.Config.ARGB_8888)
            val finder = PoseFinder(context)
            val feet = try { finder.find(bmp, 1.0, null).first.mapNotNull { it.feet() } } finally { finder.close() }
            if (feet.size < 2) return@work { note = "Found ${feet.size} of 2 players. Both stand still on the near corners of the service box, then Film again." }
            // The two lowest feet are the ones on the near corners; left and right as the phone is held.
            val two = feet.sortedByDescending { toUp(it).y }.take(2).sortedBy { toUp(it).x }
            val (c, pinsNow) = PinCourt.fromFeet(img, two[0], two[1])
            ({
                corners = mapOf(0 to pinsNow[0].at, 1 to pinsNow[1].at)
                cam = c; matched = PinCourt.lensOf(img, c); placed = true; finish("Court from their feet")
            })
        }
    }

    fun save() {
        val c = cam
        val now = pins()
        val lensNow = matched
        work("Saving") {
            val app = runCatching { PinCourt.toApp(img, c, full.w, full.h) }.getOrElse { e ->
                return@work { note = "This court cannot be saved: ${e.message}. Try Snap to paint, or another way." }
            }
            val court = PinnedCourt(app.corners.map { turn.toView(it) }, app.postTops?.map { turn.toView(it) }, app.bend, PinCourt.judge(img, c).share, stateString(c, now, lensNow))
            ({ onSave(court) })
        }
    }

    val density = LocalDensity.current
    val grab = with(density) { 36.dp.toPx() }
    val labelPaint = remember {
        android.graphics.Paint().apply { color = Palette.Chalk.toArgb(); textSize = with(density) { 13.dp.toPx() }; isAntiAlias = true }
    }

    fun views(w: Float, h: Float): List<LabView> {
        fun cover(a: Float, b: Float) = maxOf(a / uw, b / uh)
        val m = method
        return when {
            m == LabMethod.TILES && !overview -> (0..3).map { k ->
                val x = if (k == 0 || k == 3) 0f else w / 2
                val y = if (k >= 2) 0f else h / 2
                LabView(Rect(x + 2, y + 2, x + w / 2 - 2, y + h / 2 - 2), looks[k], cover(w / 2, h / 2) * 2.8f, k)
            }
            m == LabMethod.GUIDE && step < 4 -> listOf(LabView(Rect(0f, 0f, w, h), looks[step], cover(w, h) * 2.2f, step))
            else -> listOf(LabView(Rect(0f, 0f, w, h), Offset(uw / 2, uh / 2), minOf(w / uw, h / uh)))
        }
    }

    fun DrawScope.courtIn(v: LabView) {
        if (courtShown) for (line in PinCourt.polylines(img, cam)) {
            val path = Path()
            var pen = false
            for (q in line) {
                if (q == null) { pen = false; continue }
                val s = v.toScreen(toUp(q))
                if (pen) path.lineTo(s.x, s.y) else path.moveTo(s.x, s.y)
                pen = true
            }
            drawPath(path, Color.White.copy(alpha = 0.75f), style = Stroke(width = 2.5f))
        }
        if (courtShown) for ((foot, top) in PinCourt.posts(img, cam)) if (foot != null && top != null) {
            drawLine(Color(0xFFFF4AE0), v.toScreen(toUp(foot)), v.toScreen(toUp(top)), strokeWidth = 4f)
        }
        for ((k, at) in corners) {
            val s = v.toScreen(toUp(at))
            drawCircle(Palette.TooClose, 14f, s, style = Stroke(4f))
            drawCircle(Palette.TooClose, 3f, s)
            if (method == LabMethod.MAGNET) drawContext.canvas.nativeCanvas.drawText(CORNER_NAMES[k], s.x + 18f, s.y - 10f, labelPaint)
        }
        for (p in postTaps) drawCircle(Palette.Accent, 8f, v.toScreen(toUp(p)))
    }

    /** The picture, as one view or as magnified ones, with what the chosen way needs under the finger. */
    @Composable
    fun LabPicture(modifier: Modifier) {
        val m = method ?: return
        val gestures = if (m == LabMethod.STICKER) Modifier.pointerInput(m) {
            detectTransformGestures { centroid, pan, zoom, rotation ->
                if (busy != null) return@detectTransformGestures
                val v = views(size.width.toFloat(), size.height.toFloat()).first()
                // The drag is turned into picture pixels first, so it aims the same way however the phone is held.
                val a = fromUp(v.toUpright(centroid))
                val b = fromUp(v.toUpright(centroid + pan))
                var c = cam
                c = c.with(PinCourt.Cam.YAW, c.yaw - (b.u - a.u) / img.w * 1.4)
                c = c.with(PinCourt.Cam.PITCH, c.pitch - (b.v - a.v) / img.w * 1.4)
                if (zoom != 1f) c = c.with(PinCourt.Cam.Y, c.y - ln(zoom.toDouble()) * 3)
                if (rotation != 0f) c = c.with(PinCourt.Cam.ROLL, c.roll + rotation * PI / 180)
                cam = c
                touches++
            }
        } else Modifier.pointerInput(m, overview, step) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (busy != null) return@awaitEachGesture
                val all = views(size.width.toFloat(), size.height.toFloat())
                val v = all.firstOrNull { it.rect.contains(down.position) } ?: return@awaitEachGesture
                // Magnet: the ring nearest the finger, if one is within reach.
                val ring = if (m == LabMethod.MAGNET) corners.entries.minByOrNull { (v.toScreen(toUp(it.value)) - down.position).getDistance() }
                    ?.takeIf { (v.toScreen(toUp(it.value)) - down.position).getDistance() < grab }?.key else null
                down.consume()
                var moved = false
                var last = down.position
                while (true) {
                    val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    if (!moved && (ch.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                    moved = true
                    ch.consume()
                    val d = ch.position - last
                    last = ch.position
                    when {
                        ring != null -> fromUp(v.toUpright(ch.position)).let { corners = corners + (ring to it); dragAt = it }
                        // Tiles and the guide: dragging looks round the magnified view, for a corner off it.
                        v.k >= 0 -> looks = looks.toMutableList().also { it[v.k] = it[v.k] - d / v.s }
                    }
                }
                dragAt = null
                touches++
                if (ring != null) {
                    val dropped = corners[ring] ?: return@awaitEachGesture
                    work("Finding the crossing") {
                        val at = PinCourt.magnetise(img, dropped)
                        ({ corners = corners + (ring to at); if (corners.size == 4) fitCorners("Court from magnet corners") })
                    }
                    return@awaitEachGesture
                }
                if (moved) return@awaitEachGesture
                val p = fromUp(v.toUpright(down.position))
                when {
                    m == LabMethod.TILES && !overview -> {
                        corners = corners + (v.k to p)
                        if (corners.size == 4) { overview = true; fitCorners("Court from four tiles") }
                    }
                    m == LabMethod.GUIDE && step < 4 -> {
                        corners = corners + (step to p)
                        step++
                        if (step == 4) fitCorners("Court from four corners")
                    }
                    m == LabMethod.POSTS && postTaps.size < 4 -> {
                        postTaps = postTaps + p
                        if (postTaps.size == 4) {
                            val taps = postTaps
                            work("Fitting to the posts") { PinCourt.fromPosts(img, taps).let { c -> { cam = c; matched = PinCourt.lensOf(img, c); placed = true; finish("Court from the posts") } } }
                        }
                    }
                }
            }
        }
        Canvas(modifier.then(gestures)) {
            for (v in views(size.width, size.height)) {
                clipRect(v.rect.left, v.rect.top, v.rect.right, v.rect.bottom) {
                    withTransform({
                        translate(v.rect.center.x - v.centre.x * v.s, v.rect.center.y - v.centre.y * v.s)
                        scale(v.s, v.s, pivot = Offset.Zero)
                    }) { drawImage(picture) }
                    courtIn(v)
                    if (v.k >= 0) {
                        // Aim mark in the middle of a magnified view, and which corner it is for.
                        val c = v.rect.center
                        drawLine(Palette.Accent, c - Offset(16f, 0f), c + Offset(16f, 0f), strokeWidth = 2f)
                        drawLine(Palette.Accent, c - Offset(0f, 16f), c + Offset(0f, 16f), strokeWidth = 2f)
                        drawContext.canvas.nativeCanvas.drawText(CORNER_NAMES[v.k], v.rect.left + 12f, v.rect.top + 28f, labelPaint)
                    }
                }
                if (v.k >= 0) drawRect(Palette.Outline, v.rect.topLeft, v.rect.size, style = Stroke(2f))
            }
            // A loupe in the top corner away from the finger: the finger hides the crossing it is placing.
            dragAt?.let { at ->
                val v = views(size.width, size.height).first()
                val s = v.toScreen(toUp(at))
                val r = size.minDimension * 0.2f
                val loupe = LabView(Rect(Offset(if (s.x < size.width / 2) size.width - 2 * r - 8f else 8f, 8f), androidx.compose.ui.geometry.Size(2 * r, 2 * r)), toUp(at), v.s * 3)
                clipRect(loupe.rect.left, loupe.rect.top, loupe.rect.right, loupe.rect.bottom) {
                    withTransform({
                        translate(loupe.rect.center.x - loupe.centre.x * loupe.s, loupe.rect.center.y - loupe.centre.y * loupe.s)
                        scale(loupe.s, loupe.s, pivot = Offset.Zero)
                    }) { drawImage(picture) }
                }
                drawRect(Palette.Accent, loupe.rect.topLeft, loupe.rect.size, style = Stroke(3f))
                drawLine(Palette.TooClose, loupe.rect.center - Offset(14f, 0f), loupe.rect.center + Offset(14f, 0f), strokeWidth = 2f)
                drawLine(Palette.TooClose, loupe.rect.center - Offset(0f, 14f), loupe.rect.center + Offset(0f, 14f), strokeWidth = 2f)
            }
        }
    }

    @Composable
    fun Dial(label: String, value: Double, range: ClosedFloatingPointRange<Float>, show: String, set: (Double) -> Unit) {
        Column {
            Text("$label  $show", color = Palette.Chalk, style = MaterialTheme.typography.bodySmall)
            Slider(
                value = value.toFloat().coerceIn(range),
                onValueChange = { set(it.toDouble()) },
                onValueChangeFinished = { touches++ },
                valueRange = range,
                colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.AccentDeep, inactiveTrackColor = Palette.Outline),
            )
        }
    }

    @Composable
    fun Controls(modifier: Modifier) {
        val m = method ?: return
        val d = PI / 180
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionHeader(m.title, Modifier.weight(1f))
                Text("All ways", color = Palette.Accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable { method = null }.padding(8.dp))
            }
            PrimaryButton("Auto court", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = { autoCourt() })
            SupportingText(
                when (m) {
                    LabMethod.TILES -> if (overview) "The whole court from your four taps. Not right? Start over and tap closer." else "Tap the crossing in each tile (${corners.size} of 4). Drag inside a tile to look round if its corner is off it."
                    LabMethod.GUIDE -> if (step < 4) "Tap the ${CORNER_NAMES[step]} corner of the service box (${step + 1} of 4). Drag to look round if it is off the screen." else "The court from your four corners."
                    LabMethod.MAGNET -> "Drag each yellow ring near its corner and let go: it jumps onto the crossing. The court follows once all four are down."
                    LabMethod.STICKER -> "Drag the picture to aim the court, pinch to move it nearer or further, twist with two fingers to level it. Snap to paint finishes it."
                    LabMethod.DIALS -> "Set where the phone stands; the court redraws as you go. Snap to paint finishes it."
                    LabMethod.POSTS -> "Tap the top, then the foot, of the left net post, then the same on the right (${postTaps.size} of 4)."
                    LabMethod.FEET -> "Two players stood still on the near corners of the service box while the picture was filmed. Tap Find their feet."
                    else -> m.line
                },
            )
            when (m) {
                LabMethod.DIALS -> {
                    Dial("Height", cam.z, 0.5f..3f, "%.2f m".format(cam.z)) { cam = cam.with(PinCourt.Cam.Z, it) }
                    Dial("Behind the line", -cam.y, 0.2f..8f, "%.2f m".format(-cam.y)) { cam = cam.with(PinCourt.Cam.Y, -it) }
                    Dial("Across", cam.x, -2f..8.1f, "%.2f m".format(cam.x)) { cam = cam.with(PinCourt.Cam.X, it) }
                    Dial("Tilt down", cam.pitch / d, 0f..30f, "%.1f°".format(cam.pitch / d)) { cam = cam.with(PinCourt.Cam.PITCH, it * d) }
                    Dial("Turn", cam.yaw / d, -30f..30f, "%.1f°".format(cam.yaw / d)) { cam = cam.with(PinCourt.Cam.YAW, it * d) }
                    Dial("Level", cam.roll / d, -10f..10f, "%.1f°".format(cam.roll / d)) { cam = cam.with(PinCourt.Cam.ROLL, it * d) }
                }
                LabMethod.STICKER -> Dial("Height", cam.z, 0.5f..3f, "%.2f m".format(cam.z)) { cam = cam.with(PinCourt.Cam.Z, it) }
                LabMethod.FEET -> PrimaryButton("Find their feet", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = { findFeet() })
                LabMethod.POSTS -> if (postTaps.isNotEmpty() && postTaps.size < 4) SecondaryButton("Undo tap", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = { postTaps = postTaps.dropLast(1) })
                else -> {}
            }
            Text(
                busy?.let { "$it…" } ?: verdict?.let { "${(it.share * 100).toInt()}% of lines on paint (slid off: ${(it.off * 100).toInt()}%). ${PinCourt.describe(cam)}." } ?: "",
                color = if (busy != null) Palette.Accent else Palette.Chalk,
                style = MaterialTheme.typography.bodyMedium,
            )
            note?.let { Text(it, color = Palette.Muted, style = MaterialTheme.typography.bodySmall) }
            if (courtShown) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Snap to paint", enabled = busy == null, modifier = Modifier.weight(1f), onClick = {
                    val from = cam
                    val now = pins()
                    val held = matched == null
                    work("Snapping to the paint") { PinCourt.snapKeepingLens(img, from, now, lensHeld = held).let { c -> { cam = c; placed = true; finish("${m.title}, snapped") } } }
                })
                SecondaryButton("Start over", enabled = busy == null, modifier = Modifier.weight(1f), onClick = { start(m) })
            }
            PrimaryButton("Save court", enabled = busy == null && courtShown, modifier = Modifier.fillMaxWidth(), onClick = { save() })
            SecondaryButton("Cancel", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = onCancel)
            if (tries.isNotEmpty()) {
                SectionHeader("Tried on this picture")
                tries.forEach { t ->
                    Text(
                        "${t.method}: ${(t.share * 100).toInt()}% on paint, ${t.touches} touches, ${t.seconds.toInt()} s",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    /** All nine ways at once, as an even grid that fits the screen: none is hidden below a scroll. */
    @Composable
    fun Picker(modifier: Modifier, wide: Boolean) {
        val cols = if (wide) 3 else 2
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader("Set up new court (lab): pick a way")
            LabMethod.entries.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { m ->
                        Panel(
                            Modifier.weight(1f).fillMaxHeight().clickable {
                                if (m == LabMethod.TRACE || m == LabMethod.LINES) onUseDrag(m == LabMethod.LINES) else start(m)
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            spacing = 2.dp,
                        ) {
                            Text(m.tag, color = Palette.Accent, style = CourtType.eyebrow, maxLines = 1)
                            Text(m.title, color = Palette.Chalk, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(m.line, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    // An odd last row keeps its cards the same width as the rest.
                    repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                }
            }
            SecondaryButton("Cancel", modifier = Modifier.fillMaxWidth(), onClick = onCancel)
        }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Ground).padding(12.dp)) {
            if (method == null) {
                Picker(Modifier.fillMaxSize(), wide = maxWidth > maxHeight)
                return@BoxWithConstraints
            }
            val ratio = uw / uh
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        LabPicture(Modifier.aspectRatio(ratio))
                    }
                    Controls(Modifier.width(260.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Fixed shares: the controls scroll in theirs, so a long list of dials cannot squeeze the picture away.
                    Box(Modifier.fillMaxWidth().weight(0.55f), contentAlignment = Alignment.Center) {
                        LabPicture(Modifier.aspectRatio(ratio))
                    }
                    Controls(Modifier.fillMaxWidth().weight(0.45f).verticalScroll(rememberScrollState()))
                }
            }
        }
    }
}
