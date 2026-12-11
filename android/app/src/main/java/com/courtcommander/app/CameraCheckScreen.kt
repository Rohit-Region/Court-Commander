package com.courtcommander.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.courtcommander.capture.CameraProbe
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.Clip
import com.courtcommander.capture.FrameStats
import com.courtcommander.capture.Tier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Phase { IDLE, CAMERA, PROCESSING, DONE }

/** Where the current mode's test recording is; FINISHED also means the camera is released. */
private enum class TrialPhase { OPENING, SETTLING, RECORDING, FINISHED }

/**
 * The phone check: proves what this phone's camera really delivers by
 * recording a few seconds in each candidate mode, times the call pipeline,
 * and saves the result as the phone's [PhoneProfile]. The shared report
 * goes into the phone table in the repo.
 *
 * [autoStart] runs the check as soon as the screen opens, for a first launch.
 */
@Composable
fun CameraCheckScreen(onShare: (String) -> Unit, autoStart: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reports = remember { CameraProbe.probe(context) }

    var profile by remember { mutableStateOf(PhoneProfile.load(context)) }
    var phase by remember { mutableStateOf(Phase.IDLE) }
    var choices by remember { mutableStateOf(emptyList<Choice>()) }
    var index by remember { mutableStateOf(0) }
    var trialPhase by remember { mutableStateOf(TrialPhase.OPENING) }
    var route by remember { mutableStateOf<CameraRoute?>(null) }
    val trials = remember { mutableStateListOf<Trial>() }
    var speed by remember { mutableStateOf<ProcessingSpeed?>(null) }
    var heat by remember { mutableStateOf<Pair<Double?, HeatLevel>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // The clip processing is timed on: the passing mode's, else the last one recorded.
    var kept by remember { mutableStateOf<Clip?>(null) }

    // Test clips sit with the rallies; never leave one behind when the screen goes away mid-check.
    DisposableEffect(Unit) { onDispose { kept?.let(PhoneCheck::delete) } }

    fun process() {
        phase = Phase.PROCESSING
        scope.launch {
            val clip = kept
            val measured = withContext(Dispatchers.Default) {
                // A clip the decoder cannot read still leaves the detector to time.
                runCatching { PhoneCheck.timeProcessing(clip?.video) }.getOrElse { PhoneCheck.timeProcessing(null) }
            }
            clip?.let(PhoneCheck::delete)
            kept = null
            speed = measured
            val h = PhoneCheck.readHeat(context)
            heat = h
            val p = PhoneCheck.profile(trials, measured, h)
            p.save(context)
            profile = p
            phase = Phase.DONE
        }
    }

    fun finishTrial(stats: FrameStats?, error: String?, clip: Clip?) {
        if (trialPhase == TrialPhase.FINISHED) {
            clip?.let(PhoneCheck::delete)
            return
        }
        trialPhase = TrialPhase.FINISHED
        val trial = Trial(choices[index], route, stats, error)
        trials += trial
        if (clip != null) {
            kept?.let(PhoneCheck::delete)
            kept = clip
        }
        if (trial.passed || index + 1 >= choices.size) return process()
        scope.launch {
            // The last camera closes on its own thread; opening the next one at once can find it still busy.
            delay(600)
            index++
            route = null
            trialPhase = TrialPhase.OPENING
        }
    }

    fun run() {
        trials.clear()
        speed = null
        heat = null
        failure = null
        choices = runCatching { PhoneCheck.candidates(context) }.getOrElse {
            failure = "Could not read the cameras: ${it.message}"
            emptyList()
        }
        index = 0
        route = null
        trialPhase = TrialPhase.OPENING
        if (choices.isEmpty()) process() else phase = Phase.CAMERA
    }

    LaunchedEffect(Unit) { if (autoStart && phase == Phase.IDLE) run() }

    val running = phase == Phase.CAMERA || phase == Phase.PROCESSING
    val live = phase != Phase.IDLE
    val shown = if (live) profile.takeIf { phase == Phase.DONE } else profile
    val best = trials.firstOrNull { it.passed } ?: trials.lastOrNull { it.stats != null }

    // One layout for both orientations, so turning the phone mid-check keeps the camera and the trial running.
    SplitPanes(isPortrait(), Modifier.fillMaxSize().padding(12.dp), secondWidth = 300.dp, firstHeightFraction = 0.64f, first = {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                shown?.summary ?: if (running) "Checking this phone..." else "This phone has not been checked yet.",
                style = MaterialTheme.typography.headlineSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(if (profile == null) "Run phone check" else "Run again", enabled = !running, onClick = { run() }, icon = CourtIcons.PhoneCheck)
                SecondaryButton(
                    "Share report",
                    enabled = !running,
                    onClick = { onShare(PhoneCheck.report(shown, trials.toList(), speed, reports)) },
                    icon = CourtIcons.Share,
                )
            }
            if (phase == Phase.IDLE && profile == null) {
                SupportingText(
                    "Takes about 30 seconds. Point the phone at something with a little movement; " +
                        "it records a few seconds in each camera mode and deletes the clips afterwards.",
                )
            }
            failure?.let { Text(it, color = Palette.Out, style = MaterialTheme.typography.bodyMedium) }

            if (phase == Phase.CAMERA && trialPhase != TrialPhase.FINISHED) {
                val choice = choices[index]
                Text("Trying ${choice.label} (${index + 1} of ${choices.size})", style = MaterialTheme.typography.titleMedium, color = Palette.Accent)
                key(index) {
                    val mine = index
                    val events = remember {
                        object : CameraEvents {
                            fun current() = mine == index && trialPhase != TrialPhase.FINISHED

                            override fun onReady(ready: CameraRoute) {
                                if (current()) route = ready
                            }

                            override fun onState(newState: CamState, text: String) {
                                if (!current()) return
                                when (newState) {
                                    CamState.READY -> if (trialPhase == TrialPhase.OPENING) trialPhase = TrialPhase.SETTLING
                                    CamState.RECORDING -> if (trialPhase == TrialPhase.SETTLING) trialPhase = TrialPhase.RECORDING
                                    CamState.ERROR -> finishTrial(null, text, null)
                                    CamState.OPENING -> Unit
                                }
                            }

                            override fun onSaved(clip: Clip) {
                                if (!current()) return PhoneCheck.delete(clip)
                                val stats = PhoneCheck.analyse(clip)
                                finishTrial(stats, if (stats == null) "frame log too short" else null, clip)
                            }
                        }
                    }
                    CameraPane(choice, events, Modifier.height(180.dp).clip(RowShape)) { recorder ->
                        LaunchedEffect(trialPhase) {
                            when (trialPhase) {
                                TrialPhase.SETTLING -> {
                                    delay(PhoneCheck.SETTLE_MS)
                                    recorder.startRecording()
                                }
                                TrialPhase.RECORDING -> {
                                    delay(PhoneCheck.RECORD_MS)
                                    recorder.stopRecording()
                                }
                                else -> Unit
                            }
                        }
                    }
                    LaunchedEffect(Unit) {
                        delay(PhoneCheck.TRIAL_TIMEOUT_MS)
                        if (mine == index) finishTrial(null, "no clip within ${PhoneCheck.TRIAL_TIMEOUT_MS / 1000} s", null)
                    }
                }
            }
            if (phase == Phase.PROCESSING) Text("Timing the line-call processing...", style = MaterialTheme.typography.titleMedium, color = Palette.Accent)

            Panel(Modifier.fillMaxWidth(), spacing = 8.dp) {
                SectionHeader("Results")
                if (live) {
                    val cameraValue = when {
                        phase == Phase.CAMERA && route == null && trials.isEmpty() -> null
                        best?.route != null -> best.route.toString()
                        route != null -> route.toString()
                        choices.isEmpty() && phase != Phase.CAMERA -> "no slow motion or fixed shutter offered to apps"
                        else -> "no camera route delivered frames"
                    }
                    CheckRow("Camera found", cameraValue, running)
                    CheckRow("Slow motion fps", best?.stats?.let { "${fmt(it.fps, 1)} of ${best.choice.mode.fps} fps (${best.choice.label})" }, phase == Phase.CAMERA)
                    CheckRow("Dropped frames", best?.stats?.let { "${it.dropped} (${fmt(it.dropShare * 100, 2)}%)" }, phase == Phase.CAMERA)
                    CheckRow("Shutter", best?.stats?.let { shutterText(it.exposureNs, it.iso, it.skewNs) }, phase == Phase.CAMERA)
                    CheckRow("Processing speed", shown?.let(::processingText), running)
                    CheckRow("Temperature", heat?.let { tempText(it.first, it.second.text) }, running)
                    trials.forEach { Text(it.line(), style = MaterialTheme.typography.bodySmall.merge(CourtType.number), color = Palette.Muted) }
                } else if (shown != null) {
                    CheckRow("Camera found", shown.route?.toString() ?: "no camera route passed", false)
                    CheckRow("Slow motion fps", shown.measuredFps?.let { f -> "${fmt(f, 1)} fps" + (shown.mode?.let { " (${modeText(it)})" } ?: "") }, false)
                    CheckRow("Dropped frames", shown.droppedFrames?.let { "$it (${fmt((shown.dropShare ?: 0.0) * 100, 2)}%)" }, false)
                    CheckRow("Shutter", shutterText(shown.exposureNs, shown.iso, shown.skewNs), false)
                    CheckRow("Processing speed", processingText(shown), false)
                    CheckRow("Temperature", tempText(shown.batteryTempC, shown.heat), false)
                    SupportingText("Checked ${shown.date}")
                }
            }

        }
    }) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader("Tiers", Modifier.padding(top = 4.dp))
            TIER_TEXT.forEach { (tier, text) -> TierCard(tier.name, text, current = shown?.tier == tier) }
        }
    }
}

/** The tier this phone reached is lit, so the summary above reads against the full scale. */
@Composable
private fun TierCard(name: String, text: String, current: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .panel(raised = current, border = if (current) Palette.Accent else Palette.Hairline, shape = RowShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.headlineMedium, color = if (current) Palette.Accent else Palette.Muted, modifier = Modifier.width(22.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (current) Palette.Chalk else Palette.Muted)
    }
}

/** A null [value] reads as still being measured while the check runs, and as not measured once it has finished. */
@Composable
private fun CheckRow(label: String, value: String?, pending: Boolean) {
    ValueRow(label, value ?: if (pending) "measuring..." else "not measured", valueColor = if (value == null) Palette.Muted else Palette.Chalk)
}

private val TIER_TEXT = listOf(
    Tier.A to "Slow motion at 240 fps: calls on every shot, smash speed.",
    Tier.B to "Slow motion at 120 fps: calls on every shot, speed approximate.",
    Tier.C to "No slow motion, but a fixed shutter at 60 fps or more: calls on slower shots.",
    Tier.D to "Ordinary video only: score, display and replays; calls on slow shots, fast smashes say TOO CLOSE.",
)
