package com.courtcommander.app

import com.courtcommander.court.AccuracyTest

import android.content.Context
import android.os.Environment
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.Clip
import com.courtcommander.court.CameraPose
import com.courtcommander.court.Coach
import com.courtcommander.court.Pixel
import kotlin.math.roundToInt

// Net-post handles in yellow so they never read as court corners or a call colour.
private val POST_COLOR = Color(0xFFFFE066)

/**
 * The working prototype's court screen: mark the court, record each rally,
 * and get the call back from the laptop at the court.
 */
@Composable
fun PlayScreen() {
    val context = LocalContext.current
    // The rally panel's shots, readable above where the panel's own state is declared.
    val liveRallyFeed = remember { mutableStateOf<List<TimedShot>>(emptyList()) }
    // A side camera records for where it stands (TwoPhone); every other phone as it always has.
    val sideRole = remember { TwoPhone.isSide(context) }
    val choice = remember {
        (if (sideRole) TwoPhone.sideChoice(context, TwoPhone.placement(context)) else null) ?: recordChoices(context).firstOrNull()
    }
    // The link between two phones, when this phone has a role: listening on the main phone, connecting on the side one.
    LaunchedEffect(Unit) {
        SideLink.startMain(context)
        SideLink.startSide(context)
    }
    val mainRole = remember { TwoPhone.role(context) == TwoPhoneRole.MAIN }
    // The main phone of two sends what it shows, so the side phone shows the same rally and score.
    if (mainRole) {
        LaunchedEffect(liveRallyFeed.value) { SideLink.pushRally(liveRallyFeed.value) }
        LaunchedEffect(Scoreboard.state) { SideLink.pushScore() }
    }
    if (choice == null) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            Panel { Text("This phone's camera cannot record fast enough for line calls.", style = MaterialTheme.typography.titleMedium) }
        }
        return
    }
    val mode = choice.mode
    val cameraTurn = rememberViewTurn(choice.routes.firstOrNull()?.cameraId ?: "0", mode.width, mode.height)
    // A replay shows its video as stored, never turned, and its court was saved on that same stored
    // picture: no turn at all, whichever way up the phone is. With the camera's turn instead, a phone held
    // one way round drew the 2 Dec court upside down in the roof and the court finder searched an
    // upside-down picture (9 Dec).
    val turn = if (Replay.video != null) ViewTurn(0, mode.width, mode.height) else cameraTurn
    val link = remember { LaptopLink(context) }
    val outDir = remember { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!! }
    val corners = remember { mutableStateListOf<Offset>().apply { addAll(loadCorners(context, turn)) } }
    // The markers live in view fractions, so when the phone turns they are carried over through the
    // recorded frame, which does not turn; otherwise they would point at a different part of the court.
    val markerTurn = remember { arrayOf(turn) }
    if (markerTurn[0] != turn) {
        val before = markerTurn[0]
        corners.indices.forEach { i -> corners[i] = turn.fromSensor(before.toSensor(corners[i])) }
        markerTurn[0] = turn
    }

    var camState by remember { mutableStateOf(CamState.OPENING) }
    var message by remember { mutableStateOf("Opening camera") }
    var route by remember { mutableStateOf<CameraRoute?>(null) }
    var address by remember { mutableStateOf(link.address) }
    var connected by remember { mutableStateOf(false) }
    var linkStatus by remember { mutableStateOf("Not connected · rallies are saved for later") }
    var singles by remember { mutableStateOf(cornerPrefs(context).getBoolean("singles", false)) }
    // The last court saved comes back as it was: the tripod is usually where it was left, and a
    // phone that moved is caught by the calls' check against the empty court.
    val restored = remember { cornerPrefs(context).getBoolean("court_saved", false) }
    var editing by remember { mutableStateOf(!restored) }
    // The court is saved on the phone; "sent" means the laptop also has it for live calls.
    var courtSaved by remember { mutableStateOf(restored) }
    var courtSent by remember { mutableStateOf(false) }
    // Read on a worker thread: with a thousand clips saved, the file checks took most of every redraw.
    var ralliesRead by remember { mutableStateOf(0) }
    val rallyInfo by androidx.compose.runtime.produceState(RallyInfo.EMPTY, ralliesRead) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RallyInfo.of(RallyStore.list(outDir)) }
    }
    val rallies = rallyInfo.rallies
    var syncing by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<Shown?>(null) }
    // Bumped when a rally story is saved, so an open call card picks up its shots.
    var storiesSaved by remember { mutableStateOf(0) }
    var voice by remember { mutableStateOf(Announcer.mode(context)) }
    var usePosts by remember { mutableStateOf(cornerPrefs(context).getBoolean("posts", false)) }
    // How this lens bends straight lines, measured when the court is snapped or found; 0 for a straight lens.
    var courtBend by remember { mutableStateOf(cornerPrefs(context).getFloat("bend", 0f).toDouble()) }
    // Circles 7 to 10 on the short service line ends, for a court seen from a corner.
    var useExtras by remember { mutableStateOf(cornerPrefs(context).getBoolean("extras", false)) }
    // Where the saved corners put the phone, so a court named the wrong way round shows at once.
    var cameraSpot by remember { mutableStateOf<String?>(null) }
    // Which line the near circles mark; a service line when the near corners are out of the picture.
    var nearLine by remember {
        mutableStateOf(com.courtcommander.court.NearLine.entries.firstOrNull { it.name == cornerPrefs(context).getString("near_line", null) } ?: com.courtcommander.court.NearLine.BASELINE)
    }

    // For "Any 4 crossings": the court crossing each of circles 1 to 4 marks, in metres.
    var marks by remember { mutableStateOf(marksFrom(cornerPrefs(context).getString("marks", null))) }
    var activeMark by remember { mutableStateOf(0) }

    /** The court's four outer corners on screen, wherever the circles mark it; they may lie outside the picture. */
    // Both ways through the court's own lens bend. Read back without it (as before 9 Dec), circles on a
    // service line through a 0.5x lens gave corners some 50 px off the ones they were placed for.
    fun outerView(): List<Offset> = outerFromCircles(corners.take(4), nearLine, courtBend, turn.uprightWidth, turn.uprightHeight, marks = marks)

    /** Puts the circles where [outer] needs them, keeping each crossing circle on its own crossing. */
    fun placeCircles(outer: List<Offset>, bend: Double = courtBend, w: Int = turn.uprightWidth, h: Int = turn.uprightHeight) =
        circlesFromOuter(outer, nearLine, bend, w, h, marks, corners.take(4)).forEachIndexed { i, o -> corners[i] = o }
    val lensPx = remember(route) { route?.let { focalPx(context, it, mode.width) }?.toDouble() }
    // Redrawn as the circles are dragged, so a circle off its corner shows as lines off the paint
    // before the court is saved.
    val courtLines by remember(turn, lensPx) { androidx.compose.runtime.derivedStateOf { courtLinesFor(outerView(), corners, usePosts && nearLine == com.courtcommander.court.NearLine.BASELINE, turn, lensPx, courtBend) } }
    // The lens the drawn court was solved with, so what is saved, sent and checked matches the white lines.
    fun courtLens(): Double? = courtLines?.takeIf { it.fits }?.cam?.focalPx ?: lensPx
    // Players are found live in the preview and sent to Display mode beside the video; this screen
    // keeps its camera clear of them for setting up and filming.
    var liveShotLines by remember { mutableStateOf<List<ShotLine>>(emptyList()) }
    var courtMap by remember { mutableStateOf<CourtMapState?>(null) }
    var bigMap by remember { mutableStateOf(false) }
    var shuttleMark by remember { mutableStateOf<ShuttleMark?>(null) }
    var rallyLine by remember { mutableStateOf<RallyLine?>(null) }
    // When the last live shot came; its lines go after a while with none, so an old speed is not left up.
    var liveShotsAt by remember { mutableStateOf(0L) }
    LaunchedEffect(liveShotsAt) {
        if (liveShotsAt == 0L) return@LaunchedEffect
        kotlinx.coroutines.delay(ShotLine.SHOWN_MS)
        liveShotLines = emptyList()
    }
    // A rally live tracking just saw won, waiting to be turned into a point on the main thread.
    var liveWon by remember { mutableStateOf<RallyWon?>(null) }
    // A serve live tracking just saw, waiting to score the rally before it.
    var liveServe by remember { mutableStateOf<RallyServe?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    if (reviewing) ReviewDialog(onDone = { reviewing = false })
    // The empty court being pinned by hand in Drag court, and whether the next empty-court clip is for it.
    var dragPicture by remember { mutableStateOf<com.courtcommander.court.GrayFrame?>(null) }
    var dragNext by remember { mutableStateOf(false) }
    // The setup lab: every way of setting the court, tried on one filmed picture.
    var labPicture by remember { mutableStateOf<com.courtcommander.court.GrayFrame?>(null) }
    var labNext by remember { mutableStateOf(false) }
    // Drag court opened from the lab for Trace the lines or Move lines: which one, and the way back.
    var dragFromLab by remember { mutableStateOf<Boolean?>(null) }
    // The players as Court Read sees them, drawn over the picture with their P1 to P4 tags, so the labels in
    // the shots and on the court map can be told apart on court.
    var livePlayers by remember { mutableStateOf<List<ShownPlayer>>(emptyList()) }
    DisposableEffect(Unit) {
        // The side camera only follows the shuttle in its pieces and sends them; live player and shuttle
        // tracking there (as on 8 Dec) took the processor its pieces needed, and they fell minutes behind.
        if (sideRole) return@DisposableEffect onDispose { }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        PlayerTracker.start(context, onPlayers = { ps -> main.post { livePlayers = ps } }, onShot = { l -> main.post { liveShotLines = ShotLine.keep(liveShotLines, l); liveShotsAt = android.os.SystemClock.uptimeMillis() } }, onShuttle = { m -> main.post { shuttleMark = m } }, onRally = { r -> main.post { if (r.number != rallyLine?.number) liveShotLines = emptyList(); rallyLine = r } }, onMap = { m -> main.post { courtMap = m } }, onWon = { w -> main.post { liveWon = w } }, onServe = { sv -> main.post { liveServe = sv } })
        onDispose { PlayerTracker.stop() }
    }
    // A court no camera could see would put every player on the wrong half; then they are named by picture position.
    val trackerCourt = PlayerTracker.Court(
        courtLines?.takeIf { it.fits }?.cam,
        com.courtcommander.court.RallyWinner.nearTeam(Scoreboard.state, Scoreboard.startNear),
        !singles, turn.uprightWidth, turn.uprightHeight, turn.degrees,
    )
    androidx.compose.runtime.SideEffect { PlayerTracker.court = trackerCourt }
    // How well the drawn lines sit on the painted ones in the saved empty court; null when unknown.
    var paintMatch by remember { mutableStateOf<Double?>(null) }
    // A saved court that a real camera could see, with its lines on the paint: everything that calls,
    // measures or names needs one. A court some camera could see but drawn off the paint passed before,
    // and players, speeds and landings were all quietly wrong.
    // The paint check reads a picture that can mislead it (players standing on the lines, glare, a worn
    // floor), so a court the user has looked at and chosen to use anyway is trusted until it changes.
    // Also trusted: a court found by Find court automatically, which is only saved when its own stricter
    // check is sure, and a replayed clip's own saved court. In a hazy hall the paint check scores right
    // courts near zero (0.06 for the 8 Dec courts set by eye), and its warning sent people round in circles.
    // Kept with the court, so it holds when the app opens again.
    var paintTrusted by remember { mutableStateOf(restored && cornerPrefs(context).getBoolean("paint_trusted", false)) }
    LaunchedEffect(courtSaved, courtLines?.cam) { if (!courtSaved) paintTrusted = false }
    fun trustPaint(on: Boolean) {
        paintTrusted = on
        cornerPrefs(context).edit().putBoolean("paint_trusted", on).apply()
    }
    val paintOff = courtSaved && courtLines?.fits == true && (paintMatch ?: MIN_PAINT_MATCH) < MIN_PAINT_MATCH
    val courtReadyToWatch = courtSaved && courtLines?.fits == true && (paintTrusted || !paintOff)
    androidx.compose.runtime.SideEffect { PlayerTracker.courtReady = courtReadyToWatch }
    // A court saved before this was measured, or brought back when the app opens, is measured once here.
    LaunchedEffect(courtSaved, courtLines?.cam) {
        val cam = courtLines?.takeIf { it.fits }?.cam
        if (!courtSaved || cam == null) return@LaunchedEffect
        paintMatch = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            CourtSnapshot.loadBackground(context)?.let { paintMatchOf(cam, it, turn) }
        }
    }
    // The rally just recorded, waiting for its chalk mark to be typed in.
    var lastSaved by remember { mutableStateOf<SavedRally?>(null) }
    var markCm by remember { mutableStateOf("") }
    var markOut by remember { mutableStateOf(false) }
    var placement by remember { mutableStateOf<String?>(null) }
    var shuttle by remember { mutableStateOf(ShuttleType.load(context)) }
    var stand by remember { mutableStateOf(PhoneStand.load(context)) }
    // A drop check's measured fall speed beats the typical figure for the shuttle type.
    var measuredVt by remember { mutableStateOf(ShuttleType.measured(context)) }
    var dropNext by remember { mutableStateOf(false) }
    // Save court first films one second of the empty court; its corners are then on the painted lines.
    var snapshotNext by remember { mutableStateOf(false) }
    // The next empty-court clip is searched for the court instead of snapping the taps.
    var findNext by remember { mutableStateOf(false) }
    // The next empty-court second only moves the circles onto the paint, for checking before Save court.
    var snapOnlyNext by remember { mutableStateOf(false) }
    var snapshotRetried by remember { mutableStateOf(false) }
    // Set when the system, not the user, stopped the watching; the camera's return starts it again.
    var resumeWatching by remember { mutableStateOf(false) }
    // Pieces with no shuttle in flight, kept but not checked: the heat saved, for the screen.
    var quietSkipped by remember { mutableStateOf(0) }
    var midRallySkipped by remember { mutableStateOf(0) }
    var readyCheck by remember { mutableStateOf(false) }
    // Set by Find court & start in the ready check: watching starts as soon as the court is found.
    var startAfterFind by remember { mutableStateOf(false) }
    // Shown once the court is saved, while moving the phone is still easy.
    var placementTips by remember { mutableStateOf<List<String>>(emptyList()) }
    // Watching, with nobody found for a while: shots are not counted then, so the screen says so.
    var playersMissing by remember { mutableStateOf(false) }
    var snapshotRetryWaiting by remember { mutableStateOf(false) }
    // Start watching was refused for want of a court: the plain choice to watch anyway, for trying it out.
    var offerNoCourt by remember { mutableStateOf(false) }
    var lineCheckNext by remember { mutableStateOf(false) }
    // The next clip is a setup scan: the phone swept across the court, then held on the playing view.
    var scanNext by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanId by remember { mutableStateOf(0) }
    var snapped by remember { mutableStateOf(restored && cornerPrefs(context).getBoolean("snapped", false)) }
    // Kept as they change, so closing the app at any point reopens on the same court.
    LaunchedEffect(courtSaved, snapped, singles) {
        cornerPrefs(context).edit().putBoolean("court_saved", courtSaved).putBoolean("snapped", snapped).putBoolean("singles", singles).apply()
    }
    var lighting by remember { mutableStateOf<String?>(null) }
    val recorderRef = remember { arrayOfNulls<com.courtcommander.capture.Recorder>(1) }
    var phoneCalls by remember { mutableStateOf(cornerPrefs(context).getBoolean("phone_calls", true)) }
    // Automatic rallies: the phone films the whole session in segments and finds each landing itself.
    // Automatic is the default: nobody has to touch the phone between points. It needs the phone to make the calls.
    var autoMode by remember { mutableStateOf(phoneCalls && cornerPrefs(context).getBoolean("auto", true)) }
    var segmentsChecked by remember { mutableStateOf(0) }
    var autoRallies by remember { mutableStateOf(0) }
    var segmentsQueued by remember { mutableStateOf(0) }
    // The last segment handed to the caller, which the next one borrows the end of.
    val autoPrevious = remember { mutableStateOf<SavedRally?>(null) }
    // The last two automatic segments, oldest first, with whether each was called: kept back from the
    // match footage so Check last rally can read them again.
    val recent = remember { ArrayDeque<Pair<SavedRally, Boolean>>() }
    var recentCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }

    /** Hands every held segment to the match footage, in filming order; called ones are there already. */
    fun flushRecent() {
        while (recent.isNotEmpty()) recent.removeFirst().let { (r, called) -> if (!called) MatchFootage.keep(context, r, called = false) }
        recentCount = 0
    }

    fun holdRecent(r: SavedRally, called: Boolean) {
        recent.addLast(r to called)
        while (recent.size > 2) recent.removeFirst().let { (old, oldCalled) -> if (!oldCalled) MatchFootage.keep(context, old, called = false) }
        recentCount = recent.size
    }

    // Full-match shrinking waits while the camera records, so line calls get the decoders.
    LaunchedEffect(camState) { MatchFootage.recording = camState == CamState.RECORDING }
    // Watching a match: the tracker runs for it, and the screen dims after a while, since the display
    // phone is where the match is seen. A touch anywhere brings full brightness back for a while.
    val watchingNow = autoMode && camState == CamState.RECORDING
    LaunchedEffect(watchingNow) {
        SessionLog.event(if (watchingNow) "watching_start" else "watching_stop", "court_saved" to courtSaved, "editing" to editing)
        // Watching uses the court as saved: circles left draggable (on 8 Dec, after starting from the
        // off-the-paint warning) could be knocked mid-match and change every call after.
        if (watchingNow) editing = false
        playersMissing = false
        while (watchingNow) {
            kotlinx.coroutines.delay(1_000)
            playersMissing = (PlayerTracker.playersMissingMs() ?: 0L) > PlayerTracker.PLAYERS_LOST_MS
        }
    }
    androidx.compose.runtime.SideEffect { PlayerTracker.watching = watchingNow }
    var touchedAt by remember { mutableStateOf(0L) }
    val dimActivity = context as? android.app.Activity
    LaunchedEffect(watchingNow, touchedAt) {
        val window = dimActivity?.window ?: return@LaunchedEffect
        fun brightness(b: Float) { window.attributes = window.attributes.apply { screenBrightness = b } }
        brightness(android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        if (!watchingNow) return@LaunchedEffect
        kotlinx.coroutines.delay(DIM_AFTER_MS)
        brightness(DIM_BRIGHTNESS)
    }
    DisposableEffect(Unit) {
        onDispose {
            PlayerTracker.watching = false
            dimActivity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
        }
    }

    // Leaving Play lets the held segments go, so none is left behind as an uncalled clip in History.
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            flushRecent()
            MatchFootage.recording = false // the camera closes with Play, so waiting parts may shrink now
        }
    }

    // One rally at a time: each call already uses the decoder and most of the CPU.
    val phoneWorker = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    // A video picked for replay is copied in first: the picker's link may not last, and replay reads it again and again.
    val pickReplay = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = "Copying the video for replay…"
        phoneWorker.execute {
            val copy = runCatching {
                java.io.File(Replay.dir(context), "replay-${System.currentTimeMillis()}.mp4").also { f ->
                    // One picked video at a time is kept: they are large.
                    Replay.dir(context).listFiles()?.forEach { it.delete() }
                    context.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                }
            }
            mainHandler.post {
                copy.onSuccess { Replay.use(it) }.onFailure { message = "Could not read that video: ${it.message}" }
            }
        }
    }
    // A call already running finishes and stays saved beside its clip; nothing new starts once Play is left.
    androidx.compose.runtime.DisposableEffect(phoneWorker) { onDispose { phoneWorker.shutdown() } }

    /**
     * The empty court filmed at this Save court, which spares each call a full decoding pass to
     * build a background. Only valid while the court is the snapped one it was filmed with.
     * Called on the worker thread: it reads a 2 MB file.
     */
    fun emptyCourtNow() = if (snapped && courtSaved) CourtSnapshot.loadBackground(context) else null

    // The rally being played, every shot found so far, placed in time as each segment is checked.
    var liveRally by remember { mutableStateOf<List<TimedShot>>(emptyList()) }
    // Segments not yet checked, read on the call worker: shots for the strip are only fitted when it
    // has caught up, so they never hold back a call.
    val waiting = remember { java.util.concurrent.atomic.AtomicInteger(0) }

    /** Adds a segment's shots to the live rally panel, in playing order. Called on the call worker. */
    fun showLive(stories: List<com.courtcommander.court.RallyStory>, video: java.io.File) {
        val shots = LiveRally.timed(stories, video)
        if (shots.isNotEmpty()) mainHandler.post { liveRally = LiveRally.merge(liveRally, shots); liveRallyFeed.value = liveRally }
    }



    // In challenge mode the last call waits here, unseen, until a player challenges it.
    var challengeable by remember { mutableStateOf<Shown?>(null) }
    // A rally the line call has decided, waiting out its few seconds to be cancelled.
    // The latest automatic point, already on the score, while its Undo is offered.
    var autoPoint by remember { mutableStateOf<AutoPoint?>(null) }
    // The point the shown call's rally stands on, however it got there, so the card never waits on a tap.
    var cardPoint by remember { mutableStateOf<Pair<RallyCall, AutoPoint>?>(null) }
    LaunchedEffect(Unit) { Scoreboard.loadSettings(context) }
    // Points live tracking gave, newest last: the full check of the same rally, seconds later, then
    // corrects one it disagrees with instead of scoring the rally a second time.
    val livePoints = remember { ArrayDeque<LivePoint>() }

    // A rally whose winner was not seen, held unscored for the next serve to decide (the owner's rule):
    // given at once, a best guess was wrong in 18 of 29 serve checks on the 7 Dec replay.
    var waitingServe by remember { mutableStateOf<RallyWon?>(null) }
    // The last automatic point given, for the next serve to check.
    var lastAwarded by remember { mutableStateOf<AutoPoint?>(null) }

    /** Puts an automatic point on the score now, with its Undo offered for [UNDO_S]. */
    fun award(a: AutoPoint) {
        lastAwarded = a
        Scoreboard.point(a.team, "auto: ${a.reason}")
        a.pointsAfter = Scoreboard.pointsPlayed()
        Stings.play(context, Sting.POINT)
        message = "Point to ${Scoreboard.withSide(a.team)}, from the ${a.reason}."
        autoPoint = a
    }

    /** Takes [a] off the score, if nothing has been scored since; true when it was. */
    fun takeBack(a: AutoPoint): Boolean {
        if (a.pointsAfter != Scoreboard.pointsPlayed()) return false
        Scoreboard.undo()
        if (autoPoint === a) autoPoint = null
        return true
    }

    /**
     * A rally the full check decided, by its call or its story. When live tracking already scored the
     * same rally (its landing within a metre, in the last minute and a half), the same winner needs
     * nothing more and a different one replaces it, while that point is still the latest; otherwise
     * it scores as before. Returns the point this rally stands on afterwards, for the call card to show.
     *
     * While Court Read watches, a point is only from a serve to the rally's end (the owner's rule): a
     * check of a rally Court Read never saw served (a pass dropped, a knock-up) gives none.
     */
    fun fromFullCheck(team: com.courtcommander.court.Team, landing: Pair<Double, Double>?, reason: String, call: RallyCall?): AutoPoint? {
        val now = android.os.SystemClock.uptimeMillis()
        val byLanding = landing?.let { (x, y) ->
            livePoints.lastOrNull { lp -> val l = lp.landing; l != null && now - lp.at < LIVE_MATCH_MS && kotlin.math.hypot(l.first - x, l.second - y) < LIVE_MATCH_M }
        }
        // One point a rally: a check is of the rally Court Read scored last, landing seen or not. Matched by
        // landing alone, most checks found nothing and scored again (9 Dec: 32 points for 13 rallies). Each
        // Court Read point is checked once; only when Court Read gave none is a new point given.
        val live = byLanding ?: livePoints.lastOrNull { now - it.at < LIVE_MATCH_MS }
        if (live == null) {
            // A sure call of the rally held for the serve scores it now.
            if (waitingServe != null && call != null && (call.label == "IN" || call.label == "OUT")) {
                SessionLog.event("call_decides", "rally" to waitingServe?.number, "team" to team)
                waitingServe = null
                return AutoPoint(team, reason, call).also(::award)
            }
            if (PlayerTracker.watching) {
                SessionLog.event("check_without_serve", "team" to team, "why" to reason)
                return null
            }
            return AutoPoint(team, reason, call).also(::award)
        }
        livePoints.remove(live)
        if (live.point.team == team) {
            // Already on the score: the card shows it, with Undo while the live point's Undo still could.
            val same = AutoPoint(team, reason, call).also { it.pointsAfter = live.point.pointsAfter }
            if (autoPoint === live.point && call != null) autoPoint = same
            return same
        }
        // Points played since: the players have moved on, and so does the score.
        if (!takeBack(live.point)) {
            SessionLog.event("live_point_disagrees", "live" to live.point.team, "check" to team)
            return live.point
        }
        return AutoPoint(team, "$reason, correcting Court Read", call).also(::award)
    }

    // Points played at the last serve live tracking saw: the same at the next serve means the rally
    // in between was never scored, and the side serving now won it.
    var pointsAtLiveServe by remember { mutableStateOf<Int?>(null) }
    // Once live tracking reports serves, the full check's later reading of the same serves is left out.
    var liveServes by remember { mutableStateOf(false) }
    LaunchedEffect(liveServe) {
        val sv = liveServe ?: return@LaunchedEffect
        liveServe = null
        if (!watchingNow) return@LaunchedEffect
        liveServes = true
        val before = pointsAtLiveServe
        val waited = waitingServe
        waitingServe = null
        if (waited != null && voice != VoiceMode.CHALLENGE && (before == null || before == Scoreboard.pointsPlayed())) {
            // The rally held for this serve: whoever serves now won it.
            Scoreboard.serverWon(sv.near)?.let { t ->
                SessionLog.event("serve_decides", "rally" to waited.number, "guess" to waited.team, "server" to t)
                award(AutoPoint(t, "serve: ${Scoreboard.name(t)} served next, so won that rally", null))
            }
        } else if (before != null && before == Scoreboard.pointsPlayed() && voice != VoiceMode.CHALLENGE) {
            Scoreboard.serverWon(sv.near)?.let { t -> award(AutoPoint(t, "serve: ${Scoreboard.name(t)} served the next rally", null)) }
        } else if (before != null && before + 1 == Scoreboard.pointsPlayed() && voice != VoiceMode.CHALLENGE) {
            // The rally's winner serves the next one: the serve checks the point given for the rally before.
            // A sure IN or OUT call stands; a point Court Read read or guessed is moved when the serve says otherwise.
            val last = lastAwarded
            val sure = last?.call?.label.let { it == "IN" || it == "OUT" }
            if (last != null && !sure && takeBack(last)) {
                val t = Scoreboard.serverWon(sv.near)
                if (t != null && t != last.team) {
                    SessionLog.event("serve_check", "given" to last.team, "server" to t, "result" to "corrected")
                    award(AutoPoint(t, "serve: ${Scoreboard.name(t)} served next, so won that rally", null))
                } else {
                    // The serve agrees, or cannot say: the point goes back as it was.
                    SessionLog.event("serve_check", "given" to last.team, "server" to t, "result" to if (t == null) "unclear" else "agrees")
                    Scoreboard.point(last.team, "auto: ${last.reason}")
                    last.pointsAfter = Scoreboard.pointsPlayed()
                }
            }
        }
        pointsAtLiveServe = Scoreboard.pointsPlayed()
        // With the rally before scored, the server should stand in the service court their score says.
        // A serve from the other one means the score is a point out: said, not changed, since the
        // serve's side across the court is read less surely than its end.
        val x = sv.x
        val st = Scoreboard.state
        val atServingEnd = if (sv.near) Scoreboard.nearTeamNow() else Scoreboard.nearTeamNow().other
        if (x != null && st.winner == null && st.server == atServingEnd) {
            val fits = com.courtcommander.court.Serve.courtFits(x, sv.near, st.serveFromRight)
            SessionLog.event("serve_court", "rally" to sv.number, "server" to st.server, "should_be" to if (st.serveFromRight) "right" else "left", "x" to "%.2f".format(x), "fits" to fits)
            if (fits == false) {
                val should = if (st.serveFromRight) "right" else "left"
                val was = if (should == "right") "left" else "right"
                message = "${Scoreboard.name(st.server)} served from the $was court; at ${st.current.of(st.server)} it should be the $should. Check the score."
            }
        }
    }
    fun scoreLive(w: RallyWon) {
        val a = AutoPoint(w.team, w.why?.let { "Court Read: $it" } ?: if (w.guessed) "Court Read best guess" else "Court Read", null)
        award(a)
        livePoints.addLast(LivePoint(a, w.landing, android.os.SystemClock.uptimeMillis()))
        while (livePoints.size > LIVE_POINTS_KEPT) livePoints.removeFirst()
    }
    // An unsure ending (near a line, or on the hitter's own half) waiting for a tap. Its own state, so
    // the wait is not cancelled when the next rally's result arrives in liveWon.
    var unsureWon by remember { mutableStateOf<RallyWon?>(null) }
    LaunchedEffect(liveWon) {
        val w = liveWon ?: return@LaunchedEffect
        liveWon = null
        // Live tracking also runs while the picture is only on screen (court setup, the ready check). On
        // 9 Dec a replay scored eleven points before Start watching was tapped: only a match being watched scores.
        if (!watchingNow) return@LaunchedEffect
        if (voice == VoiceMode.CHALLENGE || !Scoreboard.autoPoints || Scoreboard.state.winner != null) return@LaunchedEffect
        // A rally whose winner was not seen waits for the next serve, which says who won it.
        if (w.guessed) {
            waitingServe = w
            SessionLog.event("point_waits", "rally" to w.number, "guess" to w.team)
            message = "Rally ${w.number}: winner not seen, the next serve decides the point."
            return@LaunchedEffect
        }
        scoreLive(w)
    }
    LaunchedEffect(waitingServe) {
        val w = waitingServe ?: return@LaunchedEffect
        // No serve seen in time (game over, the phone moved): the best guess, so the match never stalls.
        kotlinx.coroutines.delay(WAIT_SERVE_S * 1000L)
        if (waitingServe === w && watchingNow && Scoreboard.state.winner == null) {
            waitingServe = null
            SessionLog.event("serve_not_seen", "rally" to w.number, "guess" to w.team)
            scoreLive(w)
        }
    }
    LaunchedEffect(unsureWon) {
        val w = unsureWon ?: return@LaunchedEffect
        // Untouched, the best guess scores so play is not held up; the line call seconds later still corrects it.
        val played = Scoreboard.pointsPlayed()
        message = "Unsure point: tap the winner, or in $GUESS_WAIT_S s it goes to ${Scoreboard.withSide(w.team)}."
        kotlinx.coroutines.delay(GUESS_WAIT_S * 1000L)
        if (Scoreboard.pointsPlayed() == played && Scoreboard.state.winner == null) scoreLive(w)
        if (unsureWon === w) unsureWon = null
    }
    LaunchedEffect(shown) {
        val s = shown ?: return@LaunchedEffect
        if (!Scoreboard.autoPoints || s.challenged) return@LaunchedEffect
        kotlinx.coroutines.delay(CARD_HOLD_S * 1000L)
        if (shown === s) shown = null
    }
    LaunchedEffect(autoPoint) {
        val a = autoPoint ?: return@LaunchedEffect
        kotlinx.coroutines.delay(UNDO_S * 1000L)
        if (a.call != null && shown?.call === a.call) shown = null
        if (autoPoint === a) autoPoint = null
    }

    // Rally endings and serves already used, so a story read again never scores twice.
    val storyPointsOffered = remember { HashSet<String>() }
    // Points played when the last serve was seen: unchanged at the next serve means that rally was
    // never scored, by a call or by hand.
    var pointsAtServe by remember { mutableStateOf<Int?>(null) }

    /**
     * Scores rallies from their stories, in the order they were played: a rally that ended in the
     * net or dropped on the toucher's own side, and, from each serve, the rally before it if nothing
     * scored it: the rally's winner serves next. Called on the call worker. [calledLast]: the last
     * story's rally was just called, and its point is the one counting down, after its serve.
     */
    fun scoreFromStories(stories: List<com.courtcommander.court.RallyStory>, video: java.io.File, calledLast: Boolean = false) {
        if (stories.isEmpty()) return
        mainHandler.post {
            if (voice == VoiceMode.CHALLENGE) return@post
            for ((i, s) in stories.withIndex()) {
                val key = "${video.name}:${s.shots.firstOrNull()?.startFrame}"
                if (!storyPointsOffered.add(key)) continue
                if (!liveServes) Scoreboard.serveWinner(s)?.let { server ->
                    // The call just scored came after this serve: not yet played then.
                    val afterServe = calledLast && i == stories.lastIndex && autoPoint?.call != null
                    val played = Scoreboard.pointsPlayed() - (if (afterServe) 1 else 0)
                    if (pointsAtServe == played) {
                        val why = "serve: ${Scoreboard.name(server)} served the next rally"
                        if (afterServe) {
                            // The call's Undo stays for its own rally; the one before is given now.
                            Scoreboard.point(server, "auto: $why")
                            message = "Point to ${Scoreboard.name(server)}, from the $why."
                        } else {
                            award(AutoPoint(server, why, null))
                        }
                        pointsAtServe = played + 1
                    } else {
                        pointsAtServe = played
                    }
                }
                if (s.end == com.courtcommander.court.RallyEnd.NET || s.end == com.courtcommander.court.RallyEnd.OWN_SIDE) {
                    val team = Scoreboard.storyWinner(s) ?: continue
                    val what = if (s.end == com.courtcommander.court.RallyEnd.NET) "shuttle into the net" else "shuttle dropped on the hitter's side"
                    fromFullCheck(team, s.landing, what, null)
                }
            }
        }
    }

    /**
     * Fits every shot of a rally already called and saves its story beside the clip. Runs on the
     * call worker after the call is shown, so the call never waits for it.
     */
    fun saveStory(video: java.io.File, tell: (() -> List<com.courtcommander.court.RallyStory>)?) {
        val stories = tell?.let { runCatching(it).getOrNull() }.orEmpty()
        if (stories.isEmpty()) return
        showLive(stories, video)
        scoreFromStories(stories, video, calledLast = true)
        runCatching { StoryFile.write(storyFileOf(video), stories) }.onSuccess { mainHandler.post { storiesSaved++ } }
    }

    /** Shows and speaks a new call, or, in challenge mode, keeps it quietly for a challenge. */
    fun present(s: Shown) {
        Scoreboard.lastCall = s.call
        val lx = s.call.landingX
        val ly = s.call.landingY
        if (lx != null && ly != null) PlayerTracker.markLanding(lx, ly, s.call.label)
        // A call no one can see yet (challenge mode) gives no point: the players have not agreed to it.
        // Live tracking may already have scored this rally; the call then confirms or corrects it.
        val winner = if (voice != VoiceMode.CHALLENGE) Scoreboard.autoWinner(s.call) else null
        val landing = if (lx != null && ly != null) lx to ly else null
        val onScore = if (winner != null) fromFullCheck(winner, landing, "${s.call.label} call", s.call)
        else if (voice == VoiceMode.CHALLENGE) null
        else Scoreboard.guessWinner(s.call)?.let { t ->
            // Not sure enough to call, but read on one side of the line: scored now by that reading, so
            // play is not held up waiting for a tap, with Undo if the players saw it otherwise.
            val read = "%.0f cm %s".format(kotlin.math.abs(s.call.marginCm), if (s.call.marginCm >= 0) "IN" else "OUT")
            // Like any check: it confirms or corrects the rally Court Read scored, and scores only one it did not.
            fromFullCheck(t, landing, "unsure call, read as $read", s.call)
        } ?: if (Scoreboard.autoPoints) {
            // No landing to read (NO CALL with nothing seen): the rally Court Read scored stands, if any.
            val now = android.os.SystemClock.uptimeMillis()
            livePoints.lastOrNull { now - it.at < LIVE_MATCH_MS }?.let { livePoints.remove(it); it.point }
        } else null
        cardPoint = onScore?.let { s.call to it }
        SessionLog.event("call_card", "label" to s.call.label, "point" to (onScore?.team ?: "none"), "why" to (onScore?.reason ?: ""))
        if (voice == VoiceMode.CHALLENGE) {
            challengeable = s
        } else {
            shown = s
            Announcer.announce(context, s.call)
        }
    }

    fun refresh() {
        ralliesRead++
    }

    fun courtJson() = link.courtJson(
        mode.width, mode.height,
        outerView().map { turn.toBuffer(it).let { p -> p.u.toFloat() to p.v.toFloat() } },
        courtLens()?.toFloat(),
        singles,
        corners.subList(4, 6).map { turn.toBuffer(it).let { p -> p.u.toFloat() to p.v.toFloat() } }.takeIf { usePosts },
        measuredVt ?: shuttle.terminalVelocity,
    ).let { json ->
        org.json.JSONObject(json).apply {
            if (snapped) put("snapped", true)
            if (courtBend != 0.0) put("lens_bend", courtBend)
            // Which way the corners were turned into recorded pixels: a wrong turn swaps across and down,
            // and is invisible on screen, so it is kept with every clip for checking.
            put("view_turn", turn.degrees)
            put("shuttle_colour", ShuttleColour.load(context).key)
            // Which phone of two this court belongs to, so the clips say so when the two are combined.
            if (sideRole) put("two_phone", org.json.JSONObject().put("role", "side").put("placement", TwoPhone.placement(context).name).put("on_mains_right", TwoPhone.onMainsRight(context)))
        }.toString()
    }

    fun connect() {
        link.address = address
        linkStatus = "Connecting…"
        link.health { r ->
            connected = r.isSuccess
            linkStatus = r.fold({ "Connected" }, { "Not reachable: ${it.message}" })
            if (connected && courtSaved) link.sendCourt(courtJson()) { courtSent = it.isSuccess }
        }
    }

    /** Tripod advice from the saved corners; a grid search of a few thousand spots, so off the main thread. */
    fun checkPlacement() {
        // The coach works in the upright view, so its "left", "tilt" and "level" match what the user sees.
        val px = (outerView() + corners.subList(4, 6)).map { turn.toUpright(it) }
        val focal = courtLens()
        val posts = px.drop(4).takeIf { usePosts }
        placement = "Checking the placement…"
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        kotlin.concurrent.thread(isDaemon = true) {
            val text = runCatching {
                // Post tops measure this lens on court, so they win over the phone's own figure here too.
                val cam = CameraPose.fromCorners(px.take(4), turn.uprightWidth, turn.uprightHeight, if (posts != null) null else focal, posts)
                val advice = Coach.advise(cam, stand.limits)
                val way = Coach.orientation(cam, stand.limits)
                // On the synthetic clips a call's uncertainty came out close to one pixel's width on the
                // floor, so cm per pixel stands in for the expected ± until real chalk marks calibrate it.
                // A line is judged well when a typical near-line landing (2 to 3 cm off) is clear of 2 sigma.
                val expected = advice.now.cmPerPx.entries.joinToString(", ") { (line, cm) ->
                    "$line ±${"%.1f".format(cm)}" + when {
                        cm <= 1.5 -> " (good)"
                        cm <= 3.0 -> " (fair)"
                        else -> " (often TOO CLOSE)"
                    }
                }
                // Turning the phone comes first when it helps, since every other step depends on the framing.
                (listOfNotNull(way.text.takeIf { way.suggest != null }) + advice.steps +
                    listOfNotNull(way.text.takeIf { way.suggest == null }) + "Expected accuracy (estimate): $expected cm" +
                    listOfNotNull(advice.predicted?.let { "After the move, the worst line: ±${"%.1f".format(it.worstCmPerPx)} cm" }))
                    .joinToString("\n")
            }.getOrElse { "Could not work out the placement: ${it.message}" }
            main.post { placement = text }
        }
    }

    // Re-check the placement shortly after the corners stop moving, so the advice follows the tripod.
    LaunchedEffect(corners.toList(), usePosts, route) {
        if (!editing) return@LaunchedEffect
        kotlinx.coroutines.delay(700)
        checkPlacement()
    }

    fun saveCourt() {
        checkPlacement()
        paintMatch = courtLines?.takeIf { it.fits }?.cam?.let { cam -> CourtSnapshot.loadBackground(context)?.let { bg -> paintMatchOf(cam, bg, turn) } }
        // Off the paint: maybe the court was set with the phone turned another way, or the screen's turn was
        // read stale (on 8 Dec the Razr filmed level but saved its court turned a quarter, and nothing was
        // counted). The same court turned in the camera's own pixels is tried; one clearly on the paint is used.
        if ((paintMatch ?: 1.0) < MIN_PAINT_MATCH) CourtSnapshot.loadBackground(context)?.let { bg ->
            turnedOntoPaint(outerView().map(turn::toBuffer), bg, turn.width, turn.height, lensPx, courtBend, paintMatch ?: 0.0)?.let { (fixed, m) ->
                SessionLog.event("court_turned_onto_paint", "from" to paintMatch?.let { "%.2f".format(it) }, "to" to "%.2f".format(m))
                placeCircles(fixed.map(turn::toView))
                paintMatch = m
                message = "The court was turned against the camera; set it right: ${"%.0f".format(m * 100)}% of its lines are on the paint."
            }
        }
        SessionLog.event("court_saved", "paint_match" to paintMatch?.let { "%.2f".format(it) }, "circles_on" to nearLine.name)
        placementTips = courtLines?.takeIf { it.fits }?.cam?.let { placementTipsFor(it.position, courtBend) }.orEmpty()
        // A new court is a new test: checks against the last one say nothing about this one.
        cornerPrefs(context).edit().remove("accuracy").apply()
        saveCorners(context, corners, turn)
        trustPaint(false)
        cornerPrefs(context).edit().putBoolean("posts", usePosts).putBoolean("extras", useExtras).putFloat("bend", courtBend.toFloat()).putString("marks", marksToString(marks)).apply()
        courtSaved = true
        courtSent = false
        editing = false
        message = listOfNotNull("Court saved.", cameraSpot, "Start a rally.").joinToString(" ")
        if (connected) link.sendCourt(courtJson()) { r ->
            courtSent = r.isSuccess
            if (r.isFailure) message = "Court saved on the phone; the laptop did not get it: ${r.exceptionOrNull()?.message}"
        }
    }

    fun startLineCheck() {
        val recorder = recorderRef[0] ?: return
        if (camState != CamState.READY) return
        lineCheckNext = true
        message = "Line check: filming one second. Keep everyone off the court."
        recorder.startRecording()
        mainHandler.postDelayed({ recorder.stopRecording() }, 1200)
    }

    fun onLineCheck(clip: Clip) {
        message = "Finding the shuttle…"
        val court = courtJson()
        phoneWorker.execute {
            val r = runCatching { LineCheckRunner.run(context, clip.video, court) }
            mainHandler.post {
                clip.video.delete()
                clip.frameLog.delete()
                r.onSuccess { found ->
                    if (found == null) {
                        message = "No shuttle found near a line. Stand it on a line, in view, and try again."
                    } else {
                        shown = Shown(found, null)
                        val line = if (found.landingX != null && found.landingY != null) nearestLine(found.landingX, found.landingY, found.singles).name else "line"
                        // Every check since the court was saved adds to the accuracy test for this hall.
                        val checks = AccuracyTest.decode(cornerPrefs(context).getString("accuracy", null)) + AccuracyTest.Check(line, found.marginCm, found.label)
                        cornerPrefs(context).edit().putString("accuracy", AccuracyTest.encode(checks.takeLast(ACCURACY_KEPT))).apply()
                        val sum = AccuracyTest.summary(checks.takeLast(ACCURACY_KEPT))
                        SessionLog.event("line_check", "line" to line, "margin_cm" to found.marginCm, "label" to found.label)
                        message = "Line check: ${found.label}, ${"%.1f".format(kotlin.math.abs(found.marginCm))} cm " +
                            "${if (found.marginCm >= 0) "inside" else "outside"} the $line. A shuttle on the line must be IN; " +
                            "TOO CLOSE means move the camera closer to that line." +
                            (sum?.let { s ->
                                "\nAccuracy test: ${s.checks} spots, ${s.calledIn} called IN, ${"%.1f".format(s.meanOffCm)} cm off on average" +
                                    (s.worstLine?.let { w -> ", worst ${"%.1f".format(s.worstOffCm)} cm at the ${w.lowercase().replace('_', ' ')}" } ?: "") +
                                    (if (s.checks < ACCURACY_ENOUGH) ". Try ${ACCURACY_ENOUGH - s.checks} more spots, on different lines." else ".")
                            } ?: "")
                    }
                }.onFailure { message = "Line check failed: ${it.message}" }
            }
        }
    }

    /** Off by more than this, no camera sees these circles as a court: some are not on their line ends. */
    fun maxCourtErrorPx() = MAX_COURT_ERROR_SHARE * maxOf(turn.uprightWidth, turn.uprightHeight)
    val notACourt = "These circles do not make a court from where this phone stands: at least one is not on its line end. " +
        "Each circle must sit exactly where two painted lines meet. If a corner is out of view, move the phone further back " +
        "or higher until the whole court is in the picture, then place the circles again."

    /**
     * Puts the circles in court order by where they sit on screen, and refuses circles no real camera
     * could see as a court.
     */
    fun cornersReady(): Boolean {
        // Corners out of view are allowed: the court fit below checks that the four still make a court a
        // real camera could see, and the drawn lines show whether the ones in view sit on the paint.
        val focal = courtLens()
        if (nearLine != com.courtcommander.court.NearLine.BASELINE) {
            // Circles on a near line assume the phone is behind that baseline.
            orderForLine(corners.take(4), nearLine).forEachIndexed { i, o -> corners[i] = o }
            cameraSpot = null
            // The outer corners worked out from them must still be a court some camera could see
            // from where this phone stands; circles off the line ends give one no camera can.
            val outer = com.courtcommander.court.CornerLabels.label(outerView().map { turn.toUpright(it) }, turn.uprightWidth, turn.uprightHeight, focal)
            if (outer == null || outer.errorPx > maxCourtErrorPx()) {
                editing = true
                message = notACourt
                return false
            }
            // Side view circles that put the phone between the sidelines, behind a baseline, were placed
            // for another view: the court comes out standing on its side across the picture.
            val sport = com.courtcommander.court.Sport.BADMINTON
            if (nearLine == com.courtcommander.court.NearLine.SIDE_HALF && outer.camera.x in 0.0..sport.width) {
                editing = true
                message = "These circles put the phone behind a baseline, not beside the court. For a phone behind the court choose Baseline " +
                    "(or a service line, or Any 4 crossings) under Circles on, and place the circles again."
                return false
            }
            return true
        }
        // All four outer corners: named by where a camera could stand, so a corner spot works too.
        val px = corners.take(4).map { turn.toUpright(it) }
        val posts = corners.drop(4).take(2).map { turn.toUpright(it) }.takeIf { usePosts && it.size == 2 }
        val named = com.courtcommander.court.CornerLabels.label(px, turn.uprightWidth, turn.uprightHeight, if (posts != null) null else focal, posts)
        if (named == null || named.errorPx > maxCourtErrorPx()) {
            editing = true
            message = notACourt
            return false
        }
        if (sideRole) {
            // A side camera's court is the main phone's court: its corners are numbered as the main phone
            // numbers them, from which side of it this phone stands. Seen from the side, which end is
            // which cannot be told from the picture; the user's answer settles it.
            TwoPhone.mainOrder(context, corners.take(4).toList()).forEachIndexed { i, o -> corners[i] = o }
            cameraSpot = cameraSpotText(named.camera)
            return true
        }
        if (!named.sure) {
            editing = true
            message = "From here the app cannot tell which way the court runs. Turn on Net posts 5 and 6, put them on the tops of the posts, then save."
            return false
        }
        val old = corners.toList()
        named.corners.forEachIndexed { i, k -> corners[i] = old[k] }
        named.posts?.forEachIndexed { i, k -> corners[4 + i] = old[4 + k] }
        cameraSpot = cameraSpotText(named.camera)
        if (useExtras) {
            // The court through all eight points: each tap's error averages out, and the far corners,
            // small and squashed from a corner, lean on the sharper points mid-court.
            val refit = com.courtcommander.court.CourtPoints.refitWithExtras(
                corners.take(4).map { turn.toUpright(it) }, corners.subList(6, 10).map { turn.toUpright(it) },
            )
            refit.corners.forEachIndexed { i, p -> corners[i] = Offset((p.u / turn.uprightWidth).toFloat(), (p.v / turn.uprightHeight).toFloat()) }
            val off = refit.leftOut.joinToString(" and ") { "${it + 7}" }
            cameraSpot = listOfNotNull(
                cameraSpot,
                if (refit.leftOut.isEmpty()) "All eight points agree within %.1f px.".format(refit.rmsPx)
                else "Point $off is not on a service line end, so it was left out.",
            ).joinToString(" ")
        }
        return true
    }

    // Why Save court just refused, shown over the camera: under it, the reason went unseen.
    var courtRefused by remember { mutableStateOf<String?>(null) }

    fun startSaveCourt(find: Boolean = false) {
        // Circles set or snapped another way replace the pinned court.
        cornerPrefs(context).edit().putBoolean(PINNED, false).apply()
        if (!find && !cornersReady()) {
            SessionLog.event("court_refused", "why" to message, "circles_on" to nearLine.name)
            courtRefused = message
            return
        }
        val recorder = recorderRef[0]
        if (recorder == null || camState != CamState.READY) {
            if (find) message = "Find court needs the camera ready." else saveCourt()
            return
        }
        snapshotNext = true
        findNext = find
        // A Snap to paint whose clip never came back must not turn this save into another snap.
        snapOnlyNext = false
        editing = false
        snapshotRetried = false
        message = "Filming one second of the empty court: keep players and shuttles off it…"
        recorder.startRecording()
    }

    /** Replay only: the court saved with the replayed clip, set up as if it had just been found. */
    fun useReplayCourt(file: java.io.File) {
        val video = Replay.video ?: return
        message = "Setting the court saved with ${video.name}…"
        phoneWorker.execute {
            val r = runCatching {
                val o = org.json.JSONObject(file.readText())
                val a = o.getJSONArray("corners")
                val corners = (0 until 4).map { a.getJSONArray(it).let { p -> com.courtcommander.court.Pixel(p.getDouble(0), p.getDouble(1)) } }
                // The video's own empty court, so the paint check looks at the court this video shows.
                // A court a person checked by hand stays. Any other saved court was placed by the circles of
                // that day, often off the paint (9 Dec: the 7 Dec court sat 80 px left of its net posts), so
                // the court finder looks too. Players standing on the lines can hide them in one video, so
                // each of the replay's videos is tried (a few, spread through it) and the surest court kept.
                val tries = if (o.has("hand_fixed")) listOf(video) else Replay.videos.let { vs ->
                    if (vs.size <= REPLAY_FIND_TRIES) vs else List(REPLAY_FIND_TRIES) { vs[it * (vs.size - 1) / (REPLAY_FIND_TRIES - 1)] }
                }
                var best: Pair<com.courtcommander.court.SureCourt.Found, com.courtcommander.court.GrayFrame>? = null
                var firstBg: com.courtcommander.court.GrayFrame? = null
                for (v in tries) {
                    val bg = runCatching { CourtSnapshot.background(v) }.getOrNull() ?: continue
                    if (firstBg == null) firstBg = bg
                    if (o.has("hand_fixed")) break
                    val f = runCatching { com.courtcommander.court.SureCourt.find(bg.width, bg.height, bg.pixels, turn.degrees, com.courtcommander.court.SureCourt.GUESS_SURE) }.getOrNull()
                    SessionLog.event("replay_court_find", "video" to v.name, "turn" to turn.degrees, "sure" to f?.sure?.let { "%.2f".format(it) })
                    if (f != null && (best == null || f.sure > best.first.sure)) best = f to bg
                }
                val found = best?.first
                // How well a court sits on the paint of [bg]: null when no camera could see it as placed.
                fun paintOf(cs: List<com.courtcommander.court.Pixel>, bend: Double, bg: com.courtcommander.court.GrayFrame?): Double? = runCatching {
                    val lines = courtLinesFor(cs.map(turn::toView), emptyList(), false, turn, lensPx, bend)?.takeIf { it.fits } ?: return@runCatching null
                    bg?.let { paintMatchOf(lines.cam, it, turn) } ?: 0.0
                }.getOrNull()
                val savedBend = o.optDouble("lens_bend", 0.0)
                val savedCorners = corners
                val savedPaint = paintOf(corners, savedBend, firstBg)
                val foundPaint = found?.let { paintOf(it.corners, it.bend, best?.second) }
                // Sure: used. A guess: used when the saved court is not on this picture at all (2 Dec: its
                // lines ran off the picture), or the guess sits on the paint better than it.
                val savedFits = savedPaint != null
                val use = found?.takeIf { it.sure >= com.courtcommander.court.SureCourt.MIN_SURE || !savedFits || (foundPaint ?: -1.0) > (savedPaint ?: -1.0) }
                CourtSnapshot.saveBackground(context, (if (use != null) best?.second else null) ?: firstBg ?: CourtSnapshot.background(video))
                SessionLog.event("replay_court_pick", "file" to file.name, "hand_fixed" to o.has("hand_fixed"), "best_sure" to found?.sure?.let { "%.2f".format(it) }, "saved_paint" to savedPaint?.let { "%.2f".format(it) }, "found_paint" to foundPaint?.let { "%.2f".format(it) }, "use" to (if (use != null) "found" else "saved"))
                // The finder cannot place every view (2 Dec: the phone stood beside the court by the wall),
                // but the saved court is near: it is pulled onto the painted lines, as Snap to paint does,
                // and kept when it then sits on the paint better.
                val snapped = if (use != null || firstBg == null) null else runCatching {
                    com.courtcommander.court.CourtRefine.refineBent(firstBg.width, firstBg.height, firstBg.pixels, savedCorners, savedBend, giveUpAtNanos = System.nanoTime() + REPLAY_SNAP_NS)
                }.getOrNull()
                val snappedPaint = snapped?.let { paintOf(it.corners, it.bend, firstBg) }
                if (snapped != null) SessionLog.event("replay_court_snap", "saved_paint" to savedPaint?.let { "%.2f".format(it) }, "snapped_paint" to snappedPaint?.let { "%.2f".format(it) })
                when {
                    use == null && snapped != null && (snappedPaint ?: -9.0) > (savedPaint ?: -9.0) -> Triple(snapped.corners, snapped.bend, "snapped")
                    use == null -> Triple(savedCorners, savedBend, "saved")
                    use.sure >= com.courtcommander.court.SureCourt.MIN_SURE -> Triple(use.corners, use.bend, "found")
                    else -> Triple(use.corners, use.bend, "guessed")
                }
            }
            mainHandler.post {
                r.onSuccess { (cs, bend, how) ->
                    courtBend = bend
                    val outer = cs.map(turn::toView)
                    // As for a found court: circles on the nearest line whose ends are in view. Left on the line
                    // used last, they were rebuilt into corners some 50 px off through a strong lens bend.
                    val line = circlesInView(outer)?.first
                    val seen = if (line == null) crossingsInView(outer) else null
                    if (seen != null) marks = seen
                    (line ?: com.courtcommander.court.NearLine.CROSSINGS.takeIf { seen != null })?.let { l -> nearLine = l; cornerPrefs(context).edit().putString("near_line", l.name).apply() }
                    placeCircles(outer, courtBend, turn.uprightWidth, turn.uprightHeight)
                    snapped = true
                    saveCourt()
                    trustPaint(true)
                    SessionLog.event("replay_court", "file" to file.name, "court" to how, "paint_match" to paintMatch?.let { "%.2f".format(it) })
                    message = when (how) {
                        "found" -> "Court found on the video and set. Start watching to play the video as live."
                        "snapped" -> "The court saved with this video was pulled onto the painted lines and set. Start watching to play the video as live."
                        "guessed" -> "The court saved with this video is not in its picture, so the court finder's best guess is set: check the lines sit on the paint, then Start watching."
                        else -> "Court saved with ${video.name} in use. Start watching to play the video as live."
                    }
                }.onFailure { message = "Could not use that court: ${it.message}" }
            }
        }
    }

    // A replay sets its own court as it is chosen: tapping for it was easy to miss, and a session then
    // ran on the court left from another day.
    LaunchedEffect(Replay.video) {
        val v = Replay.video ?: return@LaunchedEffect
        // Its own court, or, for a match's pieces (kept without one), the court saved nearest in time that day
        // beside the loose clips: the phone stood in the same place all session.
        val file = java.io.File(v.parentFile, v.nameWithoutExtension + ".court.json").takeIf { it.exists() }
            ?: nearestDayCourt(v) ?: return@LaunchedEffect
        // The court left from the last session is not this video's: unsaved until this one is set, so
        // the half minute the finder takes can neither show it nor start watching on it (9 Dec: 2 Dec
        // played under the 3 Dec court).
        courtSaved = false
        message = "Finding the court on ${v.name}…"
        useReplayCourt(file)
    }

    // Bumped when a court is kept, so the court buttons see it.
    var slotsKept by remember { mutableStateOf(0) }

    fun keepSlot(n: Int) {
        CourtSlots.keep(context, n)
        slotsKept++
        SessionLog.event("court_kept", "slot" to n)
        message = "Kept as Court $n. Next time the phone stands here, tap Court $n."
    }

    fun useSlot(n: Int) {
        if (!CourtSlots.use(context, n)) {
            message = "Nothing kept as Court $n yet: save a court, then Keep as $n."
            return
        }
        val p = cornerPrefs(context)
        val pinned = p.getBoolean(PINNED, false)
        singles = p.getBoolean("singles", false)
        usePosts = p.getBoolean("posts", false)
        useExtras = p.getBoolean("extras", false)
        courtBend = p.getFloat("bend", 0f).toDouble()
        nearLine = com.courtcommander.court.NearLine.entries.firstOrNull { it.name == p.getString("near_line", null) } ?: com.courtcommander.court.NearLine.BASELINE
        marks = marksFrom(p.getString("marks", null))
        loadCorners(context, turn).forEachIndexed { i, o -> corners[i] = o }
        courtSaved = false
        courtSent = false
        snapped = false
        SessionLog.event("court_slot_used", "slot" to n, "pinned" to pinned)
        if (pinned) {
            // A court pinned by hand is used as it was set: snapping its corners to the paint would undo
            // the far half Match far side fitted. If the tripod moved, Drag court sets it again.
            snapped = true
            saveCourt()
            message = "Court $n loaded as you pinned it. If the lines are off the paint, the phone moved: tap Drag court."
            return
        }
        // The tripod never stands exactly where it did: today's empty court settles the kept circles on
        // today's paint, and the paint check then measures this court, not the kept picture.
        startSaveCourt()
    }

    /** Drag court: films a second of the empty court, then opens it for pinning the court by hand. */
    fun startDragCourt() {
        val recorder = recorderRef[0]
        if (recorder == null || camState != CamState.READY) {
            val last = CourtSnapshot.loadBackground(context)
            if (last == null) message = "Drag court needs the camera ready." else dragPicture = last
            return
        }
        snapshotNext = true
        dragNext = true
        findNext = false
        snapOnlyNext = false
        snapshotRetried = false
        message = "Filming one second of the empty court for Drag court: keep players and shuttles off it…"
        recorder.startRecording()
    }

    fun startLab() {
        val recorder = recorderRef[0]
        if (recorder == null || camState != CamState.READY) {
            message = "The setup lab needs the camera ready."
            return
        }
        snapshotNext = true
        dragNext = true
        labNext = true
        findNext = false
        snapOnlyNext = false
        snapshotRetried = false
        message = "Filming one second of the court for the setup lab: keep shuttles off it. For Stand on the corners, two players stand still on the near corners of the service box…"
        recorder.startRecording()
    }

    /** Saves a court pinned in Drag court as the court in use, corners exactly as fitted. */
    fun usePinned(c: PinnedCourt) {
        c.outer.forEachIndexed { i, o -> corners[i] = o }
        c.postTops?.forEachIndexed { i, o -> corners[4 + i] = o }
        nearLine = com.courtcommander.court.NearLine.BASELINE
        usePosts = c.postTops != null
        useExtras = false
        courtBend = c.bend
        cornerPrefs(context).edit().putString("near_line", nearLine.name).putString(PIN_STATE, c.state).putBoolean(PINNED, true).apply()
        snapped = true
        SessionLog.event("court_pinned", "on_paint" to "%.2f".format(c.share), "bend" to c.bend, "posts" to usePosts)
        saveCourt()
        message = "Court saved from your pins (${(c.share * 100).toInt()}% of lines on paint). Keep it as Court 1, 2 or 3 to use it again."
    }

    /**
     * Snap to paint: films a second of the court, as Save court does, and moves the circles so every
     * drawn line sits on the painted ones, corners out of view included; nothing is saved, so the
     * result can be checked first.
     */
    fun startSnap() {
        val recorder = recorderRef[0]
        if (recorder == null || camState != CamState.READY) {
            message = "Snap to paint needs the camera ready."
            return
        }
        snapshotNext = true
        findNext = false
        snapOnlyNext = true
        snapshotRetried = false
        message = "Filming one second of the court to find its lines: keep players and shuttles off it…"
        recorder.startRecording()
    }

    /**
     * The empty-court second is timed from when recording really starts, not from the tap: a hot
     * phone can take most of a second to start its encoder, and a stop sent too soon leaves a clip
     * with no frames. A clip that still fails is filmed once more before giving up.
     */
    fun onSnapshotCamera(state: CamState, text: String) {
        if (!snapshotNext) return
        when (state) {
            CamState.RECORDING -> mainHandler.postDelayed({ recorderRef[0]?.stopRecording() }, SNAPSHOT_MS)
            CamState.ERROR -> if (!snapshotRetried) {
                snapshotRetried = true
                snapshotRetryWaiting = true
                message = "The camera was slow to start; filming the empty court again…"
            } else {
                snapshotNext = false
                dragNext = false
                labNext = false
                findNext = false
                snapOnlyNext = false
                message = "Could not film the empty court ($text). Wait a few seconds, then tap Save court again; if the phone is hot, let it cool first."
            }
            CamState.READY -> if (snapshotRetryWaiting) {
                snapshotRetryWaiting = false
                recorderRef[0]?.startRecording()
            }
            CamState.OPENING -> Unit
        }
    }

    fun finishScan() {
        if (!scanning) return
        scanning = false
        message = "Hold still on the playing view…"
        val recorder = recorderRef[0] ?: return
        mainHandler.postDelayed({ recorder.stopRecording() }, 1_500)
    }

    /** Starts a setup scan: filming while the player turns the phone across the court on the tripod. */
    fun startScan() {
        val recorder = recorderRef[0]
        if (recorder == null || camState != CamState.READY) {
            message = "Scan court needs the camera ready."
            return
        }
        if (autoMode) {
            // Automatic rallies cut the recording into segments, which would split the sweep.
            message = "Switch to Manual to scan the court, then back to Automatic for the match."
            return
        }
        scanNext = true
        scanning = true
        editing = false
        val id = ++scanId
        message = "Scanning. Keep the phone on the tripod and turn it slowly: across to one side of the court, " +
            "over to the other side, low enough to see the near corners, then back to the view you will play with. Tap Done there."
        recorder.startRecording()
        // A scan left running stops itself; a minute is several slow sweeps.
        mainHandler.postDelayed({ if (scanning && scanId == id) finishScan() }, 60_000)
    }

    fun onScan(clip: Clip) {
        message = "Following the sweep and finding the court…"
        val focal = route?.let { focalPx(context, it, mode.width) }?.toDouble()
        phoneWorker.execute {
            val r = runCatching { CourtScan.analyse(context, clip, turn.degrees, focal).also { CourtSnapshot.saveBackground(context, it.snapshot.background) } }
            mainHandler.post {
                clip.video.delete()
                clip.frameLog.delete()
                r.onSuccess { found ->
                    val outer = orderCourtCorners(found.snapshot.corners.map(turn::toView))
                    // The circles go on the nearest line whose ends are in view, as for Find court.
                    circlesInView(outer)?.let { (line, _) -> nearLine = line; cornerPrefs(context).edit().putString("near_line", line.name).apply() }
                    courtBend = 0.0
                    placeCircles(outer)
                    snapped = true
                    lighting = found.snapshot.light.advice.joinToString("\n")
                    saveCourt()
                    message = "Court found from the scan and saved. ${found.aim.text}"
                }.onFailure {
                    editing = true
                    message = when (it) {
                        is com.courtcommander.court.SweepScan.Lost -> it.message ?: "The sweep could not be followed."
                        is com.courtcommander.court.SweepScan.NoCourt ->
                            "No court found in the sweep. Turn slowly enough to see every line, keep players off the court, " +
                                "and take in all four corners; or place the circles by hand."
                        else -> "The scan failed: ${it.message}"
                    }
                }
            }
        }
    }

    fun onSnapshot(clip: Clip) {
        if (dragNext) {
            dragNext = false
            val lab = labNext
            labNext = false
            message = if (lab) "Opening the setup lab…" else "Opening Drag court…"
            phoneWorker.execute {
                val bg = runCatching { CourtSnapshot.background(clip.video).also { CourtSnapshot.saveBackground(context, it) } }
                mainHandler.post {
                    bg.onSuccess { if (lab) { labPicture = it; message = "Pick a way to set the court." } else { dragPicture = it; message = "Drag the court's crossings onto the paint." } }
                        .onFailure { message = "Drag court could not read the empty court: ${it.message}" }
                    clip.video.delete()
                    clip.frameLog.delete()
                }
            }
            return
        }
        val find = findNext
        findNext = false
        val snapOnly = snapOnlyNext
        snapOnlyNext = false
        val taps = if (find) null else outerView().map { turn.toBuffer(it) }
        message = if (find) "Looking for the court and checking the lights…" else "Finding the court lines and checking the lights…"
        phoneWorker.execute {
            val r = runCatching { CourtSnapshot.analyse(clip.video, taps, turn.degrees).also { CourtSnapshot.saveBackground(context, it.background) } }
            mainHandler.post {
                r.onSuccess { snap ->
                    // Snapped taps keep the order the corners were named in. A court found with no taps is named
                    // by where a camera could stand to see it, so one found from beside it keeps its shape.
                    val view = snap.corners.map(turn::toView)
                    val named = if (find) com.courtcommander.court.CornerLabels.label(view.map { turn.toUpright(it) }, turn.uprightWidth, turn.uprightHeight, bend = snap.bend) else null
                    val outer = when {
                        !find -> view
                        named != null && named.sure -> named.corners.map { view[it] }
                        else -> orderCourtCorners(view)
                    }
                    // A found court goes on the nearest line whose ends are in view; saved taps stay on their line.
                    if (find) {
                        val line = circlesInView(outer)?.first
                        // No line with both ends in view, as from beside the court: circles on crossings that are.
                        val seen = if (line == null) crossingsInView(outer) else null
                        if (seen != null) marks = seen
                        (line ?: com.courtcommander.court.NearLine.CROSSINGS.takeIf { seen != null })?.let { l -> nearLine = l; cornerPrefs(context).edit().putString("near_line", l.name).apply() }
                    }
                    courtBend = snap.bend
                    placeCircles(outer, courtBend, turn.uprightWidth, turn.uprightHeight)
                    if (snapOnly) {
                        editing = true
                        courtSaved = false
                        snapped = false
                        message = if (snap.shiftPx < SNAP_NOTHING_PX) {
                            "The circles did not move: either they already sit on the lines, or the lines are too far from them to find. " +
                                "Drag them closer to the painted line ends and snap again."
                        } else {
                            "Snapped: circles moved ${"%.0f".format(snap.shiftPx)} px onto the painted lines" +
                                (if (snap.bend != 0.0) ", and the lines bent to follow this lens" else "") +
                                ". Check the drawn lines sit on the paint (white, not red), then Save court."
                        }
                        clip.video.delete()
                        clip.frameLog.delete()
                        return@post
                    }
                    snapped = true
                    lighting = snap.light.advice.joinToString("\n")
                    saveCourt()
                    if (find) trustPaint(true)
                    // Watching starts once this post is done, after the setup clip is cleared away below.
                    val startNow = find && startAfterFind
                    if (startNow) {
                        startAfterFind = false
                        SessionLog.event("find_and_start", "found" to true)
                        mainHandler.post {
                            autoPrevious.value = null // each watching session is its own chain
                            flushRecent()
                            recorderRef[0]?.startRecording()
                            message = "Court found and saved; watching started."
                        }
                    }
                    message = if (find) "Court found and saved, near circles on the ${nearLine.label.lowercase()} line. Check the drawn lines sit on the paint, far baseline included, then start." else
                        listOfNotNull("Court saved; corners moved ${"%.1f".format(snap.shiftPx)} px onto the lines.", cameraSpot, "Start a rally.").joinToString(" ")
                }.onFailure {
                    if (snapOnly) {
                        editing = true
                        message = "Snap to paint could not read the court: ${it.message}. Drag the circles by hand."
                        clip.video.delete()
                        clip.frameLog.delete()
                        return@post
                    }
                    if (startAfterFind) {
                        startAfterFind = false
                        SessionLog.event("find_and_start", "found" to false)
                    }
                    if (it is CourtSnapshot.NoCourt) {
                        // Nothing saved: the taps were never the user's, so there is nothing to fall back on.
                        editing = true
                        message = "Not sure where the court is, so nothing was saved. Keep everyone off the court and try Find court again, " +
                            "or drag the circles onto the court by hand and tap Save court; if the near corners are out of view, put 1 and 2 on a service line."
                        clip.video.delete()
                        clip.frameLog.delete()
                        return@post
                    }
                    snapped = false
                    saveCourt()
                    message = "Court saved from your taps; the lines could not be found: ${it.message}"
                }
                clip.video.delete()
                clip.frameLog.delete()
            }
        }
    }

    fun applyDrop(r: DropResult) {
        message = r.message
        if (r.ok) {
            measuredVt = r.terminalVelocity
            ShuttleType.saveMeasured(context, r.terminalVelocity)
            courtSaved = false // the court json carries the fall speed, so the next save picks it up
            saveCourt()
            message = r.message
        }
    }

    fun onDrop(clip: Clip) {
        val drop = RallyStore.attachCourt(clip.video, courtJson()).also { it.markDrop() }
        if (!connected) {
            message = "Drop saved. It is checked when the phone reaches the laptop."
            return
        }
        message = "Checking the drop on the laptop…"
        link.sendDrop(drop) { r -> r.onSuccess(::applyDrop).onFailure { message = "Drop saved; not checked yet: ${it.message}" } }
    }

    // The screen follows the phone while the court is being set up; once it is saved, or while
    // filming, it holds still, because a turn would no longer match the saved court.
    val activity = context as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(courtSaved, camState == CamState.RECORDING, Replay.video) {
        activity?.requestedOrientation =
            // A replayed video was filmed with the phone on its side; shown upright it would be squeezed,
            // and every court position read as from an upright phone. Either way round: the replay's turn is
            // always none (see turn above), and the screen turns its picture with it.
            if (Replay.video != null) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else if (courtSaved || camState == CamState.RECORDING) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        onDispose { activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR }
    }

    /** Segments shorter than a typical rally gap keep each landing's approach in the same file most of the time. */
    val segmentSeconds = MatchFootage.PIECE_SECONDS

    fun setAuto(on: Boolean) {
        autoMode = on
        cornerPrefs(context).edit().putBoolean("auto", on).apply()
        // A new session starts a new chain: never borrow the end of a segment filmed earlier.
        autoPrevious.value = null
        flushRecent()
    }

    /**
     * Looks again at the last two segments as one stretch of play, with a background from the clip
     * itself rather than the saved empty court, which follows lights that changed since. A landing a
     * player hid is predicted from the flight before it, with a wider error bar. Says what it found
     * either way, so a missed rally is never silent.
     */
    fun checkLastRally() {
        val held = recent.toList()
        if (checking || held.isEmpty()) return
        val last = held.last().first
        val prev = held.getOrNull(held.size - 2)?.first
        checking = true
        message = "Checking the last rally…"
        phoneWorker.execute {
            var tell: (() -> List<com.courtcommander.court.RallyStory>)? = null
            val r = runCatching {
                PhoneCaller.call(
                    last, requireLanding = true, before = prev?.video,
                    borrowSeconds = MatchFootage.PIECE_SECONDS + 1.0, landingInBorrowed = true,
                    predictHidden = true, fallSpeedSigma = ShuttleType.fallSpeedSigma(context),
                    storyLater = { tell = it },
                )
            }
            mainHandler.post {
                checking = false
                r.onSuccess {
                    // Older held segments go first, so the match footage stays in filming order.
                    while (recent.isNotEmpty() && recent.first().first !== last) {
                        recent.removeFirst().let { (old, called) -> if (!called) MatchFootage.keep(context, old, called = false) }
                    }
                    recent.clear()
                    MatchFootage.keep(context, last, called = true)
                    holdRecent(last, true)
                    autoRallies++
                    present(Shown(it, last.video))
                    message = if (it.landingHidden) "Landing hidden, predicted from the flight: ${it.label}" else "Found it: ${it.label}"
                }.onFailure {
                    val seen = (it as? PhoneCaller.NoLanding)?.framesTracked ?: 0
                    message = when {
                        it !is PhoneCaller.NoLanding -> "Could not check the last rally: ${it.message}"
                        seen < com.courtcommander.court.FlightFit.MIN_FRAMES -> "No landing found: the shuttle was not seen in the last ${held.size * MatchFootage.PIECE_SECONDS} seconds."
                        else -> "No landing found: the shuttle was followed for $seen frames, but where it landed was hidden or out of view."
                    }
                }
                refresh()
            }
            if (r.isSuccess) saveStory(last.video, tell)
        }
    }

    /** One segment of continuous recording: call it if a rally ended in it, otherwise keep it as match footage. */
    fun onAutoSegment(clip: Clip) {
        if (!courtSaved) {
            // Kept, never deleted: footage can be checked later against a court saved afterwards.
            message = "Recording kept, but nothing is called: the court is not saved. Stop watching, Find court, check the lines sit on the paint, then Save court."
            return
        }
        val rally = RallyStore.attachCourt(clip.video, courtJson())
        // A side camera calls nothing itself: it follows the shuttle in each piece and sends what it saw
        // to the main phone, which calls and scores with both views.
        if (sideRole) {
            SideLink.sendPiece(context, rally)
            return
        }
        // Segments arrive in order and are called in order on one thread, so the one before is known here.
        val before = autoPrevious.value
        autoPrevious.value = rally
        // Live tracking watched this whole piece, and a little before it, and followed no shuttle in
        // flight: rest, picking the shuttle up, talking. Kept like any piece, but the 240 fps check (the
        // phone's biggest heat) is skipped. Any doubt and the piece is checked as before.
        val pieceStart = android.os.SystemClock.uptimeMillis() - (segmentSeconds + QUIET_MARGIN_S) * 1000L
        if (PlayerTracker.quietSince(pieceStart)) {
            SessionLog.event("piece_skipped_quiet", "file" to clip.video.name)
            quietSkipped++
            holdRecent(rally, false)
            return
        }
        val arrivedAt = android.os.SystemClock.uptimeMillis()
        fun check() {
            segmentsQueued++
            waiting.incrementAndGet()
            phoneWorker.execute {
                // With a side phone linked, its piece for these seconds is waited for, so the shots are told
                // from both views live; it arrives a few seconds after this one, and is not waited on for long.
                if (mainRole && SideLink.connected) {
                    // The main phone never waits for the side phone: every piece is checked at once from this
                    // phone's own view, and the side phone's piece is used only if it is already here. On 8 Dec
                    // waiting for it made every live result 14 to 37 s late, and it never once arrived in time.
                    val got = SideFusion.waitForSide(rally.frames, 0L)
                    SessionLog.event("side_piece_wait", "file" to rally.video.name, "arrived" to got, "secs" to (android.os.SystemClock.uptimeMillis() - arrivedAt) / 1000.0)
                }
                // A hot phone that has fallen behind drops old pieces rather than queueing them: each check
                // adds heat, the heat stalls live tracking, and a stalled tracker sends every piece here.
                // A piece where live tracking saw a rally end is still checked, unless the queue is so long
                // its call would come minutes late.
                val behind = waiting.get() - 1
                val rallyEnded = PlayerTracker.rallyEndedIn(arrivedAt - (segmentSeconds + QUIET_MARGIN_S) * 1000L, arrivedAt + LONG_SESSION_WAIT_MS)
                if (DeviceGuard.status.hotNow && (behind >= HOT_BACKLOG_MAX || (behind >= HOT_BACKLOG && !rallyEnded))) {
                    SessionLog.event("piece_skipped_backlog", "file" to rally.video.name, "waiting" to behind, "rally_ended" to rallyEnded)
                    waiting.decrementAndGet()
                    mainHandler.post {
                        segmentsQueued--
                        midRallySkipped++
                        holdRecent(rally, false)
                        refresh()
                    }
                    return@execute
                }
                var tell: (() -> List<com.courtcommander.court.RallyStory>)? = null
                // Segments filmed since this one, still waiting: the further behind, the fewer frames looked at.
                val stride = maxOf(strideFor(waiting.get() - 1), heatStride(DeviceGuard.status.warmNow, DeviceGuard.status.hotNow))
                val checkStart = android.os.SystemClock.uptimeMillis()
                val r = runCatching {
                    PhoneCaller.call(
                        rally, requireLanding = true, emptyCourt = emptyCourtNow(), before = before?.video, storyLater = { tell = it }, stride = stride,
                        // Kept with the piece, so History can open the match shot by shot without checking it again.
                        onShots = { s -> if (s.isNotEmpty()) runCatching { VideoImport.writeShots(rally.video, s) } },
                    )
                }
                SessionLog.event(
                    "piece_checked", "file" to rally.video.name, "stride" to stride, "waiting" to (waiting.get() - 1),
                    "secs" to (android.os.SystemClock.uptimeMillis() - checkStart) / 1000.0,
                    "result" to r.fold({ it.label }, { if (it is PhoneCaller.NoLanding) "no landing" else "error: ${it.message}" }),
                )
                mainHandler.post {
                    segmentsQueued--
                    segmentsChecked++
                    r.onSuccess {
                        // Held segments are older than this rally, so they join the match footage first.
                        flushRecent()
                        MatchFootage.keep(context, rally, called = true)
                        holdRecent(rally, true)
                        autoRallies++
                        present(Shown(it, rally.video))
                        message = "Rally ${autoRallies}: ${it.label}, called ${"%.0f".format(it.secondsToCall)} s after it was filmed"
                    }.onFailure {
                        // No landing, or too little of the shuttle to fit: not a finished rally. Held back for a
                        // while, for the next segment to read its end and for Check last rally.
                        holdRecent(rally, false)
                        // Anything else means the check itself broke; saying so beats a court that silently finds nothing.
                        if (it !is PhoneCaller.NoLanding) message = "Could not check part ${segmentsChecked}: ${it.message ?: it.javaClass.simpleName}"
                    }
                    refresh()
                }
                waiting.decrementAndGet()
                // A called rally keeps its story with its clip. Play with no call is told too, even with
                // segments waiting: its serves and net or own-side endings are how those rallies get
                // their points.
                if (r.isSuccess) saveStory(rally.video, tell)
                else tell?.let { t ->
                    runCatching(t).getOrNull()?.takeIf { it.isNotEmpty() }?.let { st ->
                        showLive(st, rally.video)
                        scoreFromStories(st, rally.video)
                        // Play with no call is part of the match too: with its story beside it, the piece is
                        // kept at full quality and opens shot by shot from History.
                        runCatching { StoryFile.write(storyFileOf(rally.video), st) }
                    }
                }
            }
        }
        // A hot phone works as a long session does: re-checking every piece is the heaviest thing it
        // can do, and live tracking, which says where rallies ended, is what must keep running.
        if (!LongSession.on(context) && !DeviceGuard.status.hotNow) return check()
        // Long session: decided a few seconds late, once live tracking has had time to close a rally
        // that ended near this piece's end. Only a piece in which a rally ended gets the full check.
        val arrived = android.os.SystemClock.uptimeMillis()
        mainHandler.postDelayed({
            val from = arrived - (segmentSeconds + QUIET_MARGIN_S) * 1000L
            if (PlayerTracker.noRallyEndedIn(from, arrived)) {
                SessionLog.event("piece_skipped_mid_rally", "file" to rally.video.name)
                // Play in it still keeps it whole, for watching shot by shot from History later.
                if (PlayerTracker.flightSince(from)) runCatching { playMarkOf(rally.video).writeText("") }
                midRallySkipped++
                holdRecent(rally, false)
            } else check()
        }, LONG_SESSION_WAIT_MS)
    }

    fun onRally(clip: Clip) {
        if (autoMode && !snapshotNext && !dropNext && !lineCheckNext && !scanNext) return onAutoSegment(clip)
        if (scanNext) {
            scanNext = false
            return onScan(clip)
        }
        if (lineCheckNext) {
            lineCheckNext = false
            return onLineCheck(clip)
        }
        if (snapshotNext) {
            snapshotNext = false
            return onSnapshot(clip)
        }
        if (dropNext) {
            dropNext = false
            if (courtSaved) return onDrop(clip)
        }
        if (!courtSaved) {
            message = "Saved ${clip.video.name} without a court. Save the court first to get calls."
            return
        }
        val rally = RallyStore.attachCourt(clip.video, courtJson())
        lastSaved = rally
        markCm = ""
        refresh()
        if (phoneCalls) {
            message = "Calling on this phone…"
            phoneWorker.execute {
                var tell: (() -> List<com.courtcommander.court.RallyStory>)? = null
                val r = runCatching {
                    PhoneCaller.call(
                        rally,
                        emptyCourt = emptyCourtNow(),
                        storyLater = { tell = it },
                        onMoved = { px ->
                            mainHandler.post {
                                message = "The phone has moved since Save court (${"%.0f".format(px)} px): tap Set new court and save again. The last call may be off."
                            }
                        },
                    ) { f -> mainHandler.post { message = "Calling on this phone… ${(f * 100).roundToInt()}%" } }
                }
                mainHandler.post {
                    refresh()
                    r.onSuccess {
                        present(Shown(it, rally.video))
                        message = "Called on this phone in ${"%.0f".format(it.secondsToCall)} s: ${it.label}"

                    }.onFailure { message = "Rally saved; the phone could not call it: ${it.message}" }
                }
                if (r.isSuccess) saveStory(rally.video, tell)
            }
            return
        }
        if (!(connected && courtSent)) {
            message = "Rally saved. Calls come when the phone reaches the laptop."
            return
        }
        message = "Sending rally to the laptop…"
        link.sendRally(rally) { r ->
            refresh()
            r.onSuccess {
                present(Shown(it, rally.video))
                message = "Rally called: ${it.label}"
            }.onFailure { message = "Rally saved; no call yet: ${it.message}" }
        }
    }

    fun getCalls() {
        syncing = true
        link.sendSavedDrops(RallyStore.uncheckedDrops(outDir)) { d -> d.getOrNull()?.let(::applyDrop) }
        link.sendSaved(rallies, progress = { i, n -> message = "Calling saved rally ${i + 1} of $n…" }) { r ->
            syncing = false
            refresh()
            message = r.fold({ "Called $it saved rallies." }, { "Stopped: ${it.message}" })
            // The server now holds the last saved rally's court; send this one back for live calls.
            if (courtSaved && connected) link.sendCourt(courtJson()) { courtSent = it.isSuccess }
        }
    }

    // Purely visual: the laptop link is optional, so its panel starts folded.
    var laptopOpen by remember { mutableStateOf(false) }
    // Big camera for marking corners and watching; the options get most of the screen when wanted.
    var optionsOpen by remember { mutableStateOf(false) }
    val screenWidth = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
    androidx.compose.runtime.SideEffect { Chrome.bigCamera = !optionsOpen }
    DisposableEffect(Unit) { onDispose { Chrome.bigCamera = false } }

    val portrait = isPortrait()
    if (placementTips.isNotEmpty()) {
        PlacementTipsDialog(placementTips) { placementTips = emptyList() }
    }
    fun startWithoutCourt() {
        offerNoCourt = false
        editing = false
        shown = null
        autoPrevious.value = null
        flushRecent()
        message = "Watching without a court: shuttle, players and rally count work; no line calls, speeds or points."
        recorderRef[0]?.startRecording()
    }
    labPicture?.let { bg ->
        SetupLabDialog(
            bg, turn,
            onSave = { c -> labPicture = null; usePinned(c) },
            onUseDrag = { moving -> labPicture = null; dragFromLab = moving; dragPicture = bg },
            onCancel = { labPicture = null; message = "Setup lab closed; nothing changed." },
        )
    }
    dragPicture?.let { bg ->
        val fromLab = dragFromLab
        // From the lab each way starts afresh on the lab's picture, not from the court pinned last time.
        androidx.compose.runtime.key(bg, fromLab) {
            DragCourtDialog(
                bg, turn, if (fromLab != null) null else cornerPrefs(context).getString(PIN_STATE, null),
                onSave = { c -> dragPicture = null; dragFromLab = null; usePinned(c) },
                onCancel = { dragPicture = null; dragFromLab = null; message = "Drag court closed; nothing changed." },
                startMoving = fromLab == true,
                onAllWays = if (fromLab != null) ({ dragPicture = null; dragFromLab = null; labPicture = bg }) else null,
            )
        }
    }
    courtRefused?.let { why ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { courtRefused = null }) {
            Column(
                Modifier.fillMaxWidth().background(Palette.Ground, RowShape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("COURT NOT SAVED", style = CourtType.eyebrow, color = Palette.TooClose)
                Text(why, color = Palette.Chalk, fontSize = 15.sp)
                Text(
                    "Check Circles on matches where the phone stands: Baseline only when both near corners are in the picture. " +
                        "Or let the app find the court on its own, with nobody on it.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Fix circles", onClick = { courtRefused = null }, modifier = Modifier.weight(1f))
                    PrimaryButton(
                        "Find court",
                        onClick = { courtRefused = null; startSaveCourt(find = true) },
                        enabled = camState == CamState.READY,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
    if (readyCheck) {
        @Suppress("UNUSED_EXPRESSION") slotsKept
        ReadyCheckDialog(
            courtReady = courtReadyToWatch,
            paintMatch = paintMatch,
            paintOff = paintOff && !paintTrusted,
            onTrustPaint = {
                SessionLog.event("paint_trusted", "paint_match" to paintMatch?.let { "%.2f".format(it) })
                trustPaint(true)
            },
            keptCourts = (1..CourtSlots.COUNT).filter { CourtSlots.has(context, it) },
            onUseKept = { n -> readyCheck = false; useSlot(n) },
            onStartNoCourt = { readyCheck = false; startWithoutCourt() },
            onStart = {
                readyCheck = false
                autoPrevious.value = null // each watching session is its own chain
                flushRecent()
                recorderRef[0]?.startRecording()
            },
            onCancel = { readyCheck = false },
            onFindAndStart = {
                readyCheck = false
                startAfterFind = true
                startSaveCourt(find = true)
            },
        )
    }
    // Start or stop and the drop check sit beside or under the camera, never on it: over the
    // picture they hid the near corners and the near side's handle while the court was set.
    // The recorder is the one the camera pane hands over, kept in recorderRef.
    val actions = @Composable { startModifier: Modifier ->
        val recording = camState == CamState.RECORDING
        PrimaryButton(
            when {
                camState == CamState.RECORDING && dropNext -> "Stop drop"
                camState == CamState.RECORDING && autoMode -> "Stop watching"
                camState == CamState.RECORDING -> "Stop rally"
                autoMode -> "Start watching"
                else -> "Start rally"
            },
            enabled = camState == CamState.READY || camState == CamState.RECORDING,
            onClick = {
                shown = null
                resumeWatching = false
                if (camState == CamState.RECORDING) {
                    recorderRef[0]?.stopRecording()
                } else {
                    if (autoMode && !courtReadyToWatch) {
                        SessionLog.event("start_refused", "court_saved" to courtSaved, "fits" to (courtLines?.fits == true), "paint_match" to paintMatch?.let { "%.2f".format(it) })
                        // Watching without a court records pieces nothing can be called against: refuse,
                        // and say why, rather than film a session that comes to nothing. Trying the app out
                        // with no court to hand is still allowed, but only as a plain choice of its own.
                        editing = true
                        message = NO_COURT_TO_WATCH + if ((1..CourtSlots.COUNT).any { CourtSlots.has(context, it) }) " Or tap a kept court below (Court 1, 2, 3)." else ""
                        offerNoCourt = true
                        // The message alone sat below the camera, out of sight, and the button looked dead.
                        readyCheck = true
                        return@PrimaryButton
                    }
                    if (autoMode) {
                        // A last look at what the session depends on before it starts, not after it fails.
                        readyCheck = true
                        return@PrimaryButton
                    }
                    recorderRef[0]?.startRecording()
                }
            },
            icon = CourtIcons.Record,
            color = if (recording) Palette.Out else Palette.Accent,
            contentColor = if (recording) Palette.OnCall else Palette.OnAccent,
            large = true,
            modifier = startModifier,
        )
        if (camState == CamState.READY && offerNoCourt && autoMode && !courtReadyToWatch) {
            SecondaryButton(
                "Start without court (no calls)",
                onClick = ::startWithoutCourt,
                large = true,
                modifier = Modifier.background(Palette.Ground.copy(alpha = 0.85f), RoundedCornerShape(12.dp)),
            )
        }
        if (camState == CamState.READY && courtSaved) {
            SecondaryButton(
                "Drop check",
                onClick = {
                    dropNext = true
                    message = "Hold a shuttle about 2 m up in view, let it fall, wait until it lies still, then Stop drop."
                    recorderRef[0]?.startRecording()
                },
                large = true,
                modifier = Modifier.background(Palette.Ground.copy(alpha = 0.85f), RoundedCornerShape(12.dp)),
            )
        }
    }

    // One layout for both orientations: turning the phone moves the camera pane instead of
    // rebuilding it, so the camera does not reopen. Portrait gives the camera two thirds of the
    // height, since marking corners needs the court large, and the panel under it scrolls.
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            // Sees every touch before the buttons do, and lets it through untouched.
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    touchedAt = android.os.SystemClock.uptimeMillis()
                }
            }
        },
    ) {
        // The picture is what matters on court: thin margins, a thin edge, and most of the screen for it.
        SplitPanes(
            portrait, Modifier.fillMaxSize().padding(4.dp),
            secondWidth = if (optionsOpen) screenWidth * 0.55f else null,
            firstHeightFraction = if (optionsOpen) 0.34f else 0.76f,
            spacing = 6.dp,
            first = {
            FilmingPane(choice, object : CameraEvents {
                override fun onState(newState: CamState, text: String) {
                    if (newState != camState) SessionLog.event("camera", "state" to newState, "was" to camState, "text" to text)
                    // Watching cut off by the system, not by a tap: carry on once the camera is back.
                    if (camState == CamState.RECORDING && autoMode && !snapshotNext && (newState == CamState.ERROR || newState == CamState.OPENING)) resumeWatching = true
                    if (newState == CamState.READY && resumeWatching) {
                        SessionLog.event("watching_resumed")
                        resumeWatching = false
                        camState = newState
                        message = "Watching again: the camera was taken away for a moment"
                        recorderRef[0]?.startRecording()
                        return
                    }
                    camState = newState
                    if (newState != CamState.READY || message == "Opening camera") {
                        message = if (newState == CamState.READY && message == "Opening camera" && restored && courtSaved) {
                            "Court from last time is back. Check the white lines sit on the paint; if the phone moved, tap Set new court."
                        } else text
                    }
                    onSnapshotCamera(newState, text)
                }

                override fun onReady(ready: CameraRoute) {
                    route = ready
                }

                override fun onSaved(clip: Clip) = onRally(clip)

                override fun onSegment(clip: Clip) = onAutoSegment(clip)
            }, Modifier.fillMaxHeight().clip(CameraEdge).border(1.dp, Palette.Muted.copy(alpha = 0.35f), CameraEdge)) { recorder ->
                androidx.compose.runtime.SideEffect { recorderRef[0] = recorder }
                // Applied to every recorder, not only on a tap: the camera reopens after a rotation or a tab change.
                LaunchedEffect(recorder, autoMode) { recorder.setSegments(if (autoMode) segmentSeconds else null) }
                CourtOverlay(
                    corners, editing, usePosts, showExtras = useExtras, courtLines = courtLines,
                    sides = sideHandles(outerView(), 0.0, turn.uprightWidth, turn.uprightHeight),
                    onSideDrag = { side, step ->
                        placeCircles(moveSide(outerView(), side.side, side.at, step, 0.0, turn.uprightWidth, turn.uprightHeight))
                    },
                    onCourtDrag = { at, step -> placeCircles(dragCourt(outerView(), at, step, 0.0, turn.uprightWidth, turn.uprightHeight)) },
                    onCourtPinch = { scale -> placeCircles(pinchCourt(outerView(), scale, 0.0, turn.uprightWidth, turn.uprightHeight)) },
                ) { courtSaved = false; courtSent = false; snapped = false }
                if (!editing) ShuttleOverlay(shuttleMark)
                // Turns the drawn court a quarter turn on screen, for a court that comes up standing upright when
                // the real one lies across the picture; the circles follow, on whatever lines they sit.
                if (editing) {
                    IconButton(
                        onClick = {
                            // A quarter turn clockwise about the court's middle, on screen: a court drawn standing up
                            // in the picture comes to lie across it, its corners swung round to where the paint is.
                            // Turned in pixels, not view fractions, so a wide picture does not squash it.
                            val outer = outerView()
                            val w = turn.uprightWidth.toFloat()
                            val h = turn.uprightHeight.toFloat()
                            val cx = outer.map { it.x }.average().toFloat()
                            val cy = outer.map { it.y }.average().toFloat()
                            placeCircles(outer.map { o -> Offset(cx - (o.y - cy) * h / w, cy + (o.x - cx) * w / h) })
                            courtSaved = false
                        },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(44.dp)
                            .background(Palette.Ground.copy(alpha = 0.75f), CircleShape),
                    ) { Icon(CourtIcons.TurnCourt, contentDescription = "Turn the court", tint = Palette.Accent) }
                }
                // Each player's tag, with the name given to that tag when there is one.
                if (!editing && livePlayers.isNotEmpty()) {
                    // Tags only: the skeletons over a live picture were more clutter than help (9 Dec).
                    PlayersOverlay(livePlayers.map { p -> PlayerProfiles.name(context, p.label)?.let { n -> p.copy(label = "${p.label} · $n") } ?: p }, skeletons = false)
                }
                if (!editing && watchingNow && playersMissing) {
                    Text(
                        "Players not found for a few seconds: shots still count, but hitters and the court map need them. If it stays, move the phone higher or closer, or turn on more lights.",
                        color = Palette.Chalk, fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp)
                            .background(Palette.Out.copy(alpha = 0.85f), RowShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                // While watching, the court from above in a corner: where everyone is and where the calls landed.
                if (!editing && watchingNow && shown == null && courtMap != null) {
                    // A tap makes it big enough to read, another puts it back in the corner.
                    CourtMap(courtMap, Modifier.align(Alignment.BottomEnd).padding(8.dp).clickable { bigMap = !bigMap }.height(if (bigMap) 300.dp else 150.dp))
                }
                if (!editing && !courtReadyToWatch) {
                    CourtWarning(Modifier.align(Alignment.Center).padding(16.dp), saved = paintOff)
                }
                // Shots as they are played, from the preview; the strip below them still gets the exact 240 fps figures later.
                if (!editing && shown == null) {
                    Column(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RallyBadge(rallyLine)
                        ShotLines(liveShotLines)
                    }
                }
                if (shown == null) {
                    Column(Modifier.align(Alignment.TopStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // The far corners sit near the top of the picture, so the bug steps aside while they are placed.
                        // A side camera keeps no score of its own: it shows the main phone's instead.
                        if (!editing && !sideRole) ScoreBug(Scoreboard.state, Scoreboard.nameA, Scoreboard.nameB, live = camState == CamState.RECORDING, nearTeam = Scoreboard.nearTeamNow())
                    }
                }
                if (autoMode && !editing && shown == null && liveRally.isNotEmpty()) {
                    LiveRallyPanel(liveRally, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = if (portrait) 12.dp else 76.dp))
                }
                // The side phone of two shows what the main phone decides: the same rally, the same score.
                if (sideRole && !editing && SideLink.remoteRally.isNotEmpty()) {
                    LiveRallyPanel(SideLink.remoteRally, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = if (portrait) 12.dp else 76.dp))
                }
                if (sideRole) SideLink.remoteScore?.let { sc ->
                    val a = sc.optJSONObject("a")
                    val b = sc.optJSONObject("b")
                    Text(
                        "${a?.optString("name")} ${a?.optInt("points")} – ${b?.optInt("points")} ${b?.optString("name")}  ·  games ${a?.optInt("games")}–${b?.optInt("games")}",
                        color = Palette.Chalk, fontSize = 16.sp,
                        modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                            .background(Palette.Ground.copy(alpha = 0.8f), RowShape).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                // A point with no call card to count down on: the rally ended in the net or on its own side.
                autoPoint?.takeIf { it.call == null }?.let { a ->
                    StoryPointBanner(a, Modifier.align(Alignment.TopCenter).padding(12.dp)) {
                        message = if (takeBack(a)) "Point taken back: give the rally by hand." else "Points have been played since; fix the score on the Score tab."
                        autoPoint = null
                    }
                }
                if (voice == VoiceMode.CHALLENGE && shown == null) challengeable?.let { last ->
                    PrimaryButton(
                        "Challenge",
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                        onClick = {
                            // Spoken when the replay lands, not now: saying it first would spoil the review.
                            shown = last.copy(challenged = true)
                        },
                        color = Palette.TooClose,
                        contentColor = Palette.OnCall,
                        large = true,
                    )
                }
            }
        }) {
          Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The heat line, moved here from the top of the screen while the big camera has it all.
            if (!optionsOpen && !portrait) DeviceGuardBanner()
            // Outside the scroll, so the way to every option is always on screen.
            ViewSwitch(optionsOpen, onPick = { optionsOpen = it })
            // While the court is being set, finishing it is always in reach under the big camera.
            if (editing && !scanning) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Find court", onClick = { startSaveCourt(find = true) }, enabled = camState == CamState.READY, modifier = Modifier.weight(1f))
                PrimaryButton("Save court", onClick = { startSaveCourt() }, enabled = camState != CamState.RECORDING, modifier = Modifier.weight(1f))
            }
            // How this phone sees the court, chosen where the court is set rather than in Settings.
            if (editing && !scanning && camState != CamState.RECORDING) CourtViewChooser()
            // One scroll for the whole panel: on a short screen the switch and buttons must not pin the rest out of reach.
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!portrait) {
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        actions(Modifier.fillMaxWidth())
                    }
                }
                // Under the camera rather than on it, so the picture and the corner circles stay clear.
                ModeSwitch(
                    automatic = autoMode,
                    enabled = camState != CamState.RECORDING,
                    automaticAllowed = phoneCalls,
                    onPick = ::setAuto,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                // The two-phone link, under the camera where nothing covers it: the score box sits over the top of the picture.
                if (mainRole || sideRole) Text(
                    (if (sideRole) "Side camera · ${TwoPhone.placement(context).label} · ${mode.fps} fps · on the main phone's ${if (TwoPhone.onMainsRight(context)) "right" else "left"} · " else "Main phone · ") +
                        "Link: " + linkText(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (SideLink.connected) Palette.In else Palette.Out,
                )
                if (autoMode) Text(
                    "Checked $segmentsChecked segments, found $autoRallies rallies" + (if (segmentsQueued > 0) ", $segmentsQueued waiting" else "") +
                        (if (quietSkipped > 0) ", $quietSkipped quiet ones skipped to keep the phone cool" else "") +
                        (if (midRallySkipped > 0) ", $midRallySkipped mid-rally ones left to Court Read" else ""),
                    style = MaterialTheme.typography.bodySmall.merge(CourtType.number),
                    color = Palette.Muted,
                )
                // Between sessions only: answering while a match is filmed would take eyes off it.
                if (camState != CamState.RECORDING) {
                    SecondaryButton(
                        if (HallLearning.waiting > 0) "Help me get better: ${HallLearning.waiting} quick ${if (HallLearning.waiting == 1) "check" else "checks"}"
                        else "What the phone has learned",
                        onClick = { reviewing = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // Only when the last segment went uncalled: after a called rally there is nothing missed to find.
                if (autoMode && recentCount > 0 && recent.lastOrNull()?.second == false) {
                    SecondaryButton(
                        if (checking) "Checking the last rally…" else "Check last rally",
                        onClick = ::checkLastRally,
                        enabled = !checking,
                        icon = CourtIcons.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (portrait) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { actions(Modifier.weight(1f)) }
                }
                StatusLine(message, camState)
                // Testing live play at a desk: any video played here as if the camera were filming it.
                if (!scanning && camState != CamState.RECORDING) {
                    if (Replay.video == null) {
                        SecondaryButton("Test with a video (replay as live)", onClick = { pickReplay.launch("video/*") }, modifier = Modifier.fillMaxWidth())
                    } else {
                        // A clip the app filmed has its court saved beside it: for testing, that court can be
                        // used as it is, with the video's own empty court for the paint check.
                        val replayCourt = Replay.video?.let { v -> java.io.File(v.parentFile, v.nameWithoutExtension + ".court.json").takeIf { it.exists() } }
                        if (replayCourt != null) SecondaryButton("Use this video's saved court", onClick = { useReplayCourt(replayCourt) }, modifier = Modifier.fillMaxWidth())
                        SecondaryButton("Back to the camera (replaying ${Replay.video?.name})", onClick = { Replay.use(null) }, modifier = Modifier.fillMaxWidth())
                    }
                }
                // Shown whether or not a court is being set: it is a fresh start either way.
                if (!scanning && camState != CamState.RECORDING) {
                    PrimaryButton("Set up new court (lab)", onClick = { editing = false; startLab() }, enabled = camState == CamState.READY, modifier = Modifier.fillMaxWidth())
                }
                if (scanning) {
                    PrimaryButton("Done: hold still on the playing view", onClick = ::finishScan, modifier = Modifier.fillMaxWidth())
                } else if (editing) {
                    // The first thing to try: the app films a second of the empty court and finds it itself,
                    // or says it is not sure and leaves the circles to the user.
                    PrimaryButton(
                        "Find court automatically",
                        onClick = { startSaveCourt(find = true) },
                        enabled = camState == CamState.READY,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecondaryButton(
                        "Scan court: sweep the phone across it",
                        onClick = ::startScan,
                        enabled = camState == CamState.READY,
                        icon = CourtIcons.Refresh,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!scanning && camState != CamState.RECORDING) {
                    PrimaryButton("Drag court: pin it by hand", onClick = ::startDragCourt, enabled = camState == CamState.READY, modifier = Modifier.fillMaxWidth())
                }
                if (!scanning && editing) {
                    SecondaryButton("Snap to paint", onClick = ::startSnap, enabled = camState == CamState.READY, modifier = Modifier.fillMaxWidth())
                }
                if (!scanning && !editing) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The camera gets the room back: the circles are placed on the picture.
                    PrimaryButton("Set new court", onClick = { editing = true; optionsOpen = false }, enabled = camState != CamState.RECORDING, modifier = Modifier.weight(1f))
                    if (snapped) {
                        SecondaryButton("Line check", onClick = ::startLineCheck, enabled = camState == CamState.READY, modifier = Modifier.weight(1f))
                    }
                }

                if (!scanning && camState != CamState.RECORDING) {
                    @Suppress("UNUSED_EXPRESSION") slotsKept
                    // Tapping a court loads it and films a second to settle it; a saved court can be kept under a number.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        (1..CourtSlots.COUNT).forEach { n ->
                            SecondaryButton(
                                "Court $n",
                                onClick = { useSlot(n) },
                                enabled = camState == CamState.READY && CourtSlots.has(context, n),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (courtSaved && !editing) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            (1..CourtSlots.COUNT).forEach { n ->
                                SecondaryButton("Keep as $n", onClick = { keepSlot(n) }, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    lastSaved?.let { r ->
                        Panel(Modifier.fillMaxWidth(), border = Palette.Accent) {
                            SectionHeader("Chalk mark for the last rally")
                            SupportingText("Distance from the cork's mark to the nearest line. Leave it if you did not measure.")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = markCm,
                                    onValueChange = { markCm = it },
                                    label = { Text("cm") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.width(88.dp),
                                )
                                ChoiceChip("In", selected = !markOut, onClick = { markOut = false })
                                ChoiceChip("Out", selected = markOut, onClick = { markOut = true })
                            }
                            PrimaryButton(
                                "Save mark",
                                enabled = markCm.toDoubleOrNull() != null,
                                onClick = {
                                    val cm = markCm.toDouble().let { if (markOut) -it else it }
                                    r.saveTruth(cm)
                                    message = "Mark saved: ${"%.1f".format(kotlin.math.abs(cm))} cm ${if (markOut) "out" else "in"}"
                                    lastSaved = null
                                },
                            )
                        }
                    }

                    Panel(Modifier.fillMaxWidth()) {
                        SectionHeader("Setup")
                        if (mode is com.courtcommander.capture.RecordMode.Ordinary) {
                            SupportingText(
                                "This phone films ordinary video at ${mode.fps} fps: calls on clears and drops, " +
                                    "while fast smashes will mostly say TOO CLOSE or NO CALL. Score and replays work as usual.",
                                color = Palette.TooClose,
                            )
                        }
                        if (editing) {
                            SupportingText(setupHint(nearLine))
                            Label("Circles on")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                com.courtcommander.court.NearLine.entries.forEach { l ->
                                    ChoiceChip(l.label, selected = nearLine == l, onClick = {
                                        nearLine = l
                                        cornerPrefs(context).edit().putString("near_line", l.name).apply()
                                        courtSaved = false
                                    })
                                }
                            }
                            SupportingText("Near corners out of the picture? Choose a service line. Filming from beside the court? Choose Side view, or Any 4 crossings for any spot. The app works out where the other corners are.")
                            if (nearLine == com.courtcommander.court.NearLine.CROSSINGS) {
                                CrossingPicker(marks, activeMark, onActive = { activeMark = it }) { i, m ->
                                    // The circle stays where it is on screen; only what it marks changes.
                                    marks = marks.toMutableList().also { it[i] = m }
                                    courtSaved = false
                                    snapped = false
                                }
                            }
                            CourtFineTune(outerView(), 0.0, turn.uprightWidth, turn.uprightHeight) { o ->
                                placeCircles(o)
                                courtSaved = false
                                courtSent = false
                                snapped = false
                            }
                        } else if (snapped) {
                            SupportingText("Stand a shuttle on any line, step away, tap Line check. It must say IN.")
                        }
                        Label("Court")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChip("Doubles", selected = !singles, onClick = { singles = false; courtSaved = false })
                            ChoiceChip("Singles", selected = singles, onClick = { singles = true; courtSaved = false })
                            if (editing) ChoiceChip("Net posts 5 and 6", selected = usePosts, onClick = { usePosts = !usePosts; courtSaved = false })
                            if (editing) ChoiceChip("Extra points 7 to 10", selected = useExtras, onClick = { useExtras = !useExtras; courtSaved = false })
                        }
                        if (editing && useExtras) {
                            SupportingText("Put 7 to 10 where the short service lines (the ones nearest the net) meet the outer sidelines, in any order. From a corner of the court they make the far end far more accurate.")
                        }
                        if (editing && usePosts) {
                            SupportingText("Put 5 on the top of the left net post and 6 on the right one. This measures the lens on court and makes distances more accurate.")
                        }
                        Label("Phone stands on")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PhoneStand.entries.forEach { st ->
                                ChoiceChip(st.label, selected = stand == st, onClick = { stand = st; st.save(context); checkPlacement() })
                            }
                        }
                        SupportingText(stand.hint)
                        Label("Shuttle")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ShuttleType.entries.forEach { t ->
                                ChoiceChip(
                                    t.label,
                                    selected = shuttle == t && measuredVt == null,
                                    onClick = { shuttle = t; t.save(context); measuredVt = null; ShuttleType.saveMeasured(context, null); courtSaved = false },
                                )
                            }
                        }
                        measuredVt?.let { SupportingText("Fall speed measured by drop check: ${"%.2f".format(it)} m/s") }
                    }

                    if (placement != null || lighting != null) {
                        Panel(Modifier.fillMaxWidth()) {
                            placement?.let {
                                SectionHeader("Placement")
                                Text(it, style = MaterialTheme.typography.bodySmall.merge(CourtType.number))
                            }
                            lighting?.let {
                                SectionHeader("Lighting")
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    val waiting = rallyInfo.waiting
                    Panel(Modifier.fillMaxWidth()) {
                        SectionHeader("Rallies")
                        Text("${rallies.size} saved · $waiting waiting for a call", style = MaterialTheme.typography.bodyMedium.merge(CourtType.number))
                        rallyInfo.latest.forEach { (r, c, onPhone) ->
                            RallyRow(c, onPhone = onPhone) { shown = Shown(c, r.video) }
                        }
                        Label("Voice")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            VoiceMode.entries.forEach { m ->
                                ChoiceChip(m.label, selected = voice == m, onClick = { voice = m; Announcer.setMode(context, m) })
                            }
                        }
                        ChoiceChip(
                            "Call each rally on this phone",
                            selected = phoneCalls,
                            onClick = {
                                phoneCalls = !phoneCalls
                                cornerPrefs(context).edit().putBoolean("phone_calls", phoneCalls).apply()
                                // Automatic finds each landing with the phone's own pipeline, so it cannot run without it.
                                if (!phoneCalls && autoMode) setAuto(false)
                            },
                        )
                    }

                    CollapsiblePanel(
                        "Laptop",
                        open = laptopOpen,
                        onToggle = { laptopOpen = !laptopOpen },
                        modifier = Modifier.fillMaxWidth(),
                        summary = linkStatus,
                    ) {
                        SupportingText("Optional. At home on the same Wi-Fi, connect to get or cross-check calls on the laptop.")
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text("Address, e.g. 192.168.29.75:8765") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            SecondaryButton("Connect", onClick = ::connect)
                            Text(linkStatus, style = MaterialTheme.typography.bodySmall, color = if (connected) Palette.In else Palette.Muted)
                        }
                        PrimaryButton(
                            if (syncing) "Getting calls…" else "Get calls for $waiting rallies",
                            onClick = ::getCalls,
                            enabled = connected && waiting > 0 && !syncing && camState != CamState.RECORDING,
                        )
                    }
                }
            }
          }
        }
        // Over the whole screen in both orientations: the banner needs more width than a landscape camera box has.
        shown?.let {
            CallCard(
                it, Modifier.fillMaxSize(), vertical = portrait, storiesSaved = storiesSaved,
                autoPoint = cardPoint?.takeIf { (c, _) -> c === it.call }?.second?.let { p ->
                    CardPoint(p.team, p.reason, it.call.landingY?.let(Scoreboard::halfOf), canUndo = autoPoint?.let { a -> a.team == p.team && a.pointsAfter == Scoreboard.pointsPlayed() } == true)
                },
                onCancelAuto = {
                    autoPoint?.let { a -> message = if (takeBack(a)) "Point taken back: give the rally by hand." else "Points have been played since; fix the score on the Score tab." }
                    autoPoint = null
                },
            ) { shown = null }
        }
    }
}

/** The latest message, with a dot for the camera's state so recording shows at a glance. */
@Composable
private fun StatusLine(message: String, camState: CamState) {
    val dot = when (camState) {
        CamState.RECORDING -> Palette.Out
        CamState.READY -> Palette.In
        CamState.ERROR -> Palette.TooClose
        else -> Palette.Muted
    }
    Row(
        Modifier
            .fillMaxWidth()
            .panel(raised = true, shape = RowShape)
            .heightIn(max = 96.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).background(dot, CircleShape))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = Palette.Chalk)
    }
}

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = Palette.Chalk)

/**
 * One phone or the main phone (straight down the court from behind a baseline), or the side camera (across
 * it), with the side camera's place and which side of the main phone it stands, all where the
 * court is set. A change that needs another lens or role reopens the camera; the rest apply at Save.
 */
@Composable
private fun CourtViewChooser() {
    val context = LocalContext.current
    var role by remember { mutableStateOf(TwoPhone.role(context)) }
    var placement by remember { mutableStateOf(TwoPhone.placement(context)) }
    var right by remember { mutableStateOf(TwoPhone.onMainsRight(context)) }
    val opened = remember { Triple(TwoPhone.role(context), TwoPhone.placement(context).wideLens, Unit) }
    // The camera was opened for a role and lens: another of either needs it opened afresh.
    fun reopenIfNeeded() {
        val side = role == TwoPhoneRole.SIDE
        val lensNow = side && placement.wideLens
        val lensOpened = opened.first == TwoPhoneRole.SIDE && opened.second
        // Another role starts or stops the link and may need another lens: opened afresh, as at start.
        if (role != opened.first || lensNow != lensOpened) (context as? android.app.Activity)?.recreate()
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // One phone and the main phone both look straight down the court; only the side camera looks across.
            listOf(TwoPhoneRole.OFF to "One phone", TwoPhoneRole.MAIN to "Main (behind baseline)", TwoPhoneRole.SIDE to "Side view").forEach { (r, label) ->
                ChoiceChip(label, selected = role == r, onClick = {
                    if (role != r) { role = r; TwoPhone.setRole(context, r); reopenIfNeeded() }
                })
            }
        }
        // Where it is always seen, even while the circles are being placed: whether the two phones are linked.
        if (role != TwoPhoneRole.OFF) Text(
            "Link: " + linkText(),
            style = MaterialTheme.typography.bodyMedium,
            color = if (SideLink.connected) Palette.In else Palette.Muted,
        )
        if (role == TwoPhoneRole.SIDE) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                com.courtcommander.court.SidePlacement.entries.forEach { p ->
                    ChoiceChip(p.label, selected = placement == p, onClick = { placement = p; TwoPhone.setPlacement(context, p); reopenIfNeeded() })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ChoiceChip("Left of the main phone", selected = !right, onClick = { right = false; TwoPhone.setOnMainsRight(context, false) })
                ChoiceChip("Right of the main phone", selected = right, onClick = { right = true; TwoPhone.setOnMainsRight(context, true) })
            }
            SupportingText("Place the four circles on the court's corners in any order, then Save court.")
        }
    }
}

/** A recent call; tapping it shows the call card again. */
@Composable
private fun RallyRow(c: RallyCall, onPhone: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .panel(raised = true, shape = RowShape)
            .clickable(onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CallPill(c.label)
        Text(
            "${"%.1f".format(c.marginCm)} cm ± ${"%.1f".format(c.sigmaCm)}" + (c.speedText()?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall.merge(CourtType.number),
            modifier = Modifier.weight(1f),
        )
        if (onPhone) Text("phone", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
    }
}

/** The whole court drawn from the solved camera, in view fractions; [fits] is false when no real camera sees these circles as a court. */
internal class CourtLines(val segments: List<Pair<Offset, Offset>>, val fits: Boolean, val cam: CameraPose)

/**
 * The court the circles give, drawn through the camera they solve for, or null when no camera
 * could have seen them at all. Corners are named by [com.courtcommander.court.CornerLabels], so
 * circles in any order still draw.
 */
internal fun courtLinesFor(outer: List<Offset>, corners: List<Offset>, withPosts: Boolean, turn: ViewTurn, lensPx: Double?, bend: Double = 0.0): CourtLines? {
    if (outer.size < 4) return null
    val w = turn.uprightWidth
    val h = turn.uprightHeight
    val px = outer.map { turn.toUpright(it) }
    val posts = corners.drop(4).take(2).map { turn.toUpright(it) }.takeIf { withPosts && it.size == 2 }
    fun solve(focal: Double?): CourtLines? = runCatching {
        val named = com.courtcommander.court.CornerLabels.label(px, w, h, focal, posts, bend = bend) ?: return null
        val cam = CameraPose.fromCorners(named.corners.map { px[it] }, w, h, focal, named.posts?.map { posts!![it] }, bend)
        val segs = com.courtcommander.court.CourtDrawing.segments(cam).map { s ->
            Offset((s.a.u / w).toFloat(), (s.a.v / h).toFloat()) to Offset((s.b.u / w).toFloat(), (s.b.v / h).toFloat())
        }
        CourtLines(segs, named.errorPx <= MAX_COURT_ERROR_SHARE * maxOf(w, h), cam)
    }.getOrNull()
    // Post tops measure this lens on court, so they win over the phone's own figure, as at Save court.
    if (posts != null || lensPx == null) return solve(null)
    // The phone's figure assumes the video spans the whole sensor. Slow motion and stabilisation crop
    // it, so the real lens is narrower and a court placed right only fits shrunk; then the lens the
    // circles themselves imply is used instead.
    val phone = solve(lensPx)
    return if (phone?.fits == true) phone else solve(null)?.takeIf { it.fits } ?: phone
}

/**
 * Draggable handles over the camera view: four court corners joined into the
 * outline, and, when [showPosts], the two net-post tops (5 and 6) joined by the net.
 * [courtLines], when given, draws every line and the net from the solved camera: lines that miss
 * the paint mean a circle is off its corner.
 */
@Composable
internal fun CourtOverlay(
    corners: MutableList<Offset>, editing: Boolean, showPosts: Boolean, showExtras: Boolean = false, courtLines: CourtLines? = null,
    /**
     * The picture's share of the overlay's width and height, centred: below 1 the court is shown on past
     * the picture's edges, so corners out of view can be seen and dragged where they really are. The
     * picture under the overlay must be shrunk the same, with [zoomedPicture].
     */
    zoom: Float = 1f,
    /** Bars on the sides that show in the picture; dragging one moves that whole side ([moveSide]). */
    sides: List<SideHandle> = emptyList(),
    /** A side handle dragged by a picture-fraction step, from where it stood. */
    onSideDrag: (SideHandle, Offset) -> Unit = { _, _ -> },
    /** A drag anywhere off the circles and bars, from [at] by a step, both picture fractions: moves the whole court. */
    onCourtDrag: ((at: Offset, step: Offset) -> Unit)? = null,
    /** A two-finger pinch on the court by [scale]: widens or narrows the gap between the sidelines. */
    onCourtPinch: ((scale: Float) -> Unit)? = null,
    onMoved: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        // A picture fraction to overlay pixels, and back, through the zoom.
        fun sx(x: Float) = (0.5f + (x - 0.5f) * zoom) * w
        fun sy(y: Float) = (0.5f + (y - 0.5f) * zoom) * h
        val line = if (editing) Palette.Accent else Palette.In
        Canvas(Modifier.fillMaxSize()) {
            courtLines?.let { c ->
                // Faint once saved, so play is not hidden behind it; red whenever the court cannot be right.
                val tint = if (c.fits) Palette.Chalk.copy(alpha = if (editing) 0.85f else 0.35f) else Palette.Out.copy(alpha = 0.9f)
                val stroke = (if (editing) 1.5.dp else 1.dp).toPx()
                // Court past the picture's edge is worked out, never seen, so nothing there can be checked
                // against the paint: it is drawn apart, dashed, so the two are never taken for one another.
                val beyond = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                c.segments.forEach { (a, b) ->
                    val seen = inPicture(a) && inPicture(b)
                    drawLine(
                        if (seen) tint else BEYOND_PICTURE.copy(alpha = if (editing) 0.85f else 0.35f),
                        Offset(sx(a.x), sy(a.y)), Offset(sx(b.x), sy(b.y)), stroke,
                        pathEffect = if (seen) null else beyond,
                    )
                }
            }
            if (corners.size >= 4) {
                val path = Path().apply {
                    moveTo(sx(corners[0].x), sy(corners[0].y))
                    corners.subList(1, 4).forEach { lineTo(sx(it.x), sy(it.y)) }
                    close()
                }
                drawPath(
                    path, line.copy(alpha = if (editing) 0.9f else 0.5f),
                    style = Stroke(width = 2.dp.toPx(), pathEffect = if (editing) PathEffect.dashPathEffect(floatArrayOf(18f, 12f)) else null),
                )
            }
            if (showPosts && corners.size >= 6) {
                drawLine(POST_COLOR.copy(alpha = 0.8f), Offset(sx(corners[4].x), sy(corners[4].y)), Offset(sx(corners[5].x), sy(corners[5].y)), 2.dp.toPx())
            }
        }
        if (!editing) return@BoxWithConstraints
        // Under everything else, so circles and side bars still take their own drags.
        if (onCourtDrag != null) {
            val drag by androidx.compose.runtime.rememberUpdatedState(onCourtDrag)
            val pinch by androidx.compose.runtime.rememberUpdatedState(onCourtPinch)
            Box(
                Modifier.fillMaxSize().pointerInput(w, h, zoom) {
                    // One finger moves the court; two pinch the gap between its sidelines.
                    detectTransformGestures { centroid, pan, scale, _ ->
                        if (scale != 1f) pinch?.invoke(scale)
                        if (pan != Offset.Zero) {
                            val at = Offset((centroid.x / w - 0.5f) / zoom + 0.5f, (centroid.y / h - 0.5f) / zoom + 0.5f)
                            val step = Offset(pan.x / (w * zoom), pan.y / (h * zoom))
                            drag(at - step, step)
                        }
                        onMoved()
                    }
                },
            )
        }
        val half = with(LocalDensity.current) { 22.dp.toPx() }
        // A circle's place on the overlay: where its corner is, or waiting at the edge when that is off the overlay.
        fun shown(c: Offset) = Offset(sx(c.x).coerceIn(half, w - half), sy(c.y).coerceIn(half, h - half))
        fun offOverlay(c: Offset) = sx(c.x) !in 0f..w || sy(c.y) !in 0f..h
        // Arrows from circles waiting at the edge towards their corners further out.
        Canvas(Modifier.fillMaxSize()) {
            corners.take(4).forEach { c ->
                if (!offOverlay(c)) return@forEach
                val at = shown(c)
                val to = Offset(sx(c.x), sy(c.y))
                val d = to - at
                val len = d.getDistance().coerceAtLeast(1f)
                val tip = at + d * (minOf(len, 34.dp.toPx()) / len)
                drawLine(Palette.Accent, at, tip, 3.dp.toPx())
                val a = kotlin.math.atan2(d.y, d.x)
                for (side in listOf(-1, 1)) {
                    val wing = a + Math.PI.toFloat() + side * 0.5f
                    drawLine(Palette.Accent, tip, Offset(tip.x + kotlin.math.cos(wing) * 9.dp.toPx(), tip.y + kotlin.math.sin(wing) * 9.dp.toPx()), 3.dp.toPx())
                }
            }
        }
        // Side bars under the circles, so a corner circle sitting on a side's middle can still be grabbed.
        val barLong = with(LocalDensity.current) { 72.dp.toPx() }
        val barShort = with(LocalDensity.current) { 36.dp.toPx() }
        sides.forEach { handle ->
            androidx.compose.runtime.key(handle.side) {
                val latest by androidx.compose.runtime.rememberUpdatedState(handle)
                val p = shown(handle.at)
                // Along the side, never upside down: a bar reads the same either way round.
                var deg = Math.toDegrees(kotlin.math.atan2(handle.along.y.toDouble(), handle.along.x.toDouble())).toFloat()
                if (deg > 90f) deg -= 180f
                if (deg < -90f) deg += 180f
                Box(
                    Modifier
                        .offset { IntOffset((p.x - barLong / 2).roundToInt(), (p.y - barShort / 2).roundToInt()) }
                        .size(72.dp, 36.dp)
                        .graphicsLayer { rotationZ = deg }
                        .pointerInput(handle.side, w, h, zoom) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                // The drag comes in the bar's own turned frame; turned back, it is a step on the picture.
                                val r = Math.toRadians(deg.toDouble())
                                val dx = (drag.x * kotlin.math.cos(r) - drag.y * kotlin.math.sin(r)).toFloat()
                                val dy = (drag.x * kotlin.math.sin(r) + drag.y * kotlin.math.cos(r)).toFloat()
                                onSideDrag(latest, Offset(dx / (w * zoom), dy / (h * zoom)))
                                onMoved()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(56.dp, 16.dp)
                            .background(Palette.Ground.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                            .border(2.dp, Palette.Accent, RoundedCornerShape(6.dp)),
                    )
                }
            }
        }
        corners.forEachIndexed { i, saved ->
            if (i in 4..5 && !showPosts) return@forEachIndexed
            if (i >= 6 && !showExtras) return@forEachIndexed
            // A corner may lie outside the picture: the court goes on past the edge even when the camera
            // does not. Zoomed out, its circle sits where it is; otherwise it waits at the edge, with an
            // arrow to where the corner really is, and the drawn court shows whether the lines that are
            // in view sit on the paint.
            val off = saved.x !in 0f..1f || saved.y !in 0f..1f
            val p = shown(saved)
            val tint = when {
                off -> BEYOND_PICTURE
                i >= 6 -> Palette.In
                i >= 4 -> POST_COLOR
                else -> Palette.Accent
            }
            Box(
                Modifier
                    .offset { IntOffset((p.x - half).roundToInt(), (p.y - half).roundToInt()) }
                    .size(44.dp)
                    // An open ring: the painted corner under it stays in sight. Seen from low down the far
                    // corners sit a few pixels apart, and a filled disc hid the very crossing being aimed at.
                    .border(if (off) 1.5.dp else 2.5.dp, tint.copy(alpha = if (off) 0.7f else 1f), CircleShape)
                    .pointerInput(i, w, h, zoom) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            // Half the finger's travel: a far corner is often only a few pixels across,
                            // and a fingertip covers more than that.
                            val c = corners[i]
                            corners[i] = Offset(
                                (c.x + CIRCLE_DRAG_SHARE * drag.x / (w * zoom)).coerceIn(-OFF_PICTURE, 1 + OFF_PICTURE),
                                (c.y + CIRCLE_DRAG_SHARE * drag.y / (h * zoom)).coerceIn(-OFF_PICTURE, 1 + OFF_PICTURE),
                            )
                            onMoved()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                // The exact point the corner is taken from, with the number set above it rather than over it.
                Box(Modifier.size(6.dp).background(tint, CircleShape))
                Text("${i + 1}", color = Palette.Chalk, fontFamily = DisplayFamily, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.offset(y = (-13).dp))
            }
        }
    }
}

/** The picture under a [CourtOverlay] shrunk by the same [zoom] about its centre. */
internal fun Modifier.zoomedPicture(zoom: Float): Modifier = if (zoom == 1f) this else graphicsLayer { scaleX = zoom; scaleY = zoom }

/** How far a court circle moves for the finger's travel: finer than the finger, for corners only pixels apart. */
private const val CIRCLE_DRAG_SHARE = 0.5f

/** Court and circles past the picture's edge: worked out from what is in view, not seen. */
internal val BEYOND_PICTURE = Palette.TooClose

private fun inPicture(p: Offset) = p.x in 0f..1f && p.y in 0f..1f

/** Zoomed out for placing corners beyond the picture: the picture fills this share, the court shows on round it. */
internal const val ZOOMED_OUT = 0.6f

/** A call on screen, with the clip it came from when the phone still has it; [challenged] when a player asked for the review. */
/** The rally's shots under the call: every speed and angle, with the fastest first in mind. */
@Composable
private fun RallyShots(story: com.courtcommander.court.RallyStory) {
    val shown = story.shots.takeLast(MAX_SHOTS_ON_CARD)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            listOfNotNull(
                if (story.shots.size == 1) "1 shot" else "${story.shots.size} shots",
                story.fastestKmh?.let { "fastest " + SpeedFormat.format(it, com.courtcommander.court.SpeedConfidence.APPROXIMATE) },
                if (story.shots.size > shown.size) "last ${shown.size} below" else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelLarge, color = Palette.Muted,
        )
        shotTally(story)?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = Palette.Muted) }
        val first = story.shots.size - shown.size
        shown.forEachIndexed { i, s -> Text("Shot ${first + i + 1}  ${shotFacts(s)}", style = CourtType.number, color = Palette.Chalk, fontSize = 14.sp) }
    }
}

/** The latest shots over the camera while a match is filmed: name, speed and angle, newest at the bottom. */
@Composable
private fun LiveRallyPanel(rally: List<TimedShot>, modifier: Modifier) {
    val unseen = LiveRally.unseen(rally)
    Column(
        modifier.background(Palette.Ground.copy(alpha = 0.75f), RowShape).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            "COURT READ · RALLY · " + (if (unseen > 0) "${rally.size + unseen} shots ($unseen estimated)" else "${rally.size} shots") +
                (rally.mapNotNull { it.facts.speedKmh }.maxOrNull()?.let { " · fastest " + SpeedFormat.format(it, com.courtcommander.court.SpeedConfidence.APPROXIMATE) } ?: ""),
            style = CourtType.eyebrow, color = Palette.Accent,
        )
        // The last few: the court stays in view, and the newest shots are what players look for.
        val shown = rally.takeLast(LIVE_RALLY_ROWS)
        shown.forEachIndexed { i, t ->
            val s = t.facts
            val number = rally.size - shown.size + i + 1
            val text = listOfNotNull(
                "$number.",
                s.kind?.label ?: if (s.farSide) "FAR SIDE" else "SHOT",
                s.speedKmh?.let { SpeedFormat.format(it, com.courtcommander.court.SpeedConfidence.APPROXIMATE) } ?: s.noSpeed?.let { "no speed: $it" },
                s.launchDeg?.let { if (it >= 0) "%.0f° up".format(it) else "%.0f° down".format(-it) },
                s.netClearanceM?.let { if (it >= 0) "net +%.1f m".format(it) else "into net" },
                s.hitter,
                "2 phones".takeIf { s.bothPhones },
            ).joinToString(" · ")
            val newest = i == shown.lastIndex
            Text(text, style = CourtType.number, fontSize = if (newest) 16.sp else 13.sp, color = if (newest) Palette.Chalk else Palette.Muted)
        }
    }
}

/** Shots listed on the live panel: a long rally shows its last few, so the court stays in view. */
private const val LIVE_RALLY_ROWS = 6

/** Longest the main phone waits for the side phone's piece before checking its own alone, in ms. */
/** Shots listed on the call card; a long rally shows its last few, which decided the point. */
private const val MAX_SHOTS_ON_CARD = 4

/**
 * What the players saw, tapped while the rally is fresh: saved beside the clip as the answer the
 * calls are scored against. Weeks later nobody remembers how rally 54 ended.
 */
@Composable
private fun TruthTaps(video: java.io.File) {
    val file = remember(video) { java.io.File(video.parentFile, video.nameWithoutExtension + ".ending.json") }
    var saved by remember(video) {
        mutableStateOf(runCatching { org.json.JSONObject(file.readText()).getString("ending") }.getOrNull())
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("What really happened?", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        listOf("in" to "In", "out" to "Out", "net" to "Net").forEach { (key, label) ->
            ChoiceChip(label, selected = saved == key, onClick = {
                runCatching {
                    file.writeText(org.json.JSONObject().put("ending", key).put("tapped", System.currentTimeMillis()).toString())
                    saved = key
                }
            })
        }
    }
}

/**
 * A rally scored without a tap: [reason] for the message, [call] when a line call decided it, and
 * the points played once it was on the score, so Undo only ever takes back this point.
 */
private class AutoPoint(val team: com.courtcommander.court.Team, val reason: String, val call: RallyCall?) {
    var pointsAfter = -1
}

/** What the call card says about its rally's point: who, why, where it landed, and whether Undo still works. */
private class CardPoint(val team: com.courtcommander.court.Team, val reason: String, val half: String?, val canUndo: Boolean)

/** A point live tracking gave, with where the shuttle came down and when (uptime). */
private class LivePoint(val point: AutoPoint, val landing: Pair<Double, Double>?, val at: Long)

private const val LIVE_MATCH_MS = 90_000L
private const val LIVE_MATCH_M = 1.0
private const val LIVE_POINTS_KEPT = 8

/** An automatic point with no call card to sit on, and its Undo. */
@Composable
private fun StoryPointBanner(a: AutoPoint, modifier: Modifier, onUndo: () -> Unit) {
    Row(
        modifier.panel(raised = true, shape = RowShape).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text("Point to ${Scoreboard.withSide(a.team)}", style = MaterialTheme.typography.titleMedium, color = Palette.Chalk)
            Text(a.reason.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        SecondaryButton("Undo", onClick = onUndo)
    }
}

/**
 * The least stride for a phone this warm. Looking at every 240 fps frame keeps every core busy for
 * most of each segment, the biggest heat while watching; every second frame halves that, at a little
 * less exact calls and speeds, and a phone Android closes for heat calls nothing at all.
 */
// Before the piece as well as in it: a shuttle last followed just before the piece began may land in it.
private const val QUIET_MARGIN_S = 2

// Longer than the live tracker's rally gap, so a rally ending in a piece's last moments is closed by then.
private const val LONG_SESSION_WAIT_MS = 4_000L
// When hot: past this many pieces waiting, only pieces where a rally ended are checked; past the
// second, none are, as a call that late is no use during play.
private const val HOT_BACKLOG = 3
private const val HOT_BACKLOG_MAX = 10
// Line checks kept for the accuracy test, and how many give a fair picture of the whole court.
private const val ACCURACY_KEPT = 20
private const val ACCURACY_ENOUGH = 8

internal fun heatStride(warm: Boolean, hot: Boolean): Int = when {
    hot -> 3
    warm -> 2
    else -> 1
}

/**
 * Every how many frames a live segment is looked at, with [queued] segments waiting after it. A
 * phone checks an 8 s segment of 240 fps in about 35 s at full rate, so it falls behind live play
 * at once; at 40 to 60 fps it keeps up, with calls and speeds a little less exact.
 */
internal fun strideFor(queued: Int): Int = when {
    queued <= 0 -> 1
    queued == 1 -> 2
    queued == 2 -> 3
    queued <= 4 -> 4
    else -> 6
}

/**
 * Share of the picture's long side the best camera may miss the circles by. Taps a few pixels off
 * fit within a few pixels; circles on the wrong points miss by a hundred or more at 1920 wide.
 */
private const val MAX_COURT_ERROR_SHARE = 0.03

private val CameraEdge = RoundedCornerShape(6.dp)

// Corners moved less than this by a snap did not really move: already on the lines, or nothing found.
private const val SNAP_NOTHING_PX = 0.5

/** How far past the picture's edge a corner may be dragged, as a share of the picture. */
private const val OFF_PICTURE = 1.5f

private const val NO_COURT_TO_WATCH = "Not started: no court is saved. Place the phone so the whole court is in view, tap Find court, " +
    "check the drawn lines sit on the painted ones (white, not red), then Save court and Start watching."

/** Shown over the camera, and on the display phone, while there is no court to call against. */
@Composable
internal fun CourtWarning(modifier: Modifier = Modifier, saved: Boolean = false) {
    Column(
        modifier.background(Palette.Out.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // A saved court that failed the paint check is not an unsaved one: saying so sent people round
        // in circles saving a court that was already saved.
        Text(if (saved) "COURT OFF THE PAINT?" else "NO COURT SAVED", color = Palette.Chalk, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Text(
            // On 8 Dec this was waved through three times; every court then had 3 and 4 on the net, and the
            // whole morning's speeds, landings and points were worked out on a court half its length.
            if (saved) "The drawn lines are not on the painted ones, so speeds, landings and points would be wrong. " +
                "Circles 3 and 4 go on the far baseline corners, past the net, not on the net. Tap Find court, or set the circles again."
            else "No calls, points, speeds or rallies until the court is saved",
            color = Palette.Chalk, fontSize = 14.sp,
        )
    }
}

// Twenty seconds into watching, the phone is on its stand and nobody is looking at it. Dimmed, not dark: a near-black screen reads as the
// phone gone to sleep mid-rally, while a quarter brightness still cuts most of the screen's heat.
private const val DIM_AFTER_MS = 20_000L
private const val DIM_BRIGHTNESS = 0.25f

// An automatic point is on the score at once; its Undo stays this long, time to see a wrong one.
private const val UNDO_S = 8
// A call card with automatic points on closes after this: the score already moved and the next rally is on.
private const val CARD_HOLD_S = 10
// How long an unsure rally waits for a tap before its best guess is scored.
private const val GUESS_WAIT_S = 3
// Longest a rally whose winner was not seen waits for the next serve; between rallies is 10 to 30 s.
private const val WAIT_SERVE_S = 45

/** Empty court filmed for Save court, from the first recorded frame: a little over the second the background needs. */
private const val SNAPSHOT_MS = 1_300L

private data class Shown(val call: RallyCall, val video: java.io.File?, val challenged: Boolean = false)

/** What fills the evidence pane of the call screen. */
internal enum class Evidence { REPLAY_3D, CLOSE_UP, VIDEO, RALLY_3D }

/**
 * The call as a broadcast replay screen over the picture: a tag naming it, the
 * evidence (3D replay of the fitted flight, landing close-up, or the slow-motion
 * clip), the lower-third banner with the verdict, and the point buttons. A call
 * with a fitted flight opens on the 3D replay and holds the banner (and, for a
 * challenge, the CALL STANDS stamp) back until the replay has landed, the way a
 * broadcast review plays out.
 * Stacked when [vertical], for a portrait screen; banner beside the evidence in landscape.
 */
@Composable
private fun CallCard(
    shown: Shown,
    modifier: Modifier,
    vertical: Boolean = false,
    storiesSaved: Int = 0,
    autoPoint: CardPoint? = null,
    onCancelAuto: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val call = shown.call
    val video = shown.video
    // The called rally is the last one in its clip: the one that ended.
    val story = remember(video, storiesSaved) { video?.let { StoryFile.read(storyFileOf(it)).lastOrNull() } }
    val path = call.flightPath
    val fps = video?.let(::fpsFromName)
    val color = callColor(call.label)
    val canReplay = video != null && fps != null && call.landingFrame != null
    val phoneAt = remember(video) { call.phoneAt ?: phoneOf(video) }
    val hasCloseUp = call.landingX != null && call.landingY != null
    // Every fitted shot of the rally in 3D, for when the call's own flight did not fit or to see the whole rally.
    val rallyArcs = story?.shots?.any { it.velocity != null } == true
    var view by remember(shown) { mutableStateOf(if (path != null) Evidence.REPLAY_3D else Evidence.CLOSE_UP) }
    var replayKey by remember(shown) { mutableStateOf(0) }
    var revealed by remember(shown) { mutableStateOf(view != Evidence.REPLAY_3D) }
    val context = LocalContext.current
    val hostView = LocalView.current
    LaunchedEffect(shown, revealed) {
        if (!revealed) return@LaunchedEffect
        Stings.play(context, Stings.forCall(call.label))
        if (shown.challenged) Announcer.announce(context, call, challenged = true)
    }
    val tag = @Composable {
        TagBug(
            if (shown.challenged) "CHALLENGE REVIEW" else "LINE CALL",
            "R${call.rally}",
            color = if (shown.challenged) Palette.TooClose else Palette.Accent,
        )
    }
    val evidence = @Composable { m: Modifier ->
        Box(m.clip(RowShape)) {
            when {
                view == Evidence.REPLAY_3D && path != null ->
                    ReplayView(path, call.sigmaCm / 100, color, Modifier.fillMaxSize(), replayKey, phone = phoneAt) { revealed = true }
                view == Evidence.RALLY_3D && story != null ->
                    RallyArcsView(story, Modifier.fillMaxSize(), replayKey, phone = phoneAt)
                view == Evidence.VIDEO && canReplay ->
                    LandingReplay(video, call.landingFrame, fps, Modifier.fillMaxSize())
                hasCloseUp ->
                    LandingZoom(
                        call.marginCm / 100, call.sigmaCm / 100, color,
                        nearestLine(call.landingX, call.landingY, call.singles).name,
                        Modifier.fillMaxSize(),
                        predicted = call.landingHidden,
                    )
            }
            if (shown.challenged && revealed) {
                val sub = if (call.label == "TOO CLOSE") "STILL TOO CLOSE" else "%s · %.1f CM".format(call.label, kotlin.math.abs(call.marginCm))
                // Kept above the middle so the landing and its ring stay visible under it.
                CallStamp("CALL STANDS", sub, Modifier.align(Alignment.TopCenter).padding(top = 36.dp))
            }
        }
    }
    val views = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (path != null) ChoiceChip("3D replay", selected = view == Evidence.REPLAY_3D, onClick = { view = Evidence.REPLAY_3D; replayKey++ })
            if (rallyArcs) ChoiceChip("Rally 3D", selected = view == Evidence.RALLY_3D, onClick = { view = Evidence.RALLY_3D; replayKey++; revealed = true })
            if (hasCloseUp) ChoiceChip("Close-up", selected = view == Evidence.CLOSE_UP, onClick = { view = Evidence.CLOSE_UP; revealed = true })
            if (canReplay) ChoiceChip("Slow-mo", selected = view == Evidence.VIDEO, onClick = { view = Evidence.VIDEO; revealed = true })
        }
    }
    val banner = @Composable { compact: Boolean ->
        // Two call sites on purpose: the visible banner is composed fresh when the replay lands, so it slides in then.
        if (revealed) LowerThird(call, Modifier.fillMaxWidth(), compact = compact)
        else LowerThird(call, Modifier.fillMaxWidth().alpha(0f), compact = compact)
    }
    val actions = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (autoPoint != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Point to ${Scoreboard.withSide(autoPoint.team)}", style = MaterialTheme.typography.titleMedium, color = Palette.Chalk)
                        Text(
                            listOfNotNull(autoPoint.reason, autoPoint.half?.let { "landed in $it" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
                        )
                    }
                    if (autoPoint.canUndo) SecondaryButton("Undo", onClick = onCancelAuto)
                }
            } else
            // The players pick the point when the call cannot: TOO CLOSE, or automatic points are off.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.courtcommander.court.Team.entries.forEach { t ->
                    PrimaryButton("Point ${Scoreboard.withSide(t)}", onClick = {
                        hostView.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                        Stings.play(context, Sting.POINT)
                        Scoreboard.point(t)
                        onDismiss()
                    }, modifier = Modifier.weight(1f))
                }
            }
            story?.let { RallyShots(it) }
            video?.let { TruthTaps(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Called in %.1f s".format(call.secondsToCall),
                    style = MaterialTheme.typography.bodySmall.merge(CourtType.number), color = Palette.Muted,
                    modifier = Modifier.weight(1f),
                )
                SecondaryButton("Close", onClick = onDismiss)
            }
        }
    }
    // Solid: the controls underneath must not show through the graphics.
    val stage = modifier
        .background(Palette.Ground)
        .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
        .padding(14.dp)
    if (vertical) {
        Column(stage, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tag()
            evidence(Modifier.fillMaxWidth().weight(1f))
            views()
            banner(false)
            actions()
        }
    } else {
        Row(stage, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1.1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tag()
                views()
                Box(Modifier.weight(1f))
                banner(true)
                actions()
            }
            evidence(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

// A court pinned in Drag court, and the pins and lens it was pinned with, so it reopens as it was left.
private const val PINNED = "pinned"
private const val PIN_STATE = "pin_court"

private fun cornerPrefs(context: Context) = context.getSharedPreferences("court", Context.MODE_PRIVATE)

/**
 * Last court used, as fractions of the recorded frame so it survives turning the phone: four
 * corners (near left, near right, far right, far left, the server's order), the left and
 * right net-post tops, then the four extra points on the short service line ends. Without a saved court, a typical view from behind the baseline.
 */
private fun loadCorners(context: Context, turn: ViewTurn): List<Offset> {
    val defaults = listOf(
        Offset(0.12f, 0.88f), Offset(0.88f, 0.88f), Offset(0.64f, 0.32f), Offset(0.36f, 0.32f),
        Offset(0.26f, 0.38f), Offset(0.74f, 0.38f),
        Offset(0.22f, 0.55f), Offset(0.78f, 0.55f), Offset(0.68f, 0.40f), Offset(0.32f, 0.40f),
    )
    val saved = cornerPrefs(context).getString("corners", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }
    val points = saved?.takeIf { it.size == 8 || it.size == 12 || it.size == 20 }?.chunked(2)?.map { turn.fromSensor(Offset(it[0], it[1])) } ?: return defaults
    return points + defaults.drop(points.size)
}

private fun saveCorners(context: Context, corners: List<Offset>, turn: ViewTurn) {
    cornerPrefs(context).edit().putString("corners", corners.map(turn::toSensor).joinToString(",") { "${it.x},${it.y}" }).apply()
}

/**
 * Shuttles slow down at different rates: terminal velocity is about 6.8 m/s for
 * feather. The nylon figure is a typical value until the drop self-check
 * measures the tube in use.
 */
enum class ShuttleType(val label: String, val terminalVelocity: Double) {
    FEATHER("Feather", 6.8),
    // A shuttle's weight only matters against its drag, and the fall speed is what combines the two.
    NYLON("Mavis 350 nylon", 7.2);

    fun save(context: Context) = context.getSharedPreferences("court", Context.MODE_PRIVATE).edit().putString("shuttle", name).apply()

    companion object {
        fun measured(context: Context): Double? =
            context.getSharedPreferences("court", Context.MODE_PRIVATE).getFloat("measured_vt", 0f).takeIf { it > 0f }?.toDouble()

        fun saveMeasured(context: Context, vt: Double?) =
            context.getSharedPreferences("court", Context.MODE_PRIVATE).edit().putFloat("measured_vt", (vt ?: 0.0).toFloat()).apply()

        fun load(context: Context): ShuttleType = runCatching {
            valueOf(context.getSharedPreferences("court", Context.MODE_PRIVATE).getString("shuttle", null) ?: "")
        }.getOrDefault(NYLON)

        /**
         * How far the fall speed in use may be off, in m/s: a drop check measures the tube in hand;
         * a typical figure has to cover makes, speed grades and wear. A predicted landing widens by it.
         */
        fun fallSpeedSigma(context: Context): Double = if (measured(context) != null) 0.1 else 0.4
    }
}

/**
 * The shuttle's colour decides how it is found: a yellow nylon shuttle by its colour, which nothing
 * else on court shares; a white one by brightness, which shirts, lines and glare share too.
 */
enum class ShuttleColour(val label: String, val key: String) {
    YELLOW("Yellow", "yellow"),
    WHITE("White", "white");

    fun save(context: Context) = context.getSharedPreferences("court", Context.MODE_PRIVATE).edit().putString("colour", key).apply()

    companion object {
        fun load(context: Context): ShuttleColour =
            context.getSharedPreferences("court", Context.MODE_PRIVATE).getString("colour", null)
                ?.let { k -> entries.firstOrNull { it.key == k } } ?: YELLOW
    }
}

/**
 * What the phone stands on, which sets the heights the placement coach may suggest. Lower is
 * allowed: the calls stay honest because a lower camera sees each line through fewer pixels, and
 * the TOO CLOSE gate widens on its own. It just happens more often on the far lines.
 */
enum class PhoneStand(val label: String, val limits: com.courtcommander.court.Limits, val hint: String) {
    TRIPOD("Tripod", com.courtcommander.court.Limits(maxHeightM = 2.0, minHeightM = 1.0), "Best: 1.5 to 1.8 m high behind the baseline."),
    CHAIR("Chair or bench", com.courtcommander.court.Limits(maxHeightM = 1.0, minHeightM = 0.4),
        "Works: the near half is judged well; far lines give TOO CLOSE more often. Prop the phone so it cannot tip."),
    FLOOR("Floor or bag", com.courtcommander.court.Limits(maxHeightM = 0.45, minHeightM = 0.1),
        "Possible for the near lines only: put the phone level with the line you care about most."),
    ;

    fun save(context: Context) = context.getSharedPreferences("court", Context.MODE_PRIVATE).edit().putString("stand", name).apply()

    companion object {
        fun load(context: Context): PhoneStand = runCatching {
            valueOf(context.getSharedPreferences("court", Context.MODE_PRIVATE).getString("stand", null) ?: "")
        }.getOrDefault(TRIPOD)
    }
}

/**
 * Automatic or Normal rallies as one two-part switch. Automatic films the whole
 * session and finds each landing; Normal records one rally per Start/Stop tap.
 */
/** Which pane gets the room: the camera, or the options under (or beside) it. */
@Composable
private fun ViewSwitch(optionsOpen: Boolean, onPick: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RowShape).background(Palette.Raised).border(1.dp, Palette.Outline, RowShape)) {
        listOf(false to "BIG CAMERA", true to "ALL OPTIONS").forEach { (open, label) ->
            val selected = optionsOpen == open
            Box(
                Modifier
                    .weight(1f)
                    .background(if (selected) CyanStrip else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent)))
                    .clickable(enabled = !selected, role = androidx.compose.ui.semantics.Role.RadioButton) { onPick(open) }
                    .semantics { this.selected = selected }
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = bfont(15.sp, FontWeight.ExtraBold, 0.12), color = if (selected) Palette.OnAccent else Palette.Chalk)
            }
        }
    }
}

@Composable
private fun ModeSwitch(automatic: Boolean, enabled: Boolean, automaticAllowed: Boolean, onPick: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(RowShape).background(Palette.Raised).border(1.dp, Palette.Outline, RowShape)) {
            listOf(true to "AUTOMATIC", false to "NORMAL").forEach { (auto, label) ->
                val selected = automatic == auto
                val allowed = enabled && (!auto || automaticAllowed)
                Box(
                    Modifier
                        .weight(1f)
                        .background(if (selected) CyanStrip else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent)))
                        .clickable(enabled = allowed && !selected, role = androidx.compose.ui.semantics.Role.RadioButton) { onPick(auto) }
                        .semantics { this.selected = selected }
                        .heightIn(min = 52.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = bfont(17.sp, FontWeight.ExtraBold, 0.12),
                        color = when {
                            selected -> Palette.OnAccent
                            allowed -> Palette.Chalk
                            else -> Palette.Muted
                        },
                    )
                }
            }
        }
        Text(
            when {
                !automaticAllowed -> "Automatic needs \"Call each rally on this phone\" in Setup."
                automatic -> "Tap Start watching once; every rally is found and called by itself."
                else -> "Tap Start rally before each point and Stop rally after it."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Muted,
        )
    }
}

/**
 * The last look before a session starts: everything the calls and counts depend on, each ticked as
 * the phone sees it now, with what to do about any that is not. It never blocks: a session can still
 * start, but a session that will fail says so now rather than after an hour.
 */
/**
 * What would help this camera spot, from where the saved court puts the phone ([at], court metres,
 * near-left corner at the origin) and how much its lens bends lines ([bend]). Empty when it is fine.
 */
internal fun placementTipsFor(at: com.courtcommander.court.Vec3, bend: Double): List<String> = buildList {
    val sport = com.courtcommander.court.Sport.BADMINTON
    if (at.z < LOW_CAMERA_M) {
        add("The phone is about %.1f m up. Raise it to 2 to 2.5 m: players stand clear of each other, the far court gets bigger, and the shuttle shows against the wall instead of the floor.".format(at.z))
    }
    val behind = at.y < 0 || at.y > sport.length
    val centred = at.x in sport.width * 0.2..sport.width * 0.8
    if (behind && !centred) add("The phone is off to one side. Behind the middle of a baseline sees both sidelines alike, which is best for calls and players.")
    if (bend < STRONG_BEND) add("The lines bend a lot, as on the 0.5x lens. That works, but the 1x lens shows the shuttle and players bigger with less glare from the lights.")
    if (isNotEmpty()) add("Wipe the lens before filming: a smudge turns the whole picture milky and hides the shuttle.")
}

private const val LOW_CAMERA_M = 1.6

/** Below this, the drawn lines are not on the painted ones: a court sitting on the paint scores well above it. */
internal const val MIN_PAINT_MATCH = 0.08

/**
 * [corners] (recorded pixels, [w] by [h]) turned a quarter each way and a half turn in the recorded
 * picture, and stretched to full length as if the far circles were put on the net, with how much of each
 * one's lines sit on the paint of [bg]; the best, when it is clearly on the paint and well ahead of
 * [current], else null. A court set with the phone held another way, or saved with a stale screen turn, is
 * exactly such a turn of the right one; a court set to the net, such a stretch.
 */
internal fun turnedOntoPaint(
    corners: List<com.courtcommander.court.Pixel>, bg: com.courtcommander.court.GrayFrame, w: Int, h: Int, focal: Double?, bend: Double, current: Double,
): Pair<List<com.courtcommander.court.Pixel>, Double>? {
    val turns = listOf<(com.courtcommander.court.Pixel) -> com.courtcommander.court.Pixel>(
        { p -> com.courtcommander.court.Pixel((1 - p.v / h) * w, p.u / w * h) },
        { p -> com.courtcommander.court.Pixel(p.v / h * w, (1 - p.u / w) * h) },
        { p -> com.courtcommander.court.Pixel(w - p.u, h - p.v) },
    )
    val flat = ViewTurn(0, w, h)
    val sport = com.courtcommander.court.Sport.BADMINTON
    // The far circles put on the net, not the far baseline (14 Nov, 3 Dec, 8 Dec): the whole court squashed
    // into the near half. The camera those corners give sees the real far baseline where the half-court
    // model puts twice its length.
    val onNet = runCatching {
        // The four as placed are the near baseline's ends and where the sidelines meet the net; the outer
        // corners follow from the court's own shape, on the straightened picture.
        val straight = corners.map { com.courtcommander.court.LensBend.straighten(it, bend, w, h) }
        com.courtcommander.court.CourtPoints.outerFrom(straight, 0.0, sport, farY = sport.netY).map { com.courtcommander.court.LensBend.bend(it, bend, w, h) }
    }.getOrNull()
    val candidates = turns.map { t -> corners.map(t) } + listOfNotNull(onNet)
    return candidates.mapNotNull { c ->
        runCatching { com.courtcommander.court.CameraPose.fromCorners(c, w, h, focal, null, bend) }.getOrNull()
            ?.let { cam -> c to paintMatchOf(cam, bg, flat) }
    }.maxByOrNull { it.second }?.takeIf { it.second >= TURNED_MIN_MATCH && it.second >= current + TURNED_MARGIN }
}

// A turned court is taken only when clearly on the paint, and well ahead of the court as set.
private const val TURNED_MIN_MATCH = 0.15
private const val TURNED_MARGIN = 0.1

/**
 * What to tell the user when the saved court misses the paint. Next to nothing matched usually
 * means there is no painted court in view (a test away from the court), not a badly placed one,
 * and saying so keeps that from reading as a failure.
 */
internal fun paintOffFix(match: Double?): String {
    val m = (match ?: 0.0).coerceIn(0.0, 1.0)
    return if (m < 0.02) {
        "No painted court lines found under your court. Away from a court that is expected: Use this court. On a court, Set new court, Snap to paint, then Save court."
    } else {
        "Only ${"%.0f".format(m * 100)}% of the drawn lines sit on painted ones. If they look right on the camera, Use this court; otherwise Set new court, Snap to paint, then Save court."
    }
}

/**
 * How surely the lines [cam] draws (upright camera pixels of [turn]) sit on the paint of the saved
 * empty court [bg] (stored frame pixels): [LineMatch.onPaint] on the real picture.
 */
internal fun paintMatchOf(cam: CameraPose, bg: com.courtcommander.court.GrayFrame, turn: ViewTurn): Double {
    val uw = if (turn.quarter) bg.height else bg.width
    val uh = if (turn.quarter) bg.width else bg.height
    return com.courtcommander.court.LineMatch.onPaint(uw, uh, cam, turn.uprightWidth.toDouble() / uw, { x, y ->
        val b = turn.toBuffer(Offset(x.toFloat() / uw, y.toFloat() / uh))
        val bx = (b.u * bg.width / turn.width).toInt().coerceIn(0, bg.width - 1)
        val by = (b.v * bg.height / turn.height).toInt().coerceIn(0, bg.height - 1)
        bg.pixels[by * bg.width + bx].toInt() and 0xFF
    })
}
private const val STRONG_BEND = -0.3

/** The court saved nearest in time to [video] on its day, in its folder or the one above: null when none was. */
private fun nearestDayCourt(video: java.io.File): java.io.File? {
    val m = Regex("""shot-(\d{8})-(\d{6})""").find(video.name) ?: return null
    val (day, time) = m.destructured
    fun secs(t: String) = t.substring(0, 2).toInt() * 3600 + t.substring(2, 4).toInt() * 60 + t.substring(4, 6).toInt()
    return listOfNotNull(video.parentFile, video.parentFile?.parentFile)
        .flatMap { d -> d.listFiles { f -> f.name.startsWith("shot-$day-") && f.name.endsWith(".court.json") }.orEmpty().toList() }
        .minByOrNull { f -> Regex("""shot-\d{8}-(\d{6})""").find(f.name)?.groupValues?.get(1)?.let { kotlin.math.abs(secs(it) - secs(time)) } ?: Int.MAX_VALUE }
}

// Videos of a replay the court finder looks at: each takes a few seconds, and three cover a session's start, middle and end.
private const val REPLAY_FIND_TRIES = 3

// Snap to paint on a replay's saved court: as long as a person's Snap to paint is given.
private const val REPLAY_SNAP_NS = 8_000_000_000L

@Composable
private fun PlacementTipsDialog(tips: List<String>, onDone: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone) {
        Column(
            Modifier.fillMaxWidth().background(Palette.Ground, RowShape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("COURT SAVED · CAMERA TIPS", style = CourtType.eyebrow, color = Palette.Accent)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tips.forEach { Text("•  $it", color = Palette.Chalk, fontSize = 15.sp) }
                SupportingText("Moved the phone? Set the court again afterwards.")
            }
            PrimaryButton("OK", onClick = onDone, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ReadyCheckDialog(
    courtReady: Boolean,
    paintMatch: Double?,
    paintOff: Boolean,
    onTrustPaint: () -> Unit,
    keptCourts: List<Int>,
    onUseKept: (Int) -> Unit,
    onStartNoCourt: () -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onFindAndStart: () -> Unit,
) {
    val opened = remember { android.os.SystemClock.uptimeMillis() }
    var tick by remember { mutableStateOf(0) }
    DisposableEffect(Unit) {
        // The tracker looks before watching starts, so players and the shuttle can be ticked off here.
        PlayerTracker.checking = true
        onDispose { PlayerTracker.checking = false }
    }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(500)
            tick++
        }
    }
    @Suppress("UNUSED_EXPRESSION") tick
    val players = PlayerTracker.playersLately()
    val people = PlayerTracker.peopleLately()
    val shuttle = PlayerTracker.flightSince(opened)
    val guard = DeviceGuard.status
    val playersFix = if (PlayerTracker.courtMisleads()) {
        "The court as drawn hid the players, so they are now looked for in the whole picture. Check the white lines sit on the paint (Set new court, Snap to paint)."
    } else if (players == 1) {
        "Only one player found. Everyone on court in view, standing still for a moment; a far player cut off by the top of the picture is missed."
    } else if (people > 0) {
        // The finder sees them, but their feet fall off the court as it is drawn: the court is off, not the players.
        "$people ${if (people == 1) "person" else "people"} seen, but not standing on the court as it is drawn. Check the white lines sit on the paint (Set new court, Snap to paint)."
    } else {
        "Nobody seen. Stand on court in view. Raise the phone or move it closer, wipe the lens; dim halls need more light."
    }
    val rows = listOf(
        Triple(
            courtReady, "Court saved, lines on the paint",
            if (paintOff) paintOffFix(paintMatch)
            else "Tap Set new court, put the circles on the corners, then Save court.",
        ),
        // One player is never a game: the other side was missed.
        Triple(players >= 2 && !PlayerTracker.courtMisleads(), if (players > 0) "Players found: $players" else "Players found", playersFix),
        Triple(shuttle, "Shuttle seen", "Toss the shuttle up once in front of the phone."),
        Triple(!guard.hotNow && !guard.warmNow, "Phone cool", "Let it cool for a few minutes, out of its case, before starting."),
        Triple(!guard.charging, "Not charging", "Charging while filming heats the phone fastest; unplug if the battery allows."),
    )
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxWidth().background(Palette.Ground, RowShape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("READY TO WATCH?", style = CourtType.eyebrow, color = Palette.Accent, modifier = Modifier.weight(1f))
                IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                    Icon(CourtIcons.Close, contentDescription = "Close", tint = Palette.Muted)
                }
            }
            // The checks scroll and the buttons stay put: on a phone held sideways the list is taller than
            // the screen, and the buttons used to fall off the bottom out of reach.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { (ok, label, fix) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text((if (ok) "✓  " else "✗  ") + label, color = if (ok) Palette.In else Palette.TooClose, fontSize = 16.sp)
                        if (!ok) Text(fix, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 22.dp))
                    }
                }
            }
            // One tap for the whole setup: the court found from the picture, then watching started.
            if (!courtReady || paintOff) PrimaryButton("Find court & start", onClick = onFindAndStart, modifier = Modifier.fillMaxWidth())
            if (paintOff) {
                // Saved and seen by the user: their eyes beat a check that can be fooled, so it never locks them out.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Set up court", onClick = onCancel, modifier = Modifier.weight(1f))
                    PrimaryButton("Use this court", onClick = { onTrustPaint(); onStart() }, modifier = Modifier.weight(1f))
                }
            } else if (courtReady) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Cancel", onClick = onCancel, modifier = Modifier.weight(1f))
                    PrimaryButton(if (rows.all { it.first }) "Start watching" else "Start anyway", onClick = onStart, modifier = Modifier.weight(1f))
                }
            } else {
                // Watching needs a court; starting anyway here would film a session nothing can be called in.
                if (keptCourts.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        keptCourts.forEach { n -> PrimaryButton("Court $n", onClick = { onUseKept(n) }, modifier = Modifier.weight(1f)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Set up court", onClick = onCancel, modifier = Modifier.weight(1f))
                    SecondaryButton("Start without court", onClick = onStartNoCourt, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
