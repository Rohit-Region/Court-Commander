package com.courtcommander.app

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Movement
import com.courtcommander.court.PlayerMoves
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.ShotKind
import com.courtcommander.court.Sport
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Who P1 to P4 are, kept between sessions so a name follows its player's stats: P1 is always the
 * near team's left player when play starts, so the same friends standing the same way get the same
 * names. Blank means just the label.
 */
internal object PlayerProfiles {
    private fun prefs(context: Context) = context.getSharedPreferences("players", Context.MODE_PRIVATE)
    val LABELS = listOf("P1", "P2", "P3", "P4")

    fun name(context: Context, label: String): String? = prefs(context).getString(label, null)?.takeIf { it.isNotBlank() }

    fun set(context: Context, label: String, name: String) = prefs(context).edit().putString(label, name.trim()).apply()

    /** "Rohit (P1)", or "P1" with no name given. */
    fun shown(context: Context, label: String): String = name(context, label)?.let { "$it ($label)" } ?: label
}

/** Everything one day's report is drawn from. */
internal class ReportInput(val date: LocalDate, val calls: List<RallyCall>, val stories: List<RallyStory>, val moves: List<PlayerMoves>)

/** The day's movement: every session saved that day, each worked out on its own, then added up per player. */
internal fun dayMoves(context: Context, date: LocalDate): List<PlayerMoves> {
    val sessions = MovementLog.sessions(context).filter { f ->
        MovementLog.startOf(f)?.toInstant()?.atZone(ZoneId.systemDefault())?.toLocalDate() == date
    }
    val each = sessions.flatMap { Movement.of(MovementLog.read(it)) }
    return each.groupBy { it.label }.map { (label, ms) ->
        if (ms.size == 1) return@map ms.single()
        val heat = Array(ms.first().heat.size) { r -> IntArray(ms.first().heat[r].size) { c -> ms.sumOf { it.heat[r][c] } } }
        val weights = ms.map { m -> m.heat.sumOf { it.sum() }.toDouble().coerceAtLeast(1.0) }
        fun share(f: (PlayerMoves) -> Double) = ms.indices.sumOf { f(ms[it]) * weights[it] } / weights.sum()
        PlayerMoves(
            label, ms.first().teamA, ms.sumOf { it.rallyMetres }, ms.sumOf { it.totalMetres },
            // Rally numbers start again each session; kept apart so none is counted twice.
            ms.flatMapIndexed { k, m -> m.perRally.map { (r, v) -> (k * 10_000 + r) to v } }.toMap(),
            com.courtcommander.court.Zones(share { it.zones.front }, share { it.zones.middle }, share { it.zones.back }),
            heat,
        )
    }.sortedBy { it.label }
}

/**
 * The day as one page for the group chat: score of the calls, the longest rally, the fastest shots,
 * each player's distance and where they played, and every shot's landing on the court. Names given
 * here stick to P1 to P4 from then on.
 */
@Composable
internal fun MatchReportScreen(input: ReportInput, onBack: () -> Unit) {
    val context = LocalContext.current
    var names by remember { mutableStateOf(PlayerProfiles.LABELS.associateWith { PlayerProfiles.name(context, it).orEmpty() }) }
    fun who(label: String?) = label?.let { l -> names[l]?.takeIf { it.isNotBlank() }?.let { "$it ($l)" } ?: l } ?: "?"
    val shots = input.stories.flatMap { it.shots }
    val rallies = input.stories.count { it.startsRally }
    val longest = input.stories.maxOfOrNull { it.shots.size } ?: 0
    var chartFor by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("MATCH REPORT", style = CourtType.eyebrow, color = Palette.Accent)
        Text(input.date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM")), style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("IN", "OUT", "TOO CLOSE").forEach { l -> CallPill(l, count = input.calls.count { it.label == l }) }
        }
        Text(
            listOfNotNull(
                "$rallies rallies",
                "${shots.size} shots followed",
                "longest rally $longest shots".takeIf { longest > 0 },
            ).joinToString(" · "),
            style = CourtType.number, color = Palette.Chalk, fontSize = 16.sp,
        )

        val fastest = shots.filter { it.speedKmh != null }.sortedByDescending { it.speedKmh }.take(5)
        if (fastest.isNotEmpty()) {
            SectionHeader("Fastest shots")
            fastest.forEachIndexed { i, s ->
                Text(
                    "${i + 1}. " + listOfNotNull(
                        "%.0f km/h".format(s.speedKmh),
                        s.kind?.label,
                        s.hitter?.let { who(it) },
                    ).joinToString(" · "),
                    style = CourtType.number, color = if (i == 0) Palette.Accent else Palette.Chalk, fontSize = 16.sp,
                )
            }
        }

        if (input.moves.isNotEmpty() || shots.any { it.hitter != null }) {
            SectionHeader("Players")
            PlayerProfiles.LABELS.forEach { label ->
                val m = input.moves.firstOrNull { it.label == label }
                val own = shots.filter { it.hitter == label }
                if (m == null && own.isEmpty()) return@forEach
                Column(Modifier.fillMaxWidth().panel(raised = true, shape = RowShape).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(who(label), style = CourtType.number, color = if (m?.teamA ?: (label == "P1" || label == "P2")) MAP_TEAM_A else MAP_TEAM_B, fontSize = 18.sp)
                    Text(
                        listOfNotNull(
                            m?.let { "%.0f m in rallies".format(it.rallyMetres) },
                            m?.metresPerRally?.let { "%.1f m a rally".format(it) },
                            own.size.takeIf { it > 0 }?.let { "$it shots" },
                            own.mapNotNull { it.speedKmh }.maxOrNull()?.let { "fastest %.0f km/h".format(it) },
                        ).joinToString(" · "),
                        style = CourtType.number, color = Palette.Chalk, fontSize = 15.sp,
                    )
                    m?.zones?.let { z ->
                        Text("Front %d%% · middle %d%% · back %d%%".format((z.front * 100).toInt(), (z.middle * 100).toInt(), (z.back * 100).toInt()), color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    val kinds = own.mapNotNull { it.kind }.groupingBy { it }.eachCount()
                    if (kinds.isNotEmpty()) {
                        Text(ShotKind.entries.filter { it in kinds }.joinToString(" · ") { "${kinds.getValue(it)} ${it.label.lowercase()}" }, color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        val landed = shots.filter { it.landing != null }
        if (landed.isNotEmpty()) {
            SectionHeader("Where the shots landed")
            val hitters = landed.mapNotNull { it.hitter }.distinct().sorted()
            if (hitters.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("Everyone", selected = chartFor == null, onClick = { chartFor = null })
                    hitters.forEach { h -> ChoiceChip(who(h), selected = chartFor == h, onClick = { chartFor = h }) }
                }
            }
            ShotChart(landed.filter { chartFor == null || it.hitter == chartFor }, Modifier.height(320.dp))
        }

        SectionHeader("Player names")
        SupportingText("Names stay with P1 to P4 for the next sessions. P1 and P2 are the team that started at the near end.")
        PlayerProfiles.LABELS.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { label ->
                    OutlinedTextField(
                        names[label].orEmpty(),
                        { v -> names = names + (label to v); PlayerProfiles.set(context, label, v) },
                        label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        SupportingText("To share it, take a screenshot of this page.")
        SecondaryButton("Back", onClick = onBack)
    }
}

/**
 * Every shot's landing on the court from above, in its hitter's team colour (cyan near team, amber far
 * team, grey not known), smashes drawn larger: where play went, and where each player sends it.
 */
@Composable
private fun ShotChart(shots: List<ShotFacts>, modifier: Modifier) {
    val sport = Sport.BADMINTON
    val margin = 1.0
    Canvas(modifier.aspectRatio(((sport.width + 2 * margin) / (sport.length + 2 * margin)).toFloat()).semantics { contentDescription = "Where the shots landed" }) {
        drawRect(Palette.Ground)
        val at = topDownCourt(margin)
        for (s in shots) {
            val (x, y) = s.landing ?: continue
            val near = s.hitter?.let { it == "P1" || it == "P2" }
            val colour = when (near) {
                true -> MAP_TEAM_A
                false -> MAP_TEAM_B
                null -> Palette.Muted
            }
            drawCircle(colour.copy(alpha = 0.8f), (if (s.kind == ShotKind.SMASH) 6f else 4f) * density, at(x, y))
        }
    }
}

/** The day's stories, from every clip filmed or analysed that day. */
internal fun dayStories(videos: List<File>): List<RallyStory> = videos.flatMap { StoryFile.read(storyFileOf(it)) }
