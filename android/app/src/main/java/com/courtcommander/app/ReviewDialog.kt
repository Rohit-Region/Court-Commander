package com.courtcommander.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Quick checks after a session: one unsure path at a time, its picture with the path marked, and
 * three answers. Each answer is saved and the flight score refitted straight away ([HallLearning]).
 */
@Composable
internal fun ReviewDialog(onDone: () -> Unit) {
    var items by remember { mutableStateOf(HallLearning.pending()) }
    var done by remember { mutableStateOf(0) }
    var confirmForget by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(16.dp).background(Palette.Ground, RoundedCornerShape(16.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val item = items.firstOrNull()
            if (item == null) {
                SectionHeader("All checked")
                Text(if (done > 0) "Thanks: $done answered." else "Nothing waiting.", style = MaterialTheme.typography.headlineSmall)
                LearningStatus()
                PrimaryButton("Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
            } else {
                SectionHeader("Is the marked spot the shuttle?")
                SupportingText("The phone answers most of these itself; these are the ones it could not settle. The magenta dots are where it followed something. Shuttle only if they follow the shuttle in flight.")
                val bitmap = remember(item.id) { runCatching { android.graphics.BitmapFactory.decodeFile(item.image.path) }.getOrNull() }
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Palette.Panel), contentAlignment = Alignment.Center) {
                    if (bitmap != null) Image(bitmap.asImageBitmap(), "The path in question", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
                    else Text("Picture missing", color = Palette.Muted)
                }
                Text("${done + 1} of ${done + items.size}", color = Palette.Muted, style = MaterialTheme.typography.labelLarge)
                fun answer(shuttle: Boolean?) {
                    HallLearning.answer(item, shuttle)
                    if (shuttle != null) done++
                    items = items.drop(1)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Shuttle", onClick = { answer(true) }, color = Palette.In, modifier = Modifier.weight(1f), large = true)
                    PrimaryButton("Not shuttle", onClick = { answer(false) }, color = Palette.Out, modifier = Modifier.weight(1f), large = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Not sure, skip", onClick = { answer(null) }, modifier = Modifier.weight(1f))
                    SecondaryButton("Stop", onClick = onDone, modifier = Modifier.weight(1f))
                }
            }
            // Starting again needs a second tap: it throws away every answer given so far.
            if (confirmForget) {
                Text("Forget every hall's colours, every answer, and every refitted score?", color = Palette.Out)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Forget all", onClick = { HallLearning.forget(); items = emptyList(); confirmForget = false }, color = Palette.Out, modifier = Modifier.weight(1f))
                    SecondaryButton("Keep", onClick = { confirmForget = false }, modifier = Modifier.weight(1f))
                }
            } else {
                SecondaryButton("Forget what was learned…", onClick = { confirmForget = true }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** What the phone has learned so far, in a sentence or two. */
@Composable
private fun LearningStatus() {
    val colours = HallLearning.flightsLearned()
    SupportingText(
        listOf(
            if (colours >= com.courtcommander.court.HallTuning.MIN_FLIGHTS) "Shuttle colour tuned to this hall from $colours sure flights."
            else "Shuttle colour: $colours of ${com.courtcommander.court.HallTuning.MIN_FLIGHTS} sure flights needed to tune to this hall.",
            "The phone answered ${HallLearning.selfAnswered} unsure paths itself; you answered ${HallLearning.answered}.",
            if (HallLearning.refitted) "Shuttle score refitted for this hall."
            else "Shuttle score not refitted yet: it needs at least ${com.courtcommander.court.FlightModel.MIN_EACH} shuttle and ${com.courtcommander.court.FlightModel.MIN_NOT} not-shuttle answers, and the refit must do better.",
            if (HallLearning.halls > 1) "Learning kept for ${HallLearning.halls} halls." else "",
        ).filter { it.isNotEmpty() }.joinToString(" "),
    )
    // Day by day: what was learned, so improvement over the week can be seen, not just believed.
    val days = HallLearning.recentDays()
    if (days.isNotEmpty()) {
        SectionHeader("Learned, day by day")
        days.forEach { d ->
            Text(
                "${d.date}: ${d.sure} sure flights, ${d.self} answered itself, ${d.person} by you" + if (d.refits > 0) ", score refitted ${d.refits}×" else "",
                style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
            )
        }
    }
}
