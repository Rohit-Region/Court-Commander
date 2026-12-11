package com.courtcommander.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs

/** A called rally to replay: its clip when the phone still has it, and the tag shown over the replay. */
class ReplayItem(val video: File?, val call: RallyCall, val tag: String)

/**
 * One called rally, played back the way it was on court: the 3D replay first,
 * then the stamp and the banner, with the close-up and the slow-motion clip a
 * tap away. [items] in playing order; Previous and Next walk through them.
 */
@Composable
fun RallyReplay(items: List<ReplayItem>, index: Int, onIndex: (Int) -> Unit, onBack: () -> Unit) {
    val found = items.getOrNull(index) ?: return
    // Items are rebuilt by the caller on every pass, so the state follows the clip, not the object.
    val key = found.video?.absolutePath ?: "$index-${found.call.rally}"
    val call = found.call
    val path = call.flightPath
    val video = found.video
    val fps = video?.let(::fpsFromName)
    val color = callColor(call.label)
    val canReplay = video != null && fps != null && call.landingFrame != null && video.exists()
    val hasCloseUp = call.landingX != null && call.landingY != null
    var view by remember(key) { mutableStateOf(if (path != null) Evidence.REPLAY_3D else Evidence.CLOSE_UP) }
    var replayKey by remember(key) { mutableStateOf(0) }
    var revealed by remember(key) { mutableStateOf(path == null) }
    val context = LocalContext.current
    LaunchedEffect(key, revealed) {
        if (revealed) Stings.play(context, Stings.forCall(call.label))
    }
    val portrait = isPortrait()
    // Older calls did not keep where the phone stood; the court saved beside the clip says.
    val phoneAt = remember(key) { call.phoneAt ?: phoneOf(video) }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RowShape).panel()) {
            when {
                view == Evidence.REPLAY_3D && path != null ->
                    ReplayView(path, call.sigmaCm / 100, color, Modifier.fillMaxSize(), replayKey, phone = phoneAt) { revealed = true }
                view == Evidence.VIDEO && canReplay ->
                    LandingReplay(video!!, call.landingFrame!!, fps!!, Modifier.fillMaxSize())
                hasCloseUp ->
                    LandingZoom(
                        call.marginCm / 100, call.sigmaCm / 100, color,
                        nearestLine(call.landingX!!, call.landingY!!, call.singles).name,
                        Modifier.fillMaxSize(),
                        predicted = call.landingHidden,
                    )
                else -> Text(
                    "No 3D replay for this rally: the shuttle's flight could not be followed down to the floor.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
            TagBug(found.tag, "R${call.rally}", Modifier.align(Alignment.TopStart).padding(12.dp))
            if (revealed && view == Evidence.REPLAY_3D) {
                val sub = when (call.label) {
                    "TOO CLOSE" -> "TOO CLOSE TO CALL"
                    // The margin of an untrusted fit is not worth printing as if it were a call.
                    "NO CALL" -> "NOT SURE ENOUGH TO CALL"
                    else -> "%.1f CM %s".format(abs(call.marginCm), if (call.marginCm >= 0) "INSIDE" else "OUTSIDE")
                }
                CallStamp(call.label, sub, Modifier.align(Alignment.TopCenter).padding(top = 48.dp), delayMs = 150, color = color)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (path != null) ChoiceChip("3D replay", selected = view == Evidence.REPLAY_3D, onClick = { view = Evidence.REPLAY_3D; replayKey++ })
            if (hasCloseUp) ChoiceChip("Close-up", selected = view == Evidence.CLOSE_UP, onClick = { view = Evidence.CLOSE_UP; revealed = true })
            if (canReplay) ChoiceChip("Slow-mo", selected = view == Evidence.VIDEO, onClick = { view = Evidence.VIDEO; revealed = true })
        }
        // Composed only once revealed, so it slides in when the replay lands.
        if (revealed) LowerThird(call, Modifier.fillMaxWidth(), compact = portrait)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton("Back", onClick = onBack)
            Box(Modifier.weight(1f))
            SecondaryButton("Previous", onClick = { onIndex(index - 1) }, enabled = index > 0)
            SecondaryButton("Next", onClick = { onIndex(index + 1) }, enabled = index < items.size - 1)
        }
    }
}
