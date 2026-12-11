package com.courtcommander.app

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

private val NAME_TIME = Regex("""shot-(\d{8})-(\d{6})""")
private val NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
private val DAY_FORMAT = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
private val SHORT_DAY = DateTimeFormatter.ofPattern("EEE d MMM")
private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")
private const val KEEP_DAYS = 7L

/** [fromVideo] names the analysed video the clip was cut from; null for a clip filmed live. */
private class Clip(
    val rally: SavedRally, val taken: LocalDateTime, val call: RallyCall?, val truthCm: Double?, val bytes: Long, val fromVideo: String? = null,
    /** Rallies followed in this clip, called or not: a piece of play with no landing still has its shots in 3D. */
    val stories: List<com.courtcommander.court.RallyStory> = emptyList(),
) {
    val shown3D get() = stories.filter { has3D(it) }
}

private class Day(val date: LocalDate, val clips: List<Clip>) {
    val bytes = clips.sumOf { it.bytes }
    val called = clips.count { it.call != null }
    fun count(label: String) = clips.count { it.call?.label == label }
    /** The fastest call of the day; an "at least" figure only counts as its lower bound. */
    val fastest = clips.mapNotNull { it.call }.filter { it.speedKmh != null }.maxByOrNull { it.speedKmh!! }
    /** The call nearest a line: the one the players will argue about. */
    val closest = clips.mapNotNull { it.call }.filter { it.label != "NO CALL" }.minByOrNull { abs(it.marginCm) }
}

private class History(val days: List<Day>, val usedBytes: Long, val freeBytes: Long)

private fun sidecars(r: SavedRally) = listOf(r.video, r.frames, r.court, r.callFile, r.truthFile, PhoneCaller.phoneCallFile(r), labelsFile(r), storyFileOf(r.video), File(r.video.parentFile, r.video.nameWithoutExtension + ".ending.json"), File(r.video.parentFile, r.video.nameWithoutExtension + ".shots.json"), playMarkOf(r.video))

private fun labelsFile(r: SavedRally) = File(r.video.parentFile, r.video.nameWithoutExtension + ".labels.json")

/** Time from the file name, since lastModified changes when a clip is copied or pulled. */
private fun takenAt(video: File): LocalDateTime =
    NAME_TIME.find(video.name)?.let { m -> runCatching { LocalDateTime.parse(m.groupValues[1] + m.groupValues[2], NAME_FORMAT) }.getOrNull() }
        ?: LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(video.lastModified()), ZoneId.systemDefault())

private fun load(context: android.content.Context, dir: File): History {
    // The laptop's call when there is one, otherwise the phone's own: both are calls of this rally.
    val filmed = dir.listFiles { f -> f.extension == "mp4" }.orEmpty().map { video ->
        val r = SavedRally(video)
        Clip(r, takenAt(video), r.call ?: r.phoneCall, r.truthCm, sidecars(r).sumOf { it.length() }, stories = StoryFile.read(storyFileOf(video)))
    }
    // Rallies from analysed videos count on the day they were analysed, at their place in the video.
    val analysed = VideoImport.list(context).flatMap { past ->
        val start = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(past.created), ZoneId.systemDefault())
        past.rallies.map { f -> Clip(f.rally, start.plusSeconds(f.atSeconds.toLong()), f.call, null, sidecars(f.rally).sumOf { it.length() }, past.name) }
    }
    val clips = filmed + analysed
    val days = clips.groupBy { it.taken.toLocalDate() }
        .map { (date, list) -> Day(date, list.sortedByDescending { it.taken }) }
        .sortedByDescending { it.date }
    return History(days, clips.sumOf { it.bytes }, dir.usableSpace)
}

private fun delete(clips: List<Clip>) = clips.forEach { c -> sidecars(c.rally).forEach { it.delete() } }

/** Only clips already called, by the laptop or the phone: an uncalled clip is still work to do, however old. */
private fun cleanable(h: History): List<Clip> {
    val cutoff = LocalDateTime.now().minusDays(KEEP_DAYS)
    return h.days.flatMap { it.clips }.filter { it.call != null && it.taken.isBefore(cutoff) }
}

private fun mb(bytes: Long) = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "${(bytes / 1e6).roundToInt()} MB"

/**
 * Every clip on the phone, a day per session, so an hour of 240 fps footage
 * can be checked and cleared before the next one fills the storage.
 */
@Composable
fun HistoryScreen(onOpenAnalyse: () -> Unit = {}) {
    val context = LocalContext.current
    val dir = remember { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) }
    val scope = rememberCoroutineScope()
    var history by remember { mutableStateOf<History?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(setOf<LocalDate>()) }
    // Key of the delete button waiting for its second tap: a stray tap must not lose a session.
    var armed by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A day's called rallies and the one being replayed; null shows the list.
    var replay by remember { mutableStateOf<Pair<List<Clip>, Int>?>(null) }
    var match by remember { mutableStateOf<MatchFootage.Match?>(null) }
    var watchMatch by remember { mutableStateOf(false) }
    var movement by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ReportInput?>(null) }
    var reel by remember { mutableStateOf<List<Highlight>?>(null) }
    // A day's uncalled rallies with shots in 3D, and the one shown.
    var rally3d by remember { mutableStateOf<Pair<List<Pair<Clip, com.courtcommander.court.RallyStory>>, Int>?>(null) }
    // Each opened day's play as one followed match, read from what Play saved beside its pieces.
    var days by remember { mutableStateOf(mapOf<LocalDate, VideoImport.Past?>()) }
    var dayEdits by remember { mutableIntStateOf(0) }
    var openShot by remember { mutableStateOf<Pair<VideoImport.Past, Int>?>(null) }
    var openDay3D by remember { mutableStateOf<Pair<VideoImport.Past, Int>?>(null) }
    // The rally being saved to the gallery ("<date>:<index>"), how far along, and the ones saved.
    var saving by remember { mutableStateOf<String?>(null) }
    var savingPercent by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(mapOf<String, android.net.Uri>()) }
    var saveError by remember { mutableStateOf<String?>(null) }
    // A day checked again in Analyse comes back with new stories: read the day again when it finishes.
    LaunchedEffect(VideoImport.busy) { if (!VideoImport.busy) dayEdits++ }
    LaunchedEffect(open, history, dayEdits) {
        val h = history ?: return@LaunchedEffect
        days = withContext(Dispatchers.IO) {
            open.associateWith { date ->
                val filmed = h.days.firstOrNull { it.date == date }?.clips.orEmpty().filter { it.fromVideo == null && it.rally.court.exists() }
                VideoImport.dayPast("Play · " + date.format(SHORT_DAY), filmed.map { it.rally.video to it.taken.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() })
            }
        }
    }

    // The full match grows while its last parts are shrunk; reread it once they are done.
    LaunchedEffect(MatchFootage.pending == 0) { if (MatchFootage.pending == 0) match = withContext(Dispatchers.IO) { MatchFootage.load(context) } }
    LaunchedEffect(reload) {
        history = dir?.let { withContext(Dispatchers.IO) { load(context, it) } } ?: History(emptyList(), 0, 0)
        match = withContext(Dispatchers.IO) { MatchFootage.load(context) }
    }
    LaunchedEffect(armed) {
        if (armed != null) {
            delay(5_000)
            armed = null
        }
    }

    fun twoTap(key: String, clips: List<Clip>) {
        if (busy || clips.isEmpty()) return
        if (armed != key) {
            armed = key
            return
        }
        armed = null
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { delete(clips) }
            busy = false
            reload++
        }
    }

    val h = history
    val portrait = isPortrait()
    val fullMatch = match
    if (watchMatch && fullMatch != null) return MatchReplay(fullMatch, onBack = { watchMatch = false })
    if (movement) return MovementScreen(onBack = { movement = false })
    report?.let { return MatchReportScreen(it, onBack = { report = null }) }
    reel?.let { return HighlightReel(it, onBack = { reel = null }) }
    rally3d?.let { (items, index) -> return StoryReplay(items, index, onIndex = { rally3d = items to it }, onBack = { rally3d = null }) }
    openDay3D?.let { (past, index) -> return Rally3DScreen(past, index, onIndex = { openDay3D = past to it }, onBack = { openDay3D = null }) }
    openShot?.let { (past, index) ->
        return ShotScreen(
            past, index, onIndex = { openShot = past to it }, onBack = { openShot = null },
            on3D = { openDay3D = past to index }, onEdited = { dayEdits++ },
        )
    }
    replay?.let { (clips, index) ->
        // Numbered in the order they were played, so R1 is the day's first rally.
        val order = clips.sortedBy { it.taken }
        val items = clips.map { c ->
            ReplayItem(c.rally.video, c.call!!.copy(rally = order.indexOf(c) + 1), c.fromVideo?.let { "VIDEO" } ?: "LINE CALL")
        }
        return RallyReplay(items, index, onIndex = { replay = clips to it }, onBack = { replay = null })
    }
    val header = @Composable { m: Modifier, scroll: Boolean ->
        Column(
            m.panel().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("MATCH CENTRE", style = CourtType.eyebrow, color = Palette.Accent)
            Text("History", style = MaterialTheme.typography.headlineSmall)
            // A day of clips still waiting for the laptop would only show zeros, so the board skips it.
            h?.days?.firstOrNull { it.called > 0 }?.let { SessionBoard(it) }
            if (fullMatch != null) {
                PrimaryButton(
                    "Watch the full match (${fullMatch.rallies} rallies, ${mb(fullMatch.bytes)})",
                    onClick = { watchMatch = true },
                    icon = CourtIcons.Play,
                    modifier = Modifier.fillMaxWidth(),
                )
                // The rally clips stay in the days below; only the watch-back copy goes.
                SecondaryButton(
                    if (armed == "match") "Tap again to delete the full match" else "Delete the full match video",
                    onClick = {
                        if (armed == "match") { armed = null; MatchFootage.clear(context); match = null } else armed = "match"
                    },
                    armed = armed == "match",
                    icon = CourtIcons.Delete,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            h?.days?.firstOrNull()?.let { day ->
                PrimaryButton(
                    "Match report: ${day.date.format(SHORT_DAY)}",
                    onClick = {
                        scope.launch {
                            report = withContext(Dispatchers.IO) {
                                ReportInput(day.date, day.clips.mapNotNull { it.call }, dayStories(day.clips.map { it.rally.video }), dayMoves(context, day.date))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            h?.days?.firstOrNull()?.let { day ->
                SecondaryButton(
                    "Highlights: ${day.date.format(SHORT_DAY)}",
                    onClick = {
                        scope.launch {
                            reel = withContext(Dispatchers.IO) {
                                // From every video analysed that day, Play's own sessions included.
                                val pasts = VideoImport.list(context).filter { p ->
                                    java.time.Instant.ofEpochMilli(p.created).atZone(ZoneId.systemDefault()).toLocalDate() == day.date
                                }
                                pickHighlights(
                                    pasts.flatMap { p -> trackedRallies(p.shots).map { ReelRally(it, p.stories) } },
                                    who = { PlayerProfiles.shown(context, it) },
                                )
                            }
                        }
                    },
                    icon = CourtIcons.Play,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SecondaryButton("Player movement and heatmaps", onClick = { movement = true }, modifier = Modifier.fillMaxWidth())
            val finishing = MatchFootage.pending
            if (finishing > 0) {
                SupportingText(if (finishing == 1) "Finishing the full match: 1 part left" else "Finishing the full match: $finishing parts left")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (h == null) "Reading clips..." else "${mb(h.usedBytes)} used · ${mb(h.freeBytes)} free",
                    style = MaterialTheme.typography.bodyMedium.merge(CourtType.number),
                    color = Palette.Muted,
                    modifier = Modifier.weight(1f),
                )
                if (portrait) SecondaryButton("Refresh", onClick = { reload++ }, enabled = !busy, icon = CourtIcons.Refresh)
            }
            if (h != null) {
                val old = remember(h) { cleanable(h) }
                // Portrait is short of height for the clip list; the button text already says what it deletes.
                if (!portrait) SupportingText("Clean up clips already called and older than $KEEP_DAYS days. Uncalled clips are kept.")
                SecondaryButton(
                    when {
                        old.isEmpty() -> "Nothing to clean up"
                        armed == "cleanup" -> "Tap again to delete ${old.size} clips"
                        else -> "Delete ${old.size} old called clips (${mb(old.sumOf { it.bytes })})"
                    },
                    onClick = { twoTap("cleanup", old) },
                    enabled = !busy && old.isNotEmpty(),
                    armed = armed == "cleanup",
                    icon = CourtIcons.Delete,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!portrait) SecondaryButton("Refresh", onClick = { reload++ }, enabled = !busy, icon = CourtIcons.Refresh, modifier = Modifier.fillMaxWidth())
        }
    }
    val list: LazyListScope.() -> Unit = {
        if (h != null && h.days.isEmpty()) item {
            Box(Modifier.fillMaxWidth().panel().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("No clips recorded yet.", style = MaterialTheme.typography.titleMedium, color = Palette.Muted)
            }
        }
        h?.days?.forEachIndexed { i, day ->
            val expanded = day.date in open
            item(key = day.date.toString()) {
                DayRow(day, expanded, latest = i == 0) { open = if (expanded) open - day.date else open + day.date }
            }
            if (expanded) {
                val called = day.clips.filter { it.call != null }
                val filmed = day.clips.filter { it.fromVideo == null && it.rally.court.exists() }
                // Pieces Play never checked have no shots saved; Analyse checks them first.
                val unchecked = filmed.filter { !File(it.rally.video.parentFile, it.rally.video.nameWithoutExtension + ".shots.json").exists() }
                if (unchecked.isNotEmpty()) item(key = day.date.toString() + "-analyse") {
                    Column(Modifier.padding(start = 16.dp, top = 2.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PrimaryButton(
                            if (VideoImport.busy) "Analyse is busy with another video" else "Watch this match shot by shot",
                            enabled = !VideoImport.busy,
                            onClick = {
                                VideoImport.openSession(
                                    context,
                                    "Play · " + day.date.format(SHORT_DAY),
                                    day.date.format(DateTimeFormatter.BASIC_ISO_DATE),
                                    filmed.map { it.rally.video to it.taken.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() },
                                )
                                onOpenAnalyse()
                            },
                            icon = CourtIcons.Analyse,
                        )
                        SupportingText("${unchecked.size} of ${filmed.size} clips were never checked, so their rallies are not listed below yet. This checks them in Analyse; it takes a while.")
                    }
                }
                days[day.date]?.let { past ->
                    val rallies = trackedRallies(past.shots)
                    if (rallies.isNotEmpty()) item(key = day.date.toString() + "-rallies") {
                        Column(Modifier.padding(start = 16.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SectionHeader("Rallies (${rallies.size})")
                            SupportingText("Tap a rally for every shot's video, speed, angle and hitter. Save puts it in the gallery with the stats on the picture, ready to share.")
                            saveError?.let { SupportingText(it, color = Palette.Out) }
                            if (VideoImport.busy) {
                                SupportingText("${VideoImport.status} · ${(VideoImport.progress * 100).roundToInt()}%. Keep the phone plugged in; the list updates when it is done.")
                                SecondaryButton("Stop checking", onClick = VideoImport::cancel)
                            } else {
                                SecondaryButton(
                                    "Check again at full detail",
                                    onClick = {
                                        VideoImport.openSession(
                                            context, "Play · " + day.date.format(SHORT_DAY), day.date.format(DateTimeFormatter.BASIC_ISO_DATE),
                                            filmed.map { it.rally.video to it.taken.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() },
                                            again = true,
                                        )
                                    },
                                    icon = CourtIcons.Analyse,
                                )
                                SupportingText("Looks at every frame of every clip and carries hidden landings to the floor: more rallies get an IN or OUT, and speeds firm up. About half a minute a clip; hitters you corrected are found afresh.")
                            }
                            rallies.forEachIndexed { i, rally ->
                                val key = "${day.date}:$i"
                                val story = storyOf(rally, past.stories)
                                val facts = rallyShots(rally, past.stories)
                                val at = java.time.Instant.ofEpochMilli(past.created + (rally.first().atSeconds * 1000).toLong()).atZone(ZoneId.systemDefault()).toLocalTime()
                                val title = "Rally ${i + 1} · " + at.format(DateTimeFormatter.ofPattern("HH:mm"))
                                DayRallyRow(
                                    number = i + 1,
                                    time = at.format(TIME_FORMAT),
                                    shots = facts.size.takeIf { it > 0 } ?: rally.size,
                                    unseen = missedShots(rally),
                                    fastest = facts.mapNotNull { it.second.speedKmh }.maxOrNull(),
                                    end = story?.end?.label,
                                    onOpen = { openShot = past to i },
                                    saveText = when {
                                        saving == key -> "Saving… $savingPercent%"
                                        key in saved -> "Saved"
                                        else -> "Save"
                                    },
                                    saveEnabled = saving == null,
                                    onSave = {
                                        saving = key
                                        savingPercent = 0
                                        saveError = null
                                        RallyExport.save(
                                            context, title, rally, facts.map { it.first to it.second }, story,
                                            onProgress = { savingPercent = it },
                                            onDone = { r ->
                                                saving = null
                                                r.onSuccess { saved = saved + (key to it) }
                                                    .onFailure { saveError = "Rally ${i + 1} could not be saved: ${it.message}" }
                                            },
                                        )
                                    },
                                    onShare = saved[key]?.let { uri -> { RallyExport.share(context, uri) } },
                                )
                            }
                        }
                    }
                }
                items(day.clips, key = { it.rally.video.absolutePath }) { c ->
                    val key = "clip-" + c.rally.video.absolutePath
                    val plays = day.clips.filter { it.call == null }.sortedBy { it.taken }.flatMap { p -> p.shown3D.map { p to it } }
                    ClipRow(
                        c,
                        onOpen = when {
                            c.call != null -> ({ replay = called to called.indexOf(c) })
                            c.shown3D.isNotEmpty() -> ({ rally3d = plays to plays.indexOfFirst { it.first === c } })
                            else -> null
                        },
                        deleteArmed = armed == key, onDelete = { twoTap(key, listOf(c)) },
                        onChecked = { reload++ },
                    )
                }
                item(key = day.date.toString() + "-delete") {
                    val key = "day-${day.date}"
                    SecondaryButton(
                        if (armed == key) "Tap again to delete ${day.clips.size} clips" else "Delete this day (${mb(day.bytes)})",
                        onClick = { twoTap(key, day.clips) },
                        enabled = !busy,
                        armed = armed == key,
                        icon = CourtIcons.Delete,
                        modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 10.dp),
                    )
                }
            }
        }
    }
    if (portrait) {
        // One scrolling list in portrait, so the board scrolls away and the clips get the whole screen.
        LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "header") { header(Modifier.fillMaxWidth().padding(bottom = 6.dp), false) }
            list()
        }
    } else {
        SplitPanes(false, Modifier.fillMaxSize().padding(12.dp), firstWidth = 272.dp, first = {
            header(Modifier.fillMaxSize(), true)
        }) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp), content = list)
        }
    }
}

/**
 * The latest session as a broadcast stat board: how many calls and how they
 * split, the fastest shot and the closest call.
 */
@Composable
private fun SessionBoard(day: Day) {
    Column(Modifier.fillMaxWidth().clip(RowShape).background(Palette.Raised)) {
        Row(
            Modifier.fillMaxWidth().clip(SlantShape(10.dp)).background(CyanStrip).padding(start = 10.dp, end = 18.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("LATEST SESSION", style = bfont(12.sp, FontWeight.ExtraBold, 0.18), color = Palette.OnAccent, modifier = Modifier.weight(1f))
            Text(day.date.format(SHORT_DAY).uppercase(), style = bfont(12.sp, FontWeight.ExtraBold, 0.12), color = Palette.OnAccent)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("${day.called}", "CALLS", Palette.Chalk, Modifier.weight(1f))
            Stat("${day.count("IN")}", "IN", Palette.In, Modifier.weight(1f))
            Stat("${day.count("OUT")}", "OUT", Palette.Out, Modifier.weight(1f))
            Stat("${day.count("TOO CLOSE")}", "CLOSE", Palette.TooClose, Modifier.weight(1f))
        }
        SplitBar(day, Modifier.padding(horizontal = 12.dp))
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat(day.fastest?.speedText() ?: "-", "TOP SPEED", Palette.Chalk, Modifier.weight(1f), small = true)
            Stat(day.closest?.let { "%.1f cm".format(abs(it.marginCm)) } ?: "-", "CLOSEST CALL", day.closest?.let { callColor(it.label) } ?: Palette.Chalk, Modifier.weight(1f), small = true)
        }
    }
}

@Composable
private fun Stat(value: String, label: String, color: Color, modifier: Modifier = Modifier, small: Boolean = false) {
    Column(modifier) {
        Text(value, style = bfont(if (small) 22.sp else 32.sp, FontWeight.ExtraBold, 0.0), color = color, maxLines = 1, softWrap = false)
        Text(label, style = bfont(11.sp, spacing = 0.16), color = Palette.Muted, maxLines = 1)
    }
}

/** How the day's calls split, as one bar in the call colours; empty days show a plain track. */
@Composable
private fun SplitBar(day: Day, modifier: Modifier = Modifier) {
    val parts = listOf("IN", "OUT", "TOO CLOSE", "NO CALL").map { it to day.count(it) }.filter { it.second > 0 }
    Row(modifier.fillMaxWidth().height(6.dp).clip(RowShape).background(Palette.Hairline)) {
        parts.forEach { (label, n) -> Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(callColor(label))) }
    }
}

@Composable
private fun DayRow(day: Day, expanded: Boolean, latest: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .panel(raised = true, shape = RowShape)
            .clickable(onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                day.date.format(DAY_FORMAT).uppercase(),
                style = bfont(15.sp, FontWeight.ExtraBold, 0.1),
                color = if (latest) Palette.OnAccent else Palette.Chalk,
                maxLines = 1,
                modifier = Modifier
                    .clip(SlantShape(10.dp))
                    .background(if (latest) CyanStrip else Brush.horizontalGradient(listOf(Palette.Outline, Palette.Outline)))
                    .padding(start = 12.dp, end = 22.dp, top = 6.dp, bottom = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            Icon(if (expanded) CourtIcons.ChevronDown else CourtIcons.ChevronRight, contentDescription = if (expanded) "Hide clips" else "Show clips", tint = Palette.Muted, modifier = Modifier.padding(end = 10.dp).size(20.dp))
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Count(day.count("IN"), "IN", Palette.In)
                Count(day.count("OUT"), "OUT", Palette.Out)
                Count(day.count("TOO CLOSE"), "CLOSE", Palette.TooClose)
                Count(day.count("NO CALL"), "NO CALL", Palette.Muted)
            }
            SplitBar(day)
            Text(
                listOfNotNull(
                    if (day.clips.size == 1) "1 clip" else "${day.clips.size} clips",
                    day.fastest?.speedText()?.let { "top $it" },
                    day.closest?.let { "closest %.1f cm".format(abs(it.marginCm)) },
                    mb(day.bytes),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall.merge(CourtType.number),
                color = Palette.Muted,
            )
        }
    }
}

@Composable
private fun Count(n: Int, label: String, color: Color) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$n", style = bfont(20.sp, FontWeight.ExtraBold, 0.0), color = if (n == 0) Palette.Muted else color)
        Text(label, style = bfont(11.sp, spacing = 0.14), color = Palette.Muted, modifier = Modifier.padding(bottom = 3.dp))
    }
}

/** One clip, led by its verdict on a slanted block like the call banner, so a list reads at a glance. */
@Composable
private fun ClipRow(clip: Clip, onOpen: (() -> Unit)?, deleteArmed: Boolean, onDelete: () -> Unit, onChecked: () -> Unit) {
    val c = clip.call
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp).clip(RowShape).panel(shape = RowShape)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier),
    ) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(96.dp)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
                    .clip(SlantShape(10.dp))
                    .background(if (c != null) callColor(c.label) else Palette.Raised),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    c?.label ?: if (clip.shown3D.isNotEmpty()) "PLAY" else "NOT CHECKED",
                    style = bfont(if (c?.label == "TOO CLOSE" || c == null) 13.sp else 20.sp, FontWeight.ExtraBold, 0.02, italic = true),
                    color = if (c != null) Palette.OnCall else Palette.Muted,
                    maxLines = 1, softWrap = false,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    c?.let { Text("%.1f cm".format(it.marginCm), style = bfont(18.sp, FontWeight.ExtraBold, 0.0), color = Palette.Chalk) }
                    c?.speedText()?.let { Text(it, style = bfont(16.sp), color = Palette.Chalk) }
                    c?.let { Text(it.landingSource, style = bfont(12.sp, spacing = 0.08), color = if (it.landingHidden) Palette.TooClose else Palette.Muted) }
                }
                Text(
                    listOfNotNull(
                        clip.fromVideo ?: clip.taken.format(TIME_FORMAT),
                        clip.shown3D.sumOf { it.shots.size }.takeIf { c == null && it > 0 }?.let { "$it shots" },
                        clip.truthCm?.let { "chalk %.1f cm %s".format(abs(it), if (it >= 0) "in" else "out") },
                        mb(clip.bytes),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.merge(CourtType.number),
                    color = Palette.Muted,
                )
            }
            if (onOpen != null) {
                Icon(CourtIcons.ChevronRight, contentDescription = "Open the 3D replay", tint = Palette.Accent, modifier = Modifier.padding(end = 10.dp).size(20.dp))
            }
        }
        Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (clip.rally.court.exists()) Box(Modifier.weight(1f)) { PhoneCallRow(clip.rally, onChecked) } else Spacer(Modifier.weight(1f))
            SecondaryButton(if (deleteArmed) "Tap again" else "Delete", onClick = onDelete, armed = deleteArmed, icon = CourtIcons.Delete)
        }
    }
}
/**
 * Runs the rally through the phone's own pipeline and shows its call next to
 * the laptop's, so the two can be compared on real clips before the phone
 * makes calls by itself on court.
 */
@Composable
private fun PhoneCallRow(rally: SavedRally, onChecked: () -> Unit) {
    val scope = rememberCoroutineScope()
    var result by remember(rally.video) {
        mutableStateOf(
            PhoneCaller.phoneCallFile(rally).takeIf { it.exists() }
                ?.let { runCatching { RallyCall.fromJson(org.json.JSONObject(it.readText())) }.getOrNull() }
                ?.let(::phoneText),
        )
    }
    var busy by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SecondaryButton(if (result == null) "Check on this phone" else "Check again", enabled = !busy, onClick = {
            busy = true
            result = "Checking on this phone…"
            scope.launch {
                result = withContext(Dispatchers.Default) {
                    runCatching {
                        // Shots and stories are kept too, so a clip with no landing still opens in 3D and shot by shot.
                        PhoneCaller.call(
                            rally,
                            onShots = { s -> if (s.isNotEmpty()) runCatching { VideoImport.writeShots(rally.video, s) } },
                            onStories = { st -> if (st.isNotEmpty()) runCatching { StoryFile.write(storyFileOf(rally.video), st) } },
                        ) { f -> scope.launch { if (busy) result = "Checking on this phone… ${(f * 100).roundToInt()}%" } }
                    }.fold(::phoneText) { "Phone could not call it: ${it.message}" }
                }
                busy = false
                onChecked()
            }
        })
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall.merge(CourtType.number), color = Palette.Muted) }
    }
}

private fun phoneText(c: RallyCall) =
    "Phone: ${c.label} %.1f cm ± %.1f".format(c.marginCm, c.sigmaCm) +
        (c.speedText()?.let { " · $it" } ?: "") + " · took %.0f s".format(c.secondsToCall)

/**
 * Uncalled rallies in 3D, full screen as a called one's replay is: every fitted shot over the court,
 * with each shot's speed and height below. Previous and Next walk the day's rallies in playing order.
 */
@Composable
private fun StoryReplay(items: List<Pair<Clip, com.courtcommander.court.RallyStory>>, index: Int, onIndex: (Int) -> Unit, onBack: () -> Unit) {
    val (clip, story) = items.getOrNull(index) ?: return
    var again by remember(index) { mutableIntStateOf(0) }
    val phoneAt = remember(clip.rally.video) { phoneOf(clip.rally.video) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RowShape).panel()) {
            RallyArcsView(story, Modifier.fillMaxSize(), replayKey = again, phone = phoneAt)
            TagBug("RALLY 3D", clip.taken.format(TIME_FORMAT), Modifier.align(Alignment.TopStart).padding(12.dp))
            CallPill(story.end.label, Modifier.align(Alignment.TopEnd).padding(12.dp))
        }
        Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) { StoryFacts(story) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Back", onClick = onBack)
            SecondaryButton("Replay", onClick = { again++ })
            SecondaryButton("Previous", onClick = { onIndex(index - 1) }, enabled = index > 0)
            SecondaryButton("Next", onClick = { onIndex(index + 1) }, enabled = index < items.lastIndex)
        }
    }
}

/** One rally of a day's play: when, how long, its fastest shot and how it ended, with Save and Share. */
@Composable
private fun DayRallyRow(
    number: Int, time: String, shots: Int, fastest: Double?, end: String?,
    /** Shots hit but never seen, estimated from gaps in play: added to the count and said so. */
    unseen: Int = 0,
    onOpen: () -> Unit, saveText: String, saveEnabled: Boolean, onSave: () -> Unit, onShare: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clip(RowShape).panel(shape = RowShape).clickable(onClick = onOpen).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("R$number", style = bfont(20.sp, FontWeight.ExtraBold, 0.0), color = Palette.Accent)
        Column(Modifier.weight(1f)) {
            Text(
                listOfNotNull(
                    if (unseen > 0) "${shots + unseen} shots ($unseen estimated)" else "$shots shots",
                    fastest?.let { "fastest ${it.roundToInt()} km/h" },
                ).joinToString(" · "),
                style = bfont(16.sp), color = Palette.Chalk,
            )
            Text(listOfNotNull(time, end?.let { "ends $it" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall.merge(CourtType.number), color = Palette.Muted)
        }
        onShare?.let { SecondaryButton("Share", onClick = it, icon = CourtIcons.Share) }
        SecondaryButton(saveText, onClick = onSave, enabled = saveEnabled && saveText == "Save", icon = CourtIcons.Download)
    }
}
