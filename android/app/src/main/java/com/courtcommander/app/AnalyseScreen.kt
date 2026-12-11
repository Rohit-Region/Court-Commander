package com.courtcommander.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Line calls and 3D replays for a video filmed earlier: pick it, place the four
 * court corners on the empty court built from it, and every rally in it is
 * called the way Automatic rallies are.
 */
@Composable
fun AnalyseScreen() {
    val context = LocalContext.current
    val stage = VideoImport.stage
    var past by remember { mutableStateOf<List<VideoImport.Past>>(emptyList()) }
    var opened by remember { mutableStateOf<Pair<VideoImport.Past, Int>?>(null) }
    var openedShot by remember { mutableStateOf<Pair<VideoImport.Past, Int>?>(null) }
    var opened3D by remember { mutableStateOf<Pair<VideoImport.Past, Int>?>(null) }
    // Bumped when a correction rewrites a story, so the screens read it again.
    var edits by remember { mutableStateOf(0) }
    LaunchedEffect(stage, VideoImport.found, edits) {
        past = withContext(Dispatchers.IO) { VideoImport.list(context) }
        // An open rally follows its video's fresh reading, at the same place.
        openedShot = openedShot?.let { (p, i) -> (past.firstOrNull { it.dir == p.dir } ?: p) to i }
        opened3D = opened3D?.let { (p, i) -> (past.firstOrNull { it.dir == p.dir } ?: p) to i }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) VideoImport.start(context, uri)
    }

    val job = VideoImport.job
    val open = opened
    val shot = openedShot
    val arcs = opened3D
    when {
        stage == VideoImport.Stage.CORNERS && job != null -> CornerStep(job)
        arcs != null -> Rally3DScreen(arcs.first, arcs.second, onIndex = { opened3D = arcs.first to it }, onBack = { opened3D = null })
        // 3D is checked first, so Back from it returns to the rally's video where it was opened.
        shot != null -> ShotScreen(shot.first, shot.second, onIndex = { openedShot = shot.first to it }, onBack = { openedShot = null }, on3D = { opened3D = shot.first to shot.second }, onEdited = { edits++ })
        open != null -> RallyReplay(
            open.first.rallies.map { ReplayItem(it.rally.video, it.call, "VIDEO ${clock(it.atSeconds)}") },
            open.second, onIndex = { opened = open.first to it }, onBack = { opened = null },
        )
        else -> ImportList(
            past,
            onPick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            onOpen = { p, i -> opened = p to i },
            onOpenShot = { p, i -> openedShot = p to i },
            onOpen3D = { p, i -> opened3D = p to i },
            onDelete = { p -> VideoImport.delete(p); past = past - p },
        )
    }
}

@Composable
private fun ImportList(
    past: List<VideoImport.Past>,
    onPick: () -> Unit,
    onOpen: (VideoImport.Past, Int) -> Unit,
    onOpenShot: (VideoImport.Past, Int) -> Unit,
    onOpen3D: (VideoImport.Past, Int) -> Unit,
    onDelete: (VideoImport.Past) -> Unit,
) {
    val stage = VideoImport.stage
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Panel(Modifier.widthIn(max = 720.dp).fillMaxWidth(), spacing = 10.dp) {
                SectionHeader("Analyse a video")
                Text("Line calls for a match you filmed earlier", style = MaterialTheme.typography.headlineSmall)
                SupportingText(
                    "For line calls the camera must have stayed still, with the far corners and the ends of one near line in view. " +
                        "Any other video can still be followed with Track only: every shot found and replayed, no calls. " +
                        "Slow-motion videos give the surest results.",
                )
                PrimaryButton("Choose a video", onClick = onPick, enabled = !VideoImport.busy, icon = CourtIcons.Analyse)
                // Uploaded videos teach the phone too; the same quick checks and day-by-day log as on Play.
                var reviewing by remember { mutableStateOf(false) }
                if (reviewing) ReviewDialog(onDone = { reviewing = false })
                SecondaryButton(
                    if (HallLearning.waiting > 0) "Help me get better: ${HallLearning.waiting} quick checks" else "What the phone has learned",
                    onClick = { reviewing = true },
                )
            }
        }
        if (VideoImport.busy) {
            item {
                Panel(Modifier.widthIn(max = 720.dp).fillMaxWidth(), raised = true, spacing = 10.dp) {
                    SectionHeader(if (stage == VideoImport.Stage.CUTTING) "Preparing" else "Analysing")
                    Text(VideoImport.status, style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(
                        progress = { VideoImport.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = Palette.Accent,
                        trackColor = Palette.Raised,
                    )
                    if (stage == VideoImport.Stage.CALLING) {
                        Text(
                            if (VideoImport.found == 1) "1 rally found so far" else "${VideoImport.found} rallies found so far",
                            color = Palette.In, style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    SupportingText("You can use other tabs meanwhile; keep Court Commander open.")
                    SecondaryButton("Stop", onClick = VideoImport::cancel)
                }
            }
        }
        if (stage == VideoImport.Stage.FAILED) {
            item {
                Panel(Modifier.widthIn(max = 720.dp).fillMaxWidth(), border = Palette.Out, spacing = 10.dp) {
                    Text(VideoImport.status, color = Palette.Out, style = MaterialTheme.typography.bodyLarge)
                    SecondaryButton("OK", onClick = VideoImport::dismissError)
                }
            }
        }
        items(past, key = { it.dir.name }) { p -> PastPanel(p, onOpen = { onOpen(p, it) }, onOpenShot = { onOpenShot(p, it) }, onOpen3D = { onOpen3D(p, it) }, onDelete = { onDelete(p) }) }
    }
}

@Composable
private fun PastPanel(p: VideoImport.Past, onOpen: (Int) -> Unit, onOpenShot: (Int) -> Unit, onOpen3D: (Int) -> Unit, onDelete: () -> Unit) {
    var armed by remember(p.dir) { mutableStateOf(false) }
    val date = remember(p.created) { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(p.created)) }
    Panel(Modifier.widthIn(max = 720.dp).fillMaxWidth(), spacing = 8.dp) {
        SectionHeader("$date · ${p.fps} fps")
        Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        val tracked = remember(p.dir, p.shots.size) { trackedRallies(p.shots) }
        if (p.trackOnly) {
            val rallies = tracked
            SupportingText(
                when (p.shots.size) {
                    0 -> "Track only: no shots found. The shuttle may be white, too small, or mostly out of the picture."
                    else -> "Track only: ${p.shots.size} shots followed in ${rallies.size} " + (if (rallies.size == 1) "rally" else "rallies") +
                        ". Tap one to replay it with the shuttle's path."
                } + " No line calls without a court.",
            )
            TrackedRows(rallies, emptyMap(), onOpenShot, onOpen3D)
            SecondaryButton(if (armed) "Tap again to delete" else "Delete", onClick = { if (armed) onDelete() else armed = true }, icon = CourtIcons.Delete, armed = armed)
            return@Panel
        }
        val count = p.rallies.size
        SupportingText(
            when {
                count == 0 && tracked.isEmpty() -> "No rallies found. The shuttle may be white, too small, or mostly out of the picture."
                // Play was followed, but no landing was seen well enough to call.
                count == 0 && p.stories.isNotEmpty() -> "No sure line calls from a seen landing. Each rally below says how it ended, as far as its flight shows."
                count == 0 -> "No line calls: the shuttle was not seen landing. A shrunk or 30 fps video often loses it at the floor."
                count == 1 -> "1 rally called. Tap it for the 3D replay."
                else -> "$count rallies called. Tap one for its 3D replay."
            } + if (!p.linesFound) " · the court lines were not found, so your taps were used as placed" else "",
        )
        p.rallies.forEachIndexed { i, f -> FoundRow(f, Modifier.clickable { onOpen(i) }) }
        if (tracked.isNotEmpty()) {
            SectionHeader("Every rally followed · ${tracked.size}")
            if (p.stories.isNotEmpty()) SupportingText("How each rally ended, and its fastest shot. Tap one for every shot's speed, angle and height over the net.")
            TrackedRows(tracked, p.stories, onOpenShot, onOpen3D)
        }
        SecondaryButton(
            when {
                armed -> "Tap again to delete"
                // A Play session's clips belong to History; only this view of them goes.
                p.session -> "Remove from Analyse (clips stay in History)"
                else -> "Delete"
            },
            onClick = { if (armed) onDelete() else armed = true },
            icon = CourtIcons.Delete,
            armed = armed,
        )
    }
}

/** Rallies of followed shots, each opening its replay with the shuttle's paths. */
@Composable
private fun TrackedRows(rallies: List<List<VideoImport.Shot>>, stories: Map<String, com.courtcommander.court.RallyStory>, onOpen: (Int) -> Unit, onOpen3D: (Int) -> Unit) {
    rallies.forEachIndexed { i, r ->
        val story = storyOf(r, stories)
        Row(
            Modifier.fillMaxWidth().clip(RowShape).panel(raised = true, shape = RowShape).clickable { onOpen(i) }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Rally ${i + 1}", style = CourtType.number, color = Palette.Chalk, fontSize = 18.sp)
            if (story != null) CallPill(story.end.label, fontSize = 15.sp)
            Text(
                listOfNotNull(
                    if (r.size == 1) "1 shot" else "${r.size} shots",
                    story?.fastestKmh?.let { "top " + SpeedFormat.format(it, com.courtcommander.court.SpeedConfidence.APPROXIMATE) },
                    if (story?.seen == com.courtcommander.court.EndSeen.PREDICTED) "predicted" else null,
                ).joinToString(" · "),
                style = CourtType.number, color = Palette.Muted, fontSize = 16.sp, modifier = Modifier.weight(1f),
            )
            Text(clock(r.first().atSeconds.toInt()), style = CourtType.number, color = Palette.Muted, fontSize = 16.sp)
            // Every fitted shot of the rally in 3D, however it ended; only when at least one shot fitted.
            if (has3D(story)) {
                SecondaryButton("3D", onClick = { onOpen3D(i) })
            }
            Icon(CourtIcons.ChevronRight, contentDescription = "Replay the rally", tint = Palette.Accent, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun FoundRow(f: VideoImport.Found, modifier: Modifier) {
    val c = f.call
    Row(
        modifier.fillMaxWidth().clip(RowShape).panel(raised = true, shape = RowShape).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("R${c.rally}", style = CourtType.number, color = Palette.Muted, fontSize = 18.sp)
        CallPill(c.label, fontSize = 18.sp)
        Text(
            "%.1f cm".format(abs(c.marginCm)) + (c.speedText()?.let { " · $it" } ?: "") + " · " + c.landingSource.lowercase(),
            style = CourtType.number, color = Palette.Chalk, fontSize = 18.sp,
            modifier = Modifier.weight(1f),
        )
        Text(clock(f.atSeconds), style = CourtType.number, color = Palette.Muted, fontSize = 16.sp)
        Icon(CourtIcons.ChevronRight, contentDescription = "Open the 3D replay", tint = Palette.Accent, modifier = Modifier.size(20.dp))
    }
}

internal fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/** Corner placement on the empty court, with the court type and the filming rate. */
@Composable
private fun CornerStep(job: VideoImport.Job) {
    val context = LocalContext.current
    val portrait = isPortrait()
    val corners = remember(job) {
        mutableStateListOf(Offset(0.12f, 0.88f), Offset(0.88f, 0.88f), Offset(0.64f, 0.32f), Offset(0.36f, 0.32f))
    }
    var singles by remember(job) { mutableStateOf(false) }
    // Null is Auto: the rate the video file says it was filmed at, slow motion included.
    var chosenFps by remember(job) { mutableStateOf<Int?>(null) }
    val autoFps = nearestFps(job.measuredFps)
    val fps = chosenFps ?: autoFps
    var nearLine by remember(job) { mutableStateOf(com.courtcommander.court.NearLine.BASELINE) }
    // A video's lens is unknown, so the court is solved with the focal length the circles themselves imply.
    val viewTurn = remember(job) { ViewTurn(job.rotation, job.width, job.height) }
    // How the video's lens bends straight lines: 0 for a lens that does not, below 0 for a wide lens's
    // barrel. Snap to paint measures it; the slider sets it by eye.
    var bend by remember(job) { mutableStateOf(0.0) }
    // Zoomed out, the picture shrinks and the court is drawn on round it, for corners out of view.
    var zoomedOut by remember(job) { mutableStateOf(false) }
    val zoom = if (zoomedOut) ZOOMED_OUT else 1f
    var marks by remember(job) { mutableStateOf(DEFAULT_MARKS) }
    var activeMark by remember(job) { mutableStateOf(0) }
    fun outer() = outerFromCircles(corners.toList(), nearLine, bend, viewTurn.uprightWidth, viewTurn.uprightHeight, marks)

    /** Puts the circles where [o] needs them, keeping each crossing circle on its own crossing. */
    fun placeCircles(o: List<Offset>) =
        circlesFromOuter(o, nearLine, bend, viewTurn.uprightWidth, viewTurn.uprightHeight, marks, corners.toList()).forEachIndexed { i, c -> corners[i] = c }
    val courtLines by remember(job) {
        androidx.compose.runtime.derivedStateOf { courtLinesFor(outer(), corners, false, viewTurn, null, bend) }
    }
    var finding by remember(job) { mutableStateOf(false) }
    var findNote by remember(job) { mutableStateOf<String?>(null) }
    // Why Analyse refused, shown under the button itself: a note further up scrolls out of sight.
    var analyseNote by remember(job) { mutableStateOf<String?>(null) }
    var offerAnyway by remember(job) { mutableStateOf(false) }
    // Back while placing the corners goes back to choosing a video, not out of the app.
    androidx.activity.compose.BackHandler { VideoImport.cancel() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ratio = job.preview.width.toFloat() / job.preview.height
    val image = remember(job) { job.preview.asImageBitmap() }

    // In portrait the picture takes the full width, and its pane only as much height as the video's shape
    // needs (at most 76% of the screen, as on Play): no black bands round a wide video.
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val pictureShare = (screen.screenWidthDp / ratio / screen.screenHeightDp.coerceAtLeast(1)).coerceIn(0.3f, 0.76f)
    SplitPanes(
        portrait, Modifier.fillMaxSize().padding(4.dp),
        secondWidth = if (portrait) null else 340.dp,
        firstHeightFraction = if (portrait) pictureShare else null,
        spacing = 8.dp,
        first = {
            // The picture keeps its shape inside whatever room the pane gives it, so a tap lands where it looks.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.aspectRatio(ratio).clip(RowShape).background(Palette.Ground)) {
                    Image(image, contentDescription = "The empty court from your video", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize().zoomedPicture(zoom))
                    // The whole court drawn through the camera the circles give, as on Play: lines in view
                    // that miss the paint mean a circle is off, even one placed outside the picture.
                    val w = viewTurn.uprightWidth
                    val h = viewTurn.uprightHeight
                    CourtOverlay(
                        corners, editing = true, showPosts = false, courtLines = courtLines, zoom = zoom,
                        sides = sideHandles(outer(), bend, w, h),
                        onSideDrag = { side, step ->
                            placeCircles(moveSide(outer(), side.side, side.at, step, bend, w, h))
                        },
                        onCourtDrag = { at, step -> placeCircles(dragCourt(outer(), at, step, bend, w, h)) },
                        onCourtPinch = { scale -> placeCircles(pinchCourt(outer(), scale, bend, w, h)) },
                    ) {}
                }
            }
        },
        second = {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // First in the panel, and wrapping, so the rate is seen before the corners are placed:
                // a chat app often drops a slow-motion video's real rate, and every speed depends on it.
                SectionHeader("Filmed at")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("Auto ($autoFps)", selected = chosenFps == null, onClick = { chosenFps = null })
                    listOf(30, 60, 120, 240).forEach { f -> ChoiceChip("$f", selected = chosenFps == f, onClick = { chosenFps = f }) }
                }
                SupportingText(
                    "Auto reads the rate the video file says it was filmed at (${"%.0f".format(job.measuredFps)} fps). " +
                        "Pick another only if you know better: a slow-motion video sent through a chat app often loses its filmed rate.",
                )
                // A rate far from the file's makes every speed wrong by the same factor and breaks the
                // shuttle follower, so a big difference is questioned, not taken quietly.
                rateWarning(chosenFps, job.measuredFps)?.let { Text(it, color = Palette.Out, style = MaterialTheme.typography.bodyMedium) }
                if (job.cameraMovedPx > CAMERA_MOVED_SHARE * maxOf(job.width, job.height)) {
                    Text(
                        "The camera moved during this video (about ${"%.0f".format(job.cameraMovedPx)} px). Corners placed on one picture " +
                            "will be wrong for the rest, so line calls cannot be trusted: use Track only for shots and speeds without calls. " +
                            "For calls, film from a tripod.",
                        color = Palette.Out, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                SectionHeader("Place the court corners")
                SupportingText("Tap Find court, or choose below where the circles go. " + setupHint(nearLine))
                ChoiceChip(
                    if (zoomedOut) "Zoomed out: court shown past the edges" else "Zoom out to place corners off the picture",
                    selected = zoomedOut, onClick = { zoomedOut = !zoomedOut },
                )
                SupportingText("Amber dashed lines and amber circles are court past the picture's edge: worked out from the lines in view, not seen. Only lines inside the picture can be checked against the paint.")
                SectionHeader("Circles on")
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.courtcommander.court.NearLine.entries.forEach { l -> ChoiceChip(l.label, selected = nearLine == l, onClick = { nearLine = l }) }
                }
                if (nearLine == com.courtcommander.court.NearLine.CROSSINGS) {
                    CrossingPicker(marks, activeMark, onActive = { activeMark = it }) { i, m -> marks = marks.toMutableList().also { it[i] = m } }
                }
                CourtFineTune(outer(), bend, viewTurn.uprightWidth, viewTurn.uprightHeight) { o -> placeCircles(o) }
                SecondaryButton(if (finding) "Looking for the court…" else "Find court", enabled = !finding, onClick = {
                    finding = true
                    findNote = null
                    scope.launch {
                        val bg = job.background
                        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            com.courtcommander.court.CourtFinder.findTurned(bg.width, bg.height, bg.pixels, job.rotation)
                        }
                        finding = false
                        val outer = found?.let { orderForAnyCamera(it.corners.map { p -> bufferToDisplay(p, job.width, job.height, job.rotation) }, viewTurn.uprightWidth, viewTurn.uprightHeight) }
                        val placed = outer?.let(::circlesInView)
                        val seen = if (outer != null && placed == null) crossingsInView(outer) else null
                        if (outer != null && seen != null) {
                            // No line with both ends in view, as from beside the court: circles on crossings that are.
                            nearLine = com.courtcommander.court.NearLine.CROSSINGS
                            marks = seen
                            circlesFromOuter(outer, nearLine, marks = seen).forEachIndexed { i, o -> corners[i] = o }
                            findNote = "Court found from the side, circles on four crossings in view. Check the drawn lines sit on the paint."
                        } else if (placed == null) {
                            findNote = "No court found: drag the circles by hand, onto a line whose ends you can see."
                        } else {
                            nearLine = placed.first
                            placed.second.forEachIndexed { i, o -> corners[i] = o }
                            findNote = "Court found, near circles on the ${placed.first.label.lowercase()} line. Check they sit on the line ends."
                        }
                    }
                })
                findNote?.let { SupportingText(it) }
                LensBendSlider(bend) { bend = it }
                // The video's empty court is already built, so snapping needs no filming: the drawn lines are
                // fitted onto the painted ones from the circles' rough places, corners out of view included.
                SecondaryButton(if (finding) "Snapping…" else "Snap to paint", enabled = !finding, onClick = {
                    finding = true
                    findNote = null
                    scope.launch {
                        val bg = job.background
                        val taps = outer().map { viewTurn.toBuffer(it) }
                        val snapped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            com.courtcommander.court.CourtRefine.refineBent(bg.width, bg.height, bg.pixels, taps, bend, giveUpAtNanos = System.nanoTime() + SNAP_LIMIT_NS)
                        }
                        finding = false
                        val moved = taps.indices.maxOf { kotlin.math.hypot(snapped.corners[it].u - taps[it].u, snapped.corners[it].v - taps[it].v) }
                        if (moved < 0.5 && snapped.bend == bend) {
                            findNote = "The circles did not move: either they already sit on the lines, or the lines are too far to find. Drag them closer and snap again."
                        } else {
                            bend = snapped.bend
                            placeCircles(snapped.corners.map { viewTurn.toView(it) })
                            findNote = "Snapped: circles moved ${"%.0f".format(moved)} px onto the painted lines" +
                                (if (bend != 0.0) ", and the lines bent to follow this lens." else ".") + " Check the drawn lines sit on the paint."
                        }
                    }
                })
                SectionHeader("Court")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("Doubles", selected = !singles, onClick = { singles = false })
                    ChoiceChip("Singles", selected = singles, onClick = { singles = true })
                }
                PrimaryButton("Analyse", onClick = {
                    if (courtLines?.fits != true) {
                        analyseNote = "Not started: these circles do not make a court from where this camera stood. Try Snap to paint, " +
                            "or put each circle where two painted lines meet (a corner out of the picture can be dragged past the edge) " +
                            "until the drawn lines sit on the paint. A hand-held or wide-lens video may never fit: then Analyse anyway."
                        offerAnyway = true
                    } else {
                        offerAnyway = false
                        analyseNote = null
                        VideoImport.analyse(context, corners.toList(), singles, fps, nearLine, bend, marks)
                    }
                }, icon = CourtIcons.Analyse)
                analyseNote?.let { Text(it, color = Palette.Out, style = MaterialTheme.typography.bodyMedium) }
                // A court that will not fit (a hand-held or wide-lens video) still has shots, hitters and rough
                // speeds worth seeing; the calls against it may be wrong, and the button says so.
                if (offerAnyway) {
                    SecondaryButton("Analyse anyway (calls may be wrong)", onClick = {
                        analyseNote = null
                        offerAnyway = false
                        VideoImport.analyse(context, corners.toList(), singles, fps, nearLine, bend, marks)
                    })
                }
                SupportingText("No line ends in view, or the camera moved? Track only finds every shot and replays its path, with no line calls.")
                SecondaryButton("Track only (no court)", onClick = { VideoImport.trackOnly(fps) }, icon = CourtIcons.Play)
                SecondaryButton("Cancel", onClick = VideoImport::cancel)
            }
        },
    )
}

/**
 * Shots grouped into rallies by the rules live tracking counts them by, so Analyse and Play agree:
 * shots less than [RALLY_GAP_S] apart are one rally, the shuttle hit back and forth, so a rally
 * replays as one stretch instead of in fragments. Shots in the [PAUSE_S] after a rally ends are the
 * shuttle being picked up, and a lone shot nobody returns is the pass back to the server: neither
 * is a rally.
 */
internal fun trackedRallies(shots: List<VideoImport.Shot>): List<List<VideoImport.Shot>> {
    val out = ArrayList<List<VideoImport.Shot>>()
    // Seconds into the video, which also orders shots across pieces, so a rally a cut fell in is one rally.
    fun startOf(s: VideoImport.Shot) = s.atSeconds
    fun endOf(s: VideoImport.Shot) = s.atSeconds + (s.track.frames.last() - s.track.frames.first()) / s.fps
    var current: MutableList<VideoImport.Shot>? = null
    var lastEnd = 0.0
    var endedAt = Double.NEGATIVE_INFINITY
    fun close() {
        val c = current ?: return
        if (c.size >= MIN_RALLY_SHOTS) out += c
        endedAt = lastEnd + RALLY_GAP_S
        current = null
    }
    for (s in shots) {
        if (current != null && startOf(s) - lastEnd > RALLY_GAP_S) close()
        if (current == null && startOf(s) - endedAt <= PAUSE_S) continue
        val c = current ?: mutableListOf<VideoImport.Shot>().also { current = it; lastEnd = endOf(s) }
        c += s
        lastEnd = maxOf(lastEnd, endOf(s))
    }
    close()
    return out
}

/**
 * Shots hit in [rally] that were never seen: the shuttle hidden by a player, lost in glare or mist. A
 * shot is in the air about a second in doubles, so a quiet gap between two seen flights holds one
 * unseen shot for each whole [MISSED_SHOT_S] of it. An estimate, shown as one; it adds no speeds.
 */
internal fun missedShots(rally: List<VideoImport.Shot>): Int =
    missedShotsIn(rally.map { it.atSeconds to it.atSeconds + (it.track.frames.last() - it.track.frames.first()) / it.fps })

/** [spans]: each seen flight's start and end in seconds, in playing order. */
internal fun missedShotsIn(spans: List<Pair<Double, Double>>): Int =
    spans.zipWithNext().sumOf { (a, b) -> ((b.first - a.second) / MISSED_SHOT_S).toInt().coerceAtLeast(0) }

// About how long one shot is in the air in doubles, from serve to the next racket.
private const val MISSED_SHOT_S = 1.0

/** A followed rally's story, joined from each piece it crosses: every shot in order, the end from the last. */
internal fun storyOf(rally: List<VideoImport.Shot>, stories: Map<String, com.courtcommander.court.RallyStory>): com.courtcommander.court.RallyStory? {
    val parts = rally.mapNotNull { stories[storyKey(it.video, it.track.frames.first())] }.distinct()
    if (parts.size <= 1) return parts.firstOrNull()
    return parts.last().copy(shots = parts.flatMap { it.shots }, startsRally = parts.first().startsRally)
}

/**
 * Each shot of a rally with the piece of video it is in ([ShotReplay]'s order), in play order. A
 * shot that began in the piece before has frames below 0 there and plays from its piece's start.
 */
internal fun rallyShots(rally: List<VideoImport.Shot>, stories: Map<String, com.courtcommander.court.RallyStory>): List<Pair<Int, com.courtcommander.court.ShotFacts>> {
    val pieces = rally.map { it.video }.distinct()
    return rally.mapNotNull { s -> stories[storyKey(s.video, s.track.frames.first())]?.let { pieces.indexOf(s.video) to it } }
        .distinct().flatMap { (piece, st) -> st.shots.map { piece to it } }
}

/**
 * The court map for shot [i] of a rally's [shots]: the players as that shot began, and the landings
 * of it and the shots before it, the rally's called landing added on its last shot. Null when there is
 * nothing to put on it.
 */
internal fun courtMapAt(shots: List<Pair<Int, com.courtcommander.court.ShotFacts>>, i: Int, story: com.courtcommander.court.RallyStory?): CourtMapState? {
    val shot = shots.getOrNull(i)?.second ?: return null
    val players = shot.players.map { MapDot(it.label, it.teamA, it.x, it.y) }
    val landings = shots.take(i + 1).mapNotNull { (_, s) -> s.landing?.let { MapLanding(it.first, it.second, MapLanding.SHOT) } }.toMutableList()
    if (i == shots.lastIndex) story?.landing?.let { landings += MapLanding(it.first, it.second, story.end.label) }
    if (players.isEmpty() && landings.isEmpty()) return null
    return CourtMapState(players, landings.takeLast(MapWire.LANDINGS_KEPT))
}

/** The shot playing at [at] among [shots] ([rallyShots]): the last one started by then. */
internal fun shotAt(shots: List<Pair<Int, com.courtcommander.court.ShotFacts>>, at: ReplayAt): Int? =
    shots.indexOfLast { (piece, s) -> piece < at.piece || (piece == at.piece && s.startFrame <= at.frame) }.takeIf { it >= 0 }

// The shuttle can be out of sight for a whole clear (above the picture, behind a player) and the rally
// still be on; as live play counts rallies, only this long with no shot ends one.
private const val RALLY_GAP_S = com.courtcommander.court.RallyCounter.RALLY_GAP_S
private const val PAUSE_S = com.courtcommander.court.RallyCounter.PAUSE_S
private const val MIN_RALLY_SHOTS = com.courtcommander.court.RallyCounter.MIN_SHOTS

/** What one shot's flight fit says, as players say it: speed, up or down, how high, over the net. */
internal fun shotFacts(s: com.courtcommander.court.ShotFacts): String {
    val who = s.hitter?.let { "$it · " }.orEmpty()
    val kmh = s.speedKmh ?: return who + "no speed: " + (s.noSpeed ?: "too short or too far to fit")
    return who + listOfNotNull(
        s.kind?.label ?: if (s.farSide) "far side" else null,
        SpeedFormat.format(kmh, com.courtcommander.court.SpeedConfidence.APPROXIMATE),
        s.launchDeg?.let { if (it >= 0) "%.0f° up".format(it) else "%.0f° down".format(-it) },
        s.apexM?.let { "top %.1f m".format(it) },
        s.netClearanceM?.let { if (it >= 0) "%.2f m over the net".format(it) else "into the net" },
    ).joinToString(" · ")
}

/**
 * The named shots of a rally counted, as players sum one up: "2 smashes, 1 drop". Only the near
 * half's shots are named, so the far player's never appear here.
 */
internal fun shotTally(story: com.courtcommander.court.RallyStory): String? {
    val counts = story.shots.mapNotNull { it.kind }.groupingBy { it }.eachCount()
    if (counts.isEmpty()) return null
    fun plural(k: com.courtcommander.court.ShotKind, n: Int): String {
        val word = k.label.lowercase()
        return if (n == 1) "1 $word" else "$n " + if (word.endsWith("sh")) "${word}es" else "${word}s"
    }
    return "Near side: " + com.courtcommander.court.ShotKind.entries.filter { it in counts }.joinToString(", ") { plural(it, counts.getValue(it)) }
}

/** Every shot of a rally with what its flight fit says, then how the rally ended. */
@Composable
internal fun StoryFacts(story: com.courtcommander.court.RallyStory, playing: Int? = null, onShot: ((Int) -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        shotTally(story)?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = Palette.Muted) }
        story.shots.forEachIndexed { i, s ->
            val facts = shotFacts(s)
            val now = i == playing
            Text(
                (if (now) "▶ " else "") + "Shot ${i + 1}  $facts",
                style = CourtType.number, color = if (now) Palette.Accent else Palette.Chalk, fontSize = 15.sp,
                fontWeight = if (now) androidx.compose.ui.text.font.FontWeight.Bold else null,
                modifier = if (onShot != null) Modifier.clickable { onShot(i) }.padding(vertical = 2.dp) else Modifier,
            )
        }
        Text(
            when (story.seen) {
                com.courtcommander.court.EndSeen.SEEN -> "Ended ${story.end.label}: seen landing"
                com.courtcommander.court.EndSeen.PREDICTED -> "Ended ${story.end.label}: landing hidden, carried on from the flight"
                com.courtcommander.court.EndSeen.NET -> "Ended in the NET: the flight met the net below the tape"
                com.courtcommander.court.EndSeen.UNSEEN -> "Ending not seen: the shuttle was lost too high, too long or too far away to say"
            } + (story.call?.let { " · %.0f ± %.0f cm from the line".format(kotlin.math.abs(it.marginM) * 100, it.sigmaM * 100) } ?: ""),
            style = MaterialTheme.typography.bodyMedium, color = callColor(story.end.label),
        )
    }
}

/** One followed rally, replayed with every shot's path; Previous and Next walk the video's rallies. */
@Composable
internal fun ShotScreen(past: VideoImport.Past, index: Int, onIndex: (Int) -> Unit, onBack: () -> Unit, on3D: () -> Unit, onEdited: () -> Unit = {}) {
    val context = LocalContext.current
    // The shot whose hitter is being corrected, by its place in the rally.
    var fixing by remember(index) { mutableStateOf<Int?>(null) }
    val rallies = remember(past.dir, past.shots.size) { trackedRallies(past.shots) }
    val rally = rallies.getOrNull(index) ?: return
    val first = rally.first()
    val seconds = (rally.last().track.frames.last() - first.track.frames.first()) / first.fps
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val story = storyOf(rally, past.stories)
        val shots = remember(rally, past.stories) { rallyShots(rally, past.stories) }
        // Saving this rally to the gallery: how far along, what went wrong, and where it went.
        var savePercent by remember(index) { mutableStateOf<Int?>(null) }
        var saveError by remember(index) { mutableStateOf<String?>(null) }
        var saved by remember(index) { mutableStateOf<android.net.Uri?>(null) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TagBug("RALLY ${index + 1}", clock(first.atSeconds.toInt()), Modifier.weight(1f, fill = false))
            Box(Modifier.weight(1f))
            saved?.let { uri -> SecondaryButton("Share", onClick = { RallyExport.share(context, uri) }, icon = CourtIcons.Share) }
            SecondaryButton(
                savePercent?.let { "Saving… $it%" } ?: if (saved != null) "Saved" else "Save video",
                enabled = savePercent == null && saved == null && !RallyExport.busy,
                icon = CourtIcons.Download,
                onClick = {
                    val clockTime = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(past.created + (first.atSeconds * 1000).toLong()))
                    savePercent = 0
                    saveError = null
                    RallyExport.save(
                        context, "Rally ${index + 1} · $clockTime", rally, shots, story,
                        onProgress = { savePercent = it },
                        onDone = { r ->
                            savePercent = null
                            r.onSuccess { saved = it }.onFailure { saveError = "Could not save: ${it.message}" }
                        },
                    )
                },
            )
        }
        saveError?.let { SupportingText(it, color = Palette.Out) }
        saved?.let { SupportingText("Saved to the gallery, in Movies/Court Commander, with each shot's speed, angle and hitter on the picture.") }
        var at by remember(index) { mutableStateOf<ReplayAt?>(null) }
        var slow by remember { mutableStateOf(true) }
        var bigMap by remember { mutableStateOf(false) }
        // Null plays the whole rally; a number loops that one shot.
        var single by remember(index) { mutableStateOf<Int?>(null) }
        val window = single?.let { shots.getOrNull(it) }?.let { (piece, f) -> ShotWindow(piece, f.startFrame.coerceAtLeast(0), f.endFrame) }
        val playing = single ?: at?.let { shotAt(shots, it) }
        // Keyed so a new rally, or a new shot to loop, restarts the player.
        androidx.compose.runtime.key(first.video.absolutePath, index, window) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ShotReplay(rally, Modifier.matchParentSize().clip(RowShape).panel(), slow = slow, only = window, onAt = { at = it })
                // The court from above for the shot playing: where everyone stood as it began, where it
                // and the shots before it came down, and the rally's call once its last shot plays.
                val map = playing?.let { courtMapAt(shots, it, story) }
                // A tap makes it big enough to read, another puts it back in the corner.
                if (map != null) CourtMap(map, Modifier.align(Alignment.BottomEnd).padding(8.dp).clickable { bigMap = !bigMap }.height(if (bigMap) 340.dp else 150.dp))
                // The shot in the air now, over the picture, so its speed is read while it is watched.
                playing?.let { i ->
                    Text(
                        "Shot ${i + 1}  " + shotFacts(shots[i].second),
                        style = CourtType.number, color = Palette.Chalk, fontSize = 16.sp,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                            .background(Palette.Ground.copy(alpha = 0.75f), RowShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
        fixing?.let { i ->
            val (piece, shot) = shots.getOrNull(i) ?: return@let
            val video = rally.map { it.video }.distinct()[piece]
            HitterDialog(
                "Shot ${i + 1}: who hit it?", shot.hitter,
                onPick = { label -> Corrections.fixHitter(context, video, shot.startFrame, label); fixing = null; onEdited() },
                onCancel = { fixing = null },
            )
        }
        if (story == null) {
            SupportingText(
                "%d %s over %.1f s. The lines are where the tracker found the yellow shuttle; without a court there is no line call or speed."
                    .format(rally.size, if (rally.size == 1) "shot" else "shots", seconds),
            )
        } else {
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                StoryFacts(story, playing, onShot = { fixing = it })
                SupportingText("Tap a shot to correct who hit it.")
            }
        }
        // Wraps onto a second line on a narrow phone rather than squeezing six buttons into one.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Back", onClick = onBack)
            SecondaryButton(if (slow) "Real speed" else "Slow motion", onClick = { slow = !slow })
            if (has3D(story)) SecondaryButton("3D", onClick = on3D)
            if (shots.isNotEmpty()) {
                SecondaryButton(if (single == null) "One shot" else "Whole rally", onClick = { single = if (single == null) (playing ?: 0) else null })
            }
            // Walks the shots while one is looped, the rallies otherwise.
            val s = single
            if (s != null) {
                SecondaryButton("Previous shot", onClick = { single = s - 1 }, enabled = s > 0)
                SecondaryButton("Next shot", onClick = { single = s + 1 }, enabled = s < shots.lastIndex)
            } else {
                SecondaryButton("Previous", onClick = { onIndex(index - 1) }, enabled = index > 0)
                SecondaryButton("Next", onClick = { onIndex(index + 1) }, enabled = index < rallies.size - 1)
            }
        }
    }
}

/** Moving more than this share of the picture's long side across a video means it was hand-held. */
private const val CAMERA_MOVED_SHARE = 0.015

/**
 * A warning when the rate picked is far from the one the file says: picking 240 for a normal 30 fps
 * video is the easy mistake, and it reads every shot 8 times too slow. Null when nothing looks wrong.
 */
internal fun rateWarning(chosen: Int?, measured: Double): String? {
    if (chosen == null || measured <= 0) return null
    val ratio = chosen / measured
    if (ratio in 0.6..1.6) return null
    return if (ratio > 1) {
        "Only pick $chosen if this is slow motion. The file plays at ${"%.0f".format(measured)} fps: if the play in it looks " +
            "normal speed, it was filmed at ${"%.0f".format(measured)}, and $chosen would read every shot ${"%.0f".format(ratio)} times too slow."
    } else {
        "The file plays at ${"%.0f".format(measured)} fps, more than $chosen. Pick $chosen only if you know it was filmed at that rate."
    }
}

/** A snap that has not settled by then keeps the circles where they were: taps far off the lines can take minutes. */
private const val SNAP_LIMIT_NS = 8_000_000_000L

/** A rally's fitted shots in 3D, in a window over the screen, with Replay and Close. */
/** Whether a followed rally has any shot to draw in 3D: one needs a fitted flight. */
internal fun has3D(story: com.courtcommander.court.RallyStory?) = story != null && story.shots.any { it.velocity != null }

/**
 * A followed rally in 3D, full screen as a called rally's replay is: every fitted shot drawn in turn
 * over the court, tagged R1, R2... by its place among the video's rallies. Previous and Next skip the
 * rallies with nothing to draw.
 */
@Composable
internal fun Rally3DScreen(past: VideoImport.Past, index: Int, onIndex: (Int) -> Unit, onBack: () -> Unit) {
    val rallies = remember(past.dir, past.shots.size) { trackedRallies(past.shots) }
    val stories = remember(rallies, past.stories) { rallies.map { storyOf(it, past.stories) } }
    val story = stories.getOrNull(index) ?: return
    val first = rallies[index].first()
    val before = (index - 1 downTo 0).firstOrNull { has3D(stories[it]) }
    val after = (index + 1..stories.lastIndex).firstOrNull { has3D(stories[it]) }
    var again by remember(index) { mutableStateOf(0) }
    val phoneAt = remember(first.video) { phoneOf(first.video) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RowShape).panel()) {
            RallyArcsView(story, Modifier.fillMaxSize(), replayKey = again, phone = phoneAt)
            TagBug("RALLY 3D", "R${index + 1}", Modifier.align(Alignment.TopStart).padding(12.dp))
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(clock(first.atSeconds.toInt()), style = CourtType.number, color = Palette.Muted, fontSize = 16.sp)
                CallPill(story.end.label, fontSize = 15.sp)
            }
        }
        Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) { StoryFacts(story) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Back", onClick = onBack)
            SecondaryButton("Replay", onClick = { again++ })
            SecondaryButton("Previous", onClick = { before?.let(onIndex) }, enabled = before != null)
            SecondaryButton("Next", onClick = { after?.let(onIndex) }, enabled = after != null)
        }
    }
}

/**
 * Sets how much the lens bends straight lines, by eye: a wide lens bows the court's lines, and the
 * drawn ones follow the paint only once they bend the same way.
 */
@Composable
internal fun LensBendSlider(bend: Double, onChange: (Double) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader("Lens bend")
        androidx.compose.material3.Slider(
            value = bend.toFloat(),
            onValueChange = { onChange(Math.round(it * 100) / 100.0) },
            valueRange = LENS_BEND_SLIDER_MIN..0f,
            colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.AccentDeep, inactiveTrackColor = Palette.Outline),
        )
        SupportingText(
            if (bend == 0.0) "Straight lens. If the painted lines bow outwards near the edges (a 0.5x lens does this), Snap to paint measures it, or drag until the drawn lines curve the same way."
            else "Bend %.2f: the drawn lines curve as this lens bends them. Snap to paint fine-tunes it.".format(bend),
        )
    }
}

// The slider covers barrel bend out to a strong 0.5x phone lens; pincushion is too rare to offer.
private const val LENS_BEND_SLIDER_MIN = -0.6f

/** Picks who really hit a shot, or that it was not a shot at all. */
@Composable
private fun HitterDialog(title: String, current: String?, onPick: (String?) -> Unit, onCancel: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel) {
        Column(Modifier.fillMaxWidth().background(Palette.Ground, RowShape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Chalk)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("P1", "P2", "P3", "P4").forEach { p -> ChoiceChip(p, selected = p == current, onClick = { onPick(p) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Not a shot", onClick = { onPick(null) }, modifier = Modifier.weight(1f))
                SecondaryButton("Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
            }
        }
    }
}
