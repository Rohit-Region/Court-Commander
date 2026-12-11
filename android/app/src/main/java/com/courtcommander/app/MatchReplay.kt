package com.courtcommander.app

import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The last match played back from start to finish, one segment after another,
 * with a jump to every rally. Each segment is a separate file, so the picture
 * blinks briefly between them.
 */
@Composable
fun MatchReplay(match: MatchFootage.Match, onBack: () -> Unit) {
    val pieces = match.pieces
    val index = remember(match) { mutableIntStateOf(0) }
    var paused by remember(match) { mutableStateOf(false) }
    val player = remember { arrayOfNulls<VideoView>(1) }
    val i = index.intValue.coerceIn(0, pieces.lastIndex)
    val piece = pieces[i]
    val portrait = isPortrait()

    fun go(to: Int) {
        index.intValue = to.coerceIn(0, pieces.lastIndex)
        paused = false
    }

    val video = @Composable { m: Modifier ->
        Box(m.clip(RowShape).panel()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    VideoView(ctx).apply {
                        player[0] = this
                        // Read through the state object, so the listener set once still sees the current segment.
                        setOnCompletionListener { if (index.intValue < pieces.lastIndex) index.intValue++ }
                    }
                },
                update = { v ->
                    val path = piece.video.absolutePath
                    if (v.tag != path) {
                        v.tag = path
                        v.setVideoPath(path)
                        if (!paused) v.start()
                    }
                },
            )
            TagBug("FULL MATCH", clock(i * MatchFootage.PIECE_SECONDS), Modifier.align(Alignment.TopStart).padding(12.dp))
            piece.rally?.let { TagBug("RALLY", "R$it", Modifier.align(Alignment.TopEnd).padding(12.dp), color = Palette.In) }
        }
    }
    val controls = @Composable { m: Modifier ->
        Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Part ${i + 1} of ${pieces.size} · about ${(pieces.size * MatchFootage.PIECE_SECONDS + 59) / 60} min · ${match.rallies} rallies",
                style = MaterialTheme.typography.bodyMedium.merge(CourtType.number), color = Palette.Muted,
            )
            if (match.capped) {
                SupportingText("Some play between rallies was not kept: the match passed 20 GB or the phone was nearly full.")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Previous", onClick = { go(i - 1) }, enabled = i > 0)
                PrimaryButton(if (paused) "Play" else "Pause", onClick = {
                    paused = !paused
                    player[0]?.let { if (paused) it.pause() else it.start() }
                })
                SecondaryButton("Next", onClick = { go(i + 1) }, enabled = i < pieces.lastIndex)
            }
            if (match.rallies > 0) {
                SectionHeader("Jump to a rally")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    pieces.forEachIndexed { k, p ->
                        p.rally?.let { r -> ChoiceChip("R$r ${clock(k * MatchFootage.PIECE_SECONDS)}", selected = k == i, onClick = { go(k) }) }
                    }
                }
            }
            SecondaryButton("Back", onClick = onBack)
        }
    }

    if (portrait) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            video(Modifier.fillMaxWidth().weight(1f).heightIn(min = 200.dp))
            controls(Modifier.fillMaxWidth().weight(0.8f))
        }
    } else {
        SplitPanes(false, Modifier.fillMaxSize().padding(12.dp), secondWidth = 320.dp, first = { video(Modifier.fillMaxSize()) }) {
            controls(Modifier.fillMaxSize())
        }
    }
}
