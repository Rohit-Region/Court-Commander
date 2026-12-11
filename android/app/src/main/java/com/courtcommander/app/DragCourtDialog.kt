package com.courtcommander.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.PinCourt
import com.courtcommander.court.Pixel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** A court set by dragging, ready for the Play screen: corners and post tops as view fractions. */
internal class PinnedCourt(val outer: List<Offset>, val postTops: List<Offset>?, val bend: Double, val share: Double, val state: String)

/**
 * Set the court on the empty court filmed a moment ago. First by tracing: a finger runs along four
 * painted lines on the near half, no exact point needed, and the far half is then fitted to its
 * paint. Corners can then be dragged onto their crossings to fine-tune. Fitting runs on a half-size
 * picture, the size the lens figures were measured on.
 */
@Composable
internal fun DragCourtDialog(
    background: GrayFrame, turn: ViewTurn, restore: String?, onSave: (PinnedCourt) -> Unit, onCancel: () -> Unit,
    /** Opened from the setup lab: Move lines first instead of tracing, and a way back to every way. */
    startMoving: Boolean = false,
    onAllWays: (() -> Unit)? = null,
) {
    val full = remember(background) { PinCourt.Picture.of(background) }
    val img = remember(full) { if (full.w > 1200) full.halved() else full }
    val scale = full.w.toDouble() / img.w
    val upright = remember(img, turn) { uprightBitmap(img, scale, turn) }
    val scope = rememberCoroutineScope()

    val start = remember { restoreState(restore, img) ?: seed(img) }
    var cam by remember { mutableStateOf(start.first) }
    var pins by remember { mutableStateOf(start.second) }
    // The lens Match far side fitted, held while near pins move again so the far half stays matched.
    var matched by remember { mutableStateOf(start.third) }
    var busy by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var verdict by remember { mutableStateOf(PinCourt.judge(img, cam)) }
    var dragAt by remember { mutableStateOf<Pixel?>(null) }
    // Tracing first, unless a court pinned before is being reopened.
    var tracing by remember { mutableStateOf(restore == null || start.second.any { it.traced != null }) }
    // A court traced before comes back as its lines, each one's held points standing for its stroke.
    var strokes by remember {
        mutableStateOf(PinCourt.TRACE.mapNotNull { (seg, _) -> start.second.filter { it.traced?.seg == seg }.takeIf { it.isNotEmpty() }?.let { seg to it.map { p -> p.at } } })
    }
    var strokeNow by remember { mutableStateOf<List<Pixel>?>(null) }
    // Move lines: a whole drawn line dragged onto its paint, and what each drag replaced, for undo.
    var moving by remember { mutableStateOf(false) }
    var grabbed by remember { mutableStateOf<Int?>(null) }
    var moves by remember { mutableStateOf(listOf<Triple<PinCourt.Cam, List<PinCourt.Pin>, List<Pair<Int, List<Pixel>>>>>()) }
    // Whether a court has been fitted to what was placed, so Save has something to save.
    var placed by remember { mutableStateOf(restore != null && start.second.isNotEmpty()) }

    fun lens() = matched ?: PinCourt.RAZR_HALF
    fun crossingPins() = pins.count { !it.onLine }
    // Fits take up to a few seconds: they run off the main thread and their result is applied on it.
    fun work(label: String, job: () -> (() -> Unit)) {
        if (busy != null) return
        busy = label
        scope.launch {
            val apply = withContext(Dispatchers.Default) { job() }
            apply()
            verdict = withContext(Dispatchers.Default) { PinCourt.judge(img, cam) }
            busy = null
        }
    }

    /**
     * Into Move lines from whatever court is drawn. The four near lines are held where they are drawn,
     * so moving one leaves the others put; a court only guessed so far keeps nothing else, as its
     * corner pins are guesses too.
     */
    /**
     * The sidelines held past the net too, once the far half has been fitted to its paint. Until then
     * the far half is a guess, and holding it would pin the court there.
     */
    fun holdFar() {
        pins = pins + PinCourt.TRACE.map { it.first }.filter { PinCourt.isLong(it) }.flatMap { seg ->
            PinCourt.holdLine(img, cam, pins, seg, far = true).filter { h -> pins.none { it === h } }
        }
    }
    fun toMoving() {
        val base = if (placed) pins else emptyList()
        pins = base + PinCourt.TRACE.flatMap { (seg, _) ->
            if (base.any { it.onLine && it.along().let { m -> m.seg == seg && m.t < 0.5 } }) emptyList() else PinCourt.holdLine(img, cam, emptyList(), seg)
        }
        if (placed) holdFar()
        tracing = false
        moving = true
        moves = emptyList()
        note = if (placed) null else "Start with a line nearest you, then the far ones."
    }
    /** The court from the lines traced so far: three are enough, four are better. */
    fun fitTrace() {
        val now = strokes.flatMap { (seg, pts) -> PinCourt.tracedPins(seg, pts) }
        pins = now
        if (strokes.size < 3) return
        work("Fitting your lines") {
            val c = PinCourt.fromTrace(img, now)
            ({
                cam = c; matched = PinCourt.lensOf(img, c); placed = true
                // With every line traced, what is left is setting any line that missed its paint.
                if (strokes.size == PinCourt.TRACE.size) toMoving()
                note = "Court fitted to your lines, far side matched to its paint. A line off its paint? Drag it in Move lines."
            })
        }
    }
    /**
     * The court found from the picture alone, far side matched, then into Move lines with its four
     * near lines held where it put them, for any line still off its paint.
     */
    fun autoCourt() {
        work("Finding the court") {
            val found = PinCourt.findCourt(img) ?: return@work { note = "No court found in this picture. Trace the lines instead." }
            val near = PinCourt.TRACE.flatMap { (seg, _) -> PinCourt.holdLine(img, found, emptyList(), seg) }
            val c = PinCourt.matchFar(img, found, near)
            ({
                cam = c; matched = PinCourt.lensOf(img, c); placed = true
                pins = PinCourt.TRACE.flatMap { (seg, _) -> PinCourt.holdLine(img, c, emptyList(), seg) }
                strokes = emptyList()
                toMoving()
                note = "Court found. Check each line sits on its paint; drag any that doesn't, then Save."
            })
        }
    }
    /** Leaves tracing for dragging corners, starting from the court the lines gave. */
    fun toCorners() {
        tracing = false
        moving = false
        val cs = PinCourt.crossings(img, cam)
        pins = listOf(0.0 to 0.76, PinCourt.W to 0.76, PinCourt.W to 4.72, 0.0 to 4.72).mapNotNull { c ->
            val i = PinCourt.CROSSINGS.indexOf(c)
            cs[i]?.let { PinCourt.Pin(it, crossing = i) }
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { if (startMoving) toMoving() }
    val density = LocalDensity.current
    val grab = with(density) { 30.dp.toPx() }
    // Shown on first opening; reopened from a saved court it stays out of the way until asked for.
    var help by remember { mutableStateOf(restore == null) }

    /** The empty court with the court drawn on it: dragged, never scrolled. */
    @Composable
    fun CourtPicture(modifier: Modifier) {
        Box(modifier) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(img, turn) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val box = Size(size.width.toFloat(), size.height.toFloat())
                        fun toPic(o: Offset): Pixel = turn.toBuffer(Offset(o.x / box.width, o.y / box.height)).let { Pixel(it.u / scale, it.v / scale) }
                        fun toScreen(p: Pixel): Offset = turn.toView(Pixel(p.u * scale, p.v * scale)).let { Offset(it.x * box.width, it.y * box.height) }
                        if (busy != null) return@awaitEachGesture
                        if (moving) {
                            // Every drawn line within a finger's width, with which way it runs there and, for a
                            // sideline, which half was touched. Where lines cross, the first movement settles
                            // which one moves: a line is dragged across itself, never along it.
                            class Near(val seg: Int, val d: Float, val dir: Offset, val far: Boolean)
                            val near = PinCourt.polylines(img, cam).mapIndexedNotNull { k, line ->
                                // Points before the first gap run from the line's start, so their index says how far along they are.
                                val gap = line.indexOf(null).let { if (it < 0) line.size else it }
                                var best: Near? = null
                                line.forEachIndexed { i, q ->
                                    if (q == null) return@forEachIndexed
                                    val d = (toScreen(q) - down.position).getDistance()
                                    val a = line.getOrNull(i - 1) ?: q
                                    val b = line.getOrNull(i + 1) ?: q
                                    if (d < grab && d < (best?.d ?: Float.MAX_VALUE) && a !== b) best = Near(k, d, toScreen(b) - toScreen(a), i < gap && i / 64.0 >= 0.5)
                                }
                                best
                            }
                            if (near.isEmpty()) return@awaitEachGesture
                            down.consume()
                            var pick: Near? = null
                            var pickedAt = down.position
                            while (pick == null) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if (!ch.pressed) return@awaitEachGesture
                                ch.consume()
                                val mv = ch.position - down.position
                                if (mv.getDistance() < viewConfiguration.touchSlop) continue
                                // Across the line counts fully, along it not at all; a nearer line wins a close call.
                                fun across(c: Near) = abs(c.dir.x * mv.y - c.dir.y * mv.x) / (c.dir.getDistance() * mv.getDistance()) - c.d / (grab * 7)
                                pick = near.maxBy { across(it) }
                                pickedAt = ch.position
                            }
                            val seg = pick.seg
                            val far = pick.far
                            moves = moves + Triple(cam, pins, strokes)
                            grabbed = seg
                            val held = matched ?: PinCourt.RAZR_HALF
                            var last = toPic(down.position)
                            var first = true
                            while (true) {
                                // The movement that picked the line is applied before waiting for more.
                                val ch = if (first) null else awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                first = false
                                if (ch != null && !ch.pressed) break
                                ch?.consume()
                                val at = toPic(ch?.position ?: pickedAt)
                                val du = at.u - last.u
                                val dv = at.v - last.v
                                last = at
                                pins = PinCourt.moveLine(img, cam, pins, seg, du, dv, far)
                                // The traced stroke goes with its line, so what is drawn is what is held.
                                strokes = strokes.map { (k, pts) -> if (k == seg && !(far && PinCourt.isLong(seg))) k to pts.map { Pixel(it.u + du, it.v + dv) } else k to pts }
                                cam = PinCourt.fromPins(img, cam, pins, lens = held).first
                            }
                            grabbed = null
                            val now = pins
                            val from0 = cam
                            work("Fitting") {
                                val c = PinCourt.fromPins(img, from0, now, thorough = true, lens = held).first
                                ({ cam = c; matched = PinCourt.lensOf(img, c); placed = true })
                            }
                            return@awaitEachGesture
                        }
                        if (tracing) {
                            if (strokes.size >= PinCourt.TRACE.size) return@awaitEachGesture
                            down.consume()
                            var pts = listOf(toPic(down.position))
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) break
                                ch.consume()
                                pts = pts + toPic(ch.position)
                                strokeNow = pts
                            }
                            strokeNow = null
                            // A tap or a twitch is not a line.
                            if (pts.size >= 4) {
                                strokes = strokes + (PinCourt.TRACE[strokes.size].first to pts)
                                fitTrace()
                            }
                            return@awaitEachGesture
                        }
                        // The nearest handle under the finger: a pin, else a crossing, else a line middle.
                        val pinHit = pins.withIndex().minByOrNull { (_, p) -> (toScreen(p.at) - down.position).getDistance() }
                            ?.takeIf { (toScreen(it.value.at) - down.position).getDistance() < grab }
                        var index = pinHit?.index ?: -1
                        if (index < 0) {
                            val cross = PinCourt.crossings(img, cam).withIndex().filter { it.value != null }
                                .minByOrNull { (toScreen(it.value!!) - down.position).getDistance() }
                                ?.takeIf { (toScreen(it.value!!) - down.position).getDistance() < grab }
                            val mid = PinCourt.mids(img, cam).withIndex().filter { it.value != null }
                                .minByOrNull { (toScreen(it.value!!) - down.position).getDistance() }
                                ?.takeIf { (toScreen(it.value!!) - down.position).getDistance() < grab }
                            val pin = when {
                                cross != null -> PinCourt.Pin(cross.value!!, crossing = cross.index)
                                mid != null -> PinCourt.Pin(mid.value!!, mid = mid.index)
                                else -> null
                            } ?: return@awaitEachGesture
                            pins = pins + pin
                            index = pins.lastIndex
                        }
                        down.consume()
                        var moved = false
                        val from = down.position
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            if (!moved && (ch.position - from).getDistance() < viewConfiguration.touchSlop) continue
                            moved = true
                            ch.consume()
                            val at = toPic(ch.position)
                            pins = pins.toMutableList().also { it[index] = it[index].copy(at = at) }
                            dragAt = at
                            if (crossingPins() >= 4) cam = PinCourt.fromPins(img, cam, pins, index, lens = lens()).first
                        }
                        dragAt = null
                        if (!moved) {
                            // A tap on a pin lets it go; a tap on a free handle pins nothing.
                            pins = pins.filterIndexed { i, _ -> i != index }
                            if (pinHit == null) return@awaitEachGesture
                        }
                        if (crossingPins() >= 4) {
                            val now = pins
                            val from0 = cam
                            val held = lens()
                            work("Fitting") { PinCourt.fromPins(img, from0, now, thorough = true, lens = held).first.let { c -> { cam = c; placed = true } } }
                        }
                    }
                },
            ) {
                fun toScreen(p: Pixel): Offset = turn.toView(Pixel(p.u * scale, p.v * scale)).let { Offset(it.x * size.width, it.y * size.height) }
                drawImage(upright.asImageBitmap(), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                // While tracing, the court shows only once the lines have placed it: a guessed court would mislead the finger.
                val showCourt = !tracing || placed
                if (showCourt) for (line in PinCourt.polylines(img, cam)) {
                    val path = Path()
                    var pen = false
                    for (q in line) {
                        if (q == null) { pen = false; continue }
                        val s = toScreen(q)
                        if (pen) path.lineTo(s.x, s.y) else path.moveTo(s.x, s.y)
                        pen = true
                    }
                    drawPath(path, Color.White.copy(alpha = 0.7f), style = Stroke(width = 2f))
                }
                grabbed?.let { k ->
                    val path = Path()
                    var pen = false
                    for (q in PinCourt.polylines(img, cam)[k]) {
                        if (q == null) { pen = false; continue }
                        val sp = toScreen(q)
                        if (pen) path.lineTo(sp.x, sp.y) else path.moveTo(sp.x, sp.y)
                        pen = true
                    }
                    drawPath(path, Palette.Accent, style = Stroke(width = 5f))
                }
                if (showCourt) for ((foot, top) in PinCourt.posts(img, cam)) if (foot != null && top != null) {
                    drawLine(Color(0xFFFF4AE0), toScreen(foot), toScreen(top), strokeWidth = 4f)
                }
                // Lines traced, and the one under the finger.
                for (pts in strokes.map { it.second } + listOfNotNull(strokeNow)) {
                    val path = Path()
                    pts.forEachIndexed { k, q -> val sp = toScreen(q); if (k == 0) path.moveTo(sp.x, sp.y) else path.lineTo(sp.x, sp.y) }
                    drawPath(path, Palette.TooClose, style = Stroke(width = 6f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
                if (tracing || moving) return@Canvas
                val pinnedCross = pins.filter { !it.onLine }.map { it.crossing }.toSet()
                val pinnedMid = pins.filter { it.mid >= 0 }.map { it.mid }.toSet()
                PinCourt.crossings(img, cam).forEachIndexed { i, q -> if (q != null && i !in pinnedCross) drawCircle(Color.White, 7f, toScreen(q), style = Stroke(2.5f)) }
                PinCourt.mids(img, cam).forEachIndexed { i, q ->
                    if (q != null && i !in pinnedMid) toScreen(q).let { drawRect(Color.White, it - Offset(5f, 5f), Size(10f, 10f), style = Stroke(2f)) }
                }
                for (p in pins.filter { it.traced == null }) {
                    val s = toScreen(p.at)
                    if (p.onLine) drawRect(Palette.TooClose, s - Offset(7f, 7f), Size(14f, 14f))
                    else drawCircle(Palette.TooClose, 9f, s)
                }
                // A loupe in the corner away from the finger: the finger hides the crossing it is placing.
                dragAt?.let { at ->
                    val s = toScreen(at)
                    val r = size.minDimension * 0.22f
                    val centre = Offset(if (s.x < size.width / 2) size.width - r - 8f else r + 8f, r + 8f)
                    val zoom = 3f
                    val bx = s.x / size.width * upright.width
                    val by = s.y / size.height * upright.height
                    val half = (r / zoom * upright.width / size.width)
                    clipRect(centre.x - r, centre.y - r, centre.x + r, centre.y + r) {
                        drawImage(
                            upright.asImageBitmap(),
                            srcOffset = IntOffset((bx - half).toInt(), (by - half).toInt()),
                            srcSize = IntSize((2 * half).toInt().coerceAtLeast(1), (2 * half).toInt().coerceAtLeast(1)),
                            dstOffset = IntOffset((centre.x - r).toInt(), (centre.y - r).toInt()),
                            dstSize = IntSize((2 * r).toInt(), (2 * r).toInt()),
                        )
                    }
                    drawRect(Palette.Accent, Offset(centre.x - r, centre.y - r), Size(2 * r, 2 * r), style = Stroke(3f))
                    drawLine(Palette.TooClose, centre - Offset(14f, 0f), centre + Offset(14f, 0f), strokeWidth = 2f)
                    drawLine(Palette.TooClose, centre - Offset(0f, 14f), centre + Offset(0f, 14f), strokeWidth = 2f)
                }
            }
        }
    }

    @Composable
    fun Heading() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader(if (tracing) "Trace the lines" else if (moving) "Move lines" else "Fine-tune corners", Modifier.weight(1f))
            onAllWays?.let { back ->
                Text("All ways", color = Palette.Accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable(enabled = busy == null) { back() }.padding(8.dp))
            }
            Text(
                if (help) "Hide help" else "How",
                color = Palette.Accent,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable { help = !help }.padding(8.dp),
            )
        }
        if (help) SupportingText(
            "Auto court finds the court in the picture by itself; you only drag a line it got wrong. Or set it by hand: " +
            if (tracing) "Run a finger along each line it asks for, on your side of the net. You don't need to hit the corners: anywhere on the line counts. " +
                "After three lines the court is fitted and the far side matched to its paint; the fourth makes it surer."
            else if (moving) "Put a finger on any drawn line that is off its paint (a sideline, a back line, a service line) and drag it across onto the paint. " +
                "The whole line moves, the lines you have not touched stay where they are, and the court refits round them."
            else "Drag the four white dots nearest you onto the crossings they belong on; each one you place turns yellow. " +
                "When your side sits on the paint, tap Match far side: your pins stay put and the far half is fitted to its paint. " +
                "Tap a yellow pin without moving it to let it go. Squares sit on line middles, for the centre line and the side boxes.",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Trace", selected = tracing, onClick = { if (!tracing) { tracing = true; moving = false; strokes = emptyList(); pins = emptyList(); placed = false; moves = emptyList(); note = null } })
            ChoiceChip("Move lines", selected = moving, onClick = { if (!moving) toMoving() })
            ChoiceChip("Corners", selected = !tracing && !moving, onClick = { if (tracing || moving) toCorners() })
        }
    }

    /** Status, then the buttons; [landscape] stacks them in the narrow side column. */
    @Composable
    fun Controls(landscape: Boolean, modifier: Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Auto court", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = { autoCourt() })
            if (moving) {
                Text("Drag any line onto its paint.", color = Palette.Chalk, style = MaterialTheme.typography.bodyMedium)
                if (moves.isNotEmpty()) SecondaryButton("Undo last move", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = {
                    val (c, p, st) = moves.last()
                    moves = moves.dropLast(1)
                    cam = c; pins = p; strokes = st
                    verdict = PinCourt.judge(img, cam)
                })
            }
            if (tracing) {
                // One bar per line: done, the one asked for now, still to come.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PinCourt.TRACE.indices.forEach { k ->
                        Box(
                            Modifier.weight(1f).height(6.dp).background(
                                when { k < strokes.size -> Palette.TooClose; k == strokes.size -> Palette.Accent; else -> Palette.Raised },
                                RoundedCornerShape(3.dp),
                            ),
                        )
                    }
                }
                Text(
                    PinCourt.TRACE.getOrNull(strokes.size)?.let { "Trace ${it.second}." + if (strokes.size >= 3) " Or stop here: three lines are enough." else "" }
                        ?: "All four lines traced.",
                    color = Palette.Chalk,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (strokes.isNotEmpty()) SecondaryButton("Undo last line", enabled = busy == null, modifier = Modifier.fillMaxWidth(), onClick = {
                    strokes = strokes.dropLast(1)
                    placed = false
                    fitTrace()
                })
            }
            if (!tracing || placed || busy != null) Text(
                busy?.let { "$it…" } ?: buildString {
                    append("${(verdict.share * 100).toInt()}% of lines on paint (slid off: ${(verdict.off * 100).toInt()}%). ")
                    val parts = listOfNotNull(
                        if (tracing || moving) "${strokes.size} lines traced".takeIf { strokes.isNotEmpty() || tracing } else "${pins.size} pinned",
                        "far side matched".takeIf { matched != null },
                    )
                    if (parts.isNotEmpty()) append(parts.joinToString(" · ", postfix = ". "))
                    append(PinCourt.describe(cam))
                    append(".")
                },
                color = if (busy != null) Palette.Accent else Palette.Chalk,
                style = MaterialTheme.typography.bodyMedium,
            )
            note?.let { Text(it, color = Palette.Muted, style = MaterialTheme.typography.bodySmall) }
            ButtonPair(stacked = landscape) { m ->
                PrimaryButton("Match far side", enabled = busy == null, modifier = m, onClick = {
                    if (!placed && crossingPins() < 4) { note = if (tracing) "Trace three lines first." else "Pin your four near corners first, then match the far side."; return@PrimaryButton }
                    val before = verdict.share
                    val now = pins
                    val from0 = cam
                    work("Matching the far side") {
                        val c = PinCourt.matchFar(img, from0, now)
                        ({ cam = c; matched = PinCourt.lensOf(img, c); if (moving) holdFar() })
                    }
                    note = "Far side matched from ${(before * 100).toInt()}% on paint; your pins held in place."
                })
                SecondaryButton("Snap to paint", enabled = busy == null, modifier = m, onClick = {
                    val now = pins
                    val from0 = cam
                    work("Snapping to the paint") {
                        val c = PinCourt.snapKeepingLens(img, from0, now, lensHeld = true)
                        // The pins follow the snapped court, so a later drag starts from it.
                        val cs = PinCourt.crossings(img, c)
                        val ms = PinCourt.mids(img, c)
                        val moved = now.map { p ->
                            val at = when {
                                p.traced != null -> p.along().let { t -> PinCourt.midPoint(t).let { (x, y) -> PinCourt.project(img, c, x, y) } }
                                p.onLine -> ms[p.mid]
                                else -> cs[p.crossing]
                            }
                            p.copy(at = at ?: p.at)
                        }
                        ({ cam = c; pins = moved })
                    }
                    note = null
                })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Start over", enabled = busy == null, modifier = Modifier.weight(1f), onClick = {
                    seed(img).let { cam = it.first; pins = if (tracing) emptyList() else it.second; matched = null }
                    strokes = emptyList()
                    placed = false
                    verdict = PinCourt.judge(img, cam)
                    note = null
                    if (moving) toMoving()
                })
                SecondaryButton("Cancel", enabled = busy == null, modifier = Modifier.weight(1f), onClick = onCancel)
            }
            PrimaryButton("Save court", enabled = busy == null && placed, modifier = Modifier.fillMaxWidth(), onClick = {
                val c = cam
                val now = pins
                val lensNow = matched
                work("Saving") {
                    val app = runCatching { PinCourt.toApp(img, c, full.w, full.h) }.getOrElse { e ->
                        return@work { note = "This court cannot be saved: ${e.message}. Check the pins sit on their crossings, then try again." }
                    }
                    val court = PinnedCourt(
                        app.corners.map { turn.toView(it) },
                        app.postTops?.map { turn.toView(it) },
                        app.bend,
                        PinCourt.judge(img, c).share,
                        stateString(c, now, lensNow),
                    )
                    ({ onSave(court) })
                }
            })
        }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Ground).padding(12.dp)) {
            val ratio = upright.width.toFloat() / upright.height
            // The phone on its tripod is usually on its side: the picture then takes the full height on
            // the left and the controls a column beside it, rather than a sliver of picture above them.
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        CourtPicture(Modifier.aspectRatio(ratio))
                    }
                    Column(Modifier.width(SIDE_PANEL).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Heading()
                        Controls(landscape = true, modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()))
                    }
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Heading()
                    Box(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.Center) {
                        CourtPicture(Modifier.aspectRatio(ratio))
                    }
                    Controls(landscape = false, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
                }
            }
        }
    }
}

/** Two buttons side by side, or one above the other where the column is too narrow for both labels. */
@Composable
private fun ButtonPair(stacked: Boolean, content: @Composable (Modifier) -> Unit) {
    if (stacked) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content(Modifier.fillMaxWidth()) }
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content(Modifier.weight(1f)) }
}

// Wide enough for two short buttons side by side, narrow enough to leave the picture most of a phone's width.
private val SIDE_PANEL = 260.dp

/** The near service box corners, pinned where a camera behind the baseline usually sees them. */
private fun seed(img: PinCourt.Picture): Triple<PinCourt.Cam, List<PinCourt.Pin>, PinCourt.Lens?> {
    val cam = PinCourt.startPose(img)
    val at = PinCourt.crossings(img, cam)
    val pins = listOf(0.0 to 0.76, PinCourt.W to 0.76, PinCourt.W to 4.72, 0.0 to 4.72).mapNotNull { c ->
        val i = PinCourt.CROSSINGS.indexOf(c)
        at[i]?.let { PinCourt.Pin(it, crossing = i) }
    }
    return Triple(cam, pins, null)
}

/** Camera, pins and matched lens as one line, so the screen reopens on the court as it was left. */
internal fun stateString(cam: PinCourt.Cam, pins: List<PinCourt.Pin>, lens: PinCourt.Lens?): String =
    listOf(
        cam.v.joinToString(","),
        pins.joinToString("|") { p ->
            val t = p.traced
            when {
                t != null -> "t,${t.seg},${t.t},${p.at.u},${p.at.v}"
                p.onLine -> "m,${p.mid},${p.at.u},${p.at.v}"
                else -> "c,${p.crossing},${p.at.u},${p.at.v}"
            }
        },
        lens?.let { "${it.f},${it.k1},${it.k2},${it.ox},${it.oy}" } ?: "",
    ).joinToString(";")

private fun restoreState(s: String?, img: PinCourt.Picture): Triple<PinCourt.Cam, List<PinCourt.Pin>, PinCourt.Lens?>? = runCatching {
    val (c, p, l) = s!!.split(";")
    val cam = PinCourt.Cam(c.split(",").map { it.toDouble() }.toDoubleArray())
    require(cam.v.size == 11)
    val pins = p.split("|").filter { it.isNotBlank() }.map { q ->
        val f = q.split(",")
        val at = Pixel(f[2].toDouble(), f[3].toDouble())
        when (f[0]) {
            "t" -> PinCourt.Pin(Pixel(f[3].toDouble(), f[4].toDouble()), traced = PinCourt.Mid(f[1].toInt(), f[2].toDouble()))
            "m" -> PinCourt.Pin(at, mid = f[1].toInt())
            else -> PinCourt.Pin(at, crossing = f[1].toInt())
        }
    }
    val lens = l.takeIf { it.isNotBlank() }?.split(",")?.map { it.toDouble() }?.let { PinCourt.Lens(it[0], it[1], it[2], it[3], it[4]) }
    require(pins.all { it.at.u in -img.w.toDouble()..2.0 * img.w && it.at.v in -img.h.toDouble()..2.0 * img.h })
    Triple(cam, pins, lens)
}.getOrNull()

/** The picture as the phone is held, at the fitting size. */
internal fun uprightBitmap(img: PinCourt.Picture, scale: Double, turn: ViewTurn): Bitmap {
    val w = if (turn.quarter) img.h else img.w
    val h = if (turn.quarter) img.w else img.h
    val px = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val b = turn.toBuffer(Offset((x + 0.5f) / w, (y + 0.5f) / h))
        val g = img.at(b.u / scale, b.v / scale).coerceAtLeast(0)
        px[y * w + x] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}
