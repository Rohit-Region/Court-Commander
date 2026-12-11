package com.courtcommander.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotKind
import kotlin.math.abs

/** One moment of the reel: what it was, and the stretch of video to play (one shot, or a whole rally). */
internal class Highlight(val title: String, val detail: String, val rally: List<VideoImport.Shot>, val only: ShotWindow?)

/** A followed rally and the stories of the video it came from, as the reel picks from them. */
internal class ReelRally(val shots: List<VideoImport.Shot>, val stories: Map<String, RallyStory>) {
    val story: RallyStory? get() = storyOf(shots, stories)
}

/** Calls nearer the line than this are the ones worth seeing again. */
private const val CLOSE_CALL_M = 0.10
private const val CLOSE_CALLS_SHOWN = 2

/**
 * The day's best moments, in the order a highlights show runs them: the fastest shot, the hardest
 * smash when that was another shot, the longest rally, then the calls nearest the line. Each moment
 * is picked once; a day with nothing measured still gets its longest rally.
 */
internal fun pickHighlights(rallies: List<ReelRally>, who: (String) -> String = { it }): List<Highlight> {
    val out = ArrayList<Highlight>()
    val shots = rallies.flatMap { r -> rallyShots(r.shots, r.stories).map { (piece, f) -> Triple(r, f, piece) } }
        .filter { it.second.speedKmh != null }
    fun window(piece: Int, f: com.courtcommander.court.ShotFacts) = ShotWindow(piece, f.startFrame.coerceAtLeast(0), f.endFrame)
    fun detail(f: com.courtcommander.court.ShotFacts) =
        listOfNotNull("%.0f km/h".format(f.speedKmh), f.kind?.label?.lowercase(), f.hitter?.let(who)).joinToString(" · ")
    val fastest = shots.maxByOrNull { it.second.speedKmh!! }
    fastest?.let { (r, f, piece) -> out += Highlight("FASTEST SHOT", detail(f), r.shots, window(piece, f)) }
    shots.filter { it.second.kind == ShotKind.SMASH && it !== fastest }.maxByOrNull { it.second.speedKmh!! }
        ?.let { (r, f, piece) -> out += Highlight("HARDEST SMASH", detail(f), r.shots, window(piece, f)) }
    rallies.filter { it.shots.size >= 3 }.maxByOrNull { it.shots.size }?.let { r ->
        out += Highlight("LONGEST RALLY", "${r.shots.size} shots" + (r.story?.let { " · ended ${it.end.label}" } ?: ""), r.shots, null)
    }
    rallies.mapNotNull { r -> r.story?.let { st -> st.call?.let { c -> Triple(r, st, c) } } }
        .filter { abs(it.third.marginM) <= CLOSE_CALL_M }
        .sortedBy { abs(it.third.marginM) }
        .take(CLOSE_CALLS_SHOWN)
        .forEach { (r, st, c) -> out += Highlight("CLOSE CALL", "${st.end.label} by %.1f cm".format(abs(c.marginM) * 100), r.shots, null) }
    return out
}

/**
 * The reel itself: each highlight plays through once in slow motion with its name over it, then the
 * next, round to the start after the last. Previous and Next skip by hand; a screen recording of it
 * is the clip for the group chat.
 */
@Composable
internal fun HighlightReel(items: List<Highlight>, onBack: () -> Unit) {
    var at by remember { mutableIntStateOf(0) }
    var slow by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (items.isEmpty()) {
            SupportingText("No highlights yet: they come from matches opened shot by shot, from History or an analysed video.")
            SecondaryButton("Back", onClick = onBack)
            return
        }
        val h = items[at % items.size]
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(at) {
                ShotReplay(h.rally, Modifier.fillMaxSize().clip(RowShape).panel(), slow = slow, only = h.only, onLooped = { at = (at + 1) % items.size })
            }
            Column(Modifier.align(Alignment.TopStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TagBug(h.title, "${at % items.size + 1} of ${items.size}")
                Text(
                    h.detail, style = CourtType.number, color = Palette.Chalk, fontSize = 18.sp,
                    modifier = Modifier.background(Palette.Ground.copy(alpha = 0.75f), RowShape).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Back", onClick = onBack)
            SecondaryButton(if (slow) "Real speed" else "Slow motion", onClick = { slow = !slow })
            SecondaryButton("Previous", onClick = { at = (at - 1 + items.size) % items.size })
            SecondaryButton("Next", onClick = { at = (at + 1) % items.size })
        }
        SupportingText("To share it, use the phone's screen recorder while the reel plays.")
    }
}
