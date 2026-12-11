package com.courtcommander.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import com.courtcommander.court.Body
import com.courtcommander.court.CameraPose
import com.courtcommander.court.CourtArea
import com.courtcommander.court.Pixel
import com.courtcommander.court.PlayerNames
import com.courtcommander.court.Upright
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

/**
 * Finds the people in a picture with their body points, and the rackets: a person detector puts a
 * box round everyone, then the body-pose model reads each box on its own. One pass over the whole
 * picture misses far players, who are only about 100 pixels tall; cut out on their own they are
 * found as well as near ones. Used live on the preview, and on uploaded videos in Analyse.
 */
internal class PoseFinder(context: Context) {
    private val detector = withFallback { d ->
        ObjectDetector.createFromOptions(
            context,
            ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(options("person_detector.tflite", d))
                .setRunningMode(RunningMode.IMAGE)
                // Low enough for rackets; people are held to MIN_PERSON_SCORE below.
                .setScoreThreshold(0.15f)
                // Its own people-only filter aborts the graphics-chip path, so every kind is kept and filtered below.
                .setMaxResults(16)
                .build(),
        )
    }
    private val pose = withFallback { d ->
        PoseLandmarker.createFromOptions(
            context,
            PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(options("pose_lite.task", d))
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(1)
                .setMinPoseDetectionConfidence(0.3f)
                .setMinPosePresenceConfidence(0.3f)
                .build(),
        )
    }

    /**
     * Every person in the picture with their body points, and the middle of every racket, in upright
     * camera pixels ([scale] from the copy).
     */
    /**
     * People the last look found anywhere in the searched picture, before those off the court as drawn
     * were left out. Many here and none named means the drawn court, not the finder, is off.
     */
    @Volatile var lastPeople = 0
        private set

    /**
     * The court as drawn has been found to hide the players: its cut-out or its turn left out people
     * the picture as filmed shows. The whole picture is searched as filmed from then on.
     */
    @Volatile var courtMisleads = false
        private set

    private val check = LookCheck()
    private val sideways = TurnGuess()
    private var checkedFor: CameraPose? = null

    fun find(bmp: Bitmap, scale: Double, cam: CameraPose?): Pair<List<Body>, List<Pixel>> {
        // Analyse reads the same court afresh for every piece; only a court drawn differently starts the check again.
        if (!sameCourt(cam, checkedFor)) {
            check.reset()
            sideways.reset()
            checkedFor = cam
        }
        courtMisleads = check.trusted == false
        // A court drawn wrong would cut away the players and turn them on their sides, so it is used
        // for the search only until the picture as filmed is found to show more people than it does.
        val court = cam?.takeIf { !courtMisleads }
        // With a court saved, only the court and the space round it are searched: less picture to
        // look through, and players fill more of what the detector sees.
        val area = court?.let { CourtArea.box(it, PLAYER_MARGIN_M, PLAYER_HEIGHT_M) }?.let { b ->
            val x0 = (b.x0 / scale).toInt().coerceIn(0, bmp.width - 1)
            val y0 = (b.y0 / scale).toInt().coerceIn(0, bmp.height - 1)
            CourtArea.Box(x0, y0, (b.x1 / scale).toInt().coerceIn(x0 + 1, bmp.width), (b.y1 / scale).toInt().coerceIn(y0 + 1, bmp.height))
        }
        // Both models only know people standing up; a phone on its side with the screen in portrait
        // shows everyone lying down, so the picture is turned upright first and answers turned back.
        // With no court to say where up is, the finder learns it by trying each way.
        val turn = court?.let { Upright.turn(it) } ?: sideways.turn
        val searched = area?.let { Bitmap.createBitmap(bmp, it.x0, it.y0, it.width, it.height) } ?: bmp
        val sw = searched.width
        val sh = searched.height
        val looked = turned(searched, turn)
        val ox = area?.x0?.toFloat() ?: 0f
        val oy = area?.y0?.toFloat() ?: 0f
        val found = detector.detect(BitmapImageBuilder(looked).build()).detections()
        if (looked !== searched) looked.recycle()
        if (searched !== bmp) searched.recycle()
        fun kind(d: com.google.mediapipe.tasks.components.containers.Detection) = d.categories().maxByOrNull { it.score() }
        fun back(x: Float, y: Float): PointF = Upright.back(turn, sw, sh, x.toDouble(), y.toDouble()).let { PointF(it.u.toFloat() + ox, it.v.toFloat() + oy) }
        fun box(d: com.google.mediapipe.tasks.components.containers.Detection): RectF {
            val b = d.boundingBox()
            val a = back(b.left, b.top)
            val c = back(b.right, b.bottom)
            return RectF(minOf(a.x, c.x), minOf(a.y, c.y), maxOf(a.x, c.x), maxOf(a.y, c.y))
        }
        // Searching the court only, a lower bar is safe: a player stooping for a low shot or lunging scores
        // 0.2 to 0.3 and was dropped, while people off the court are cut away by the court check below.
        val bar = if (court != null) MIN_COURT_PERSON_SCORE else MIN_PERSON_SCORE
        val people = distinct(found
            .filter { d -> kind(d)?.let { it.categoryName() == "person" && it.score() >= bar } == true }
            // Where the feet are: the bottom of the box as the upright picture has it.
            .map { d -> Person(box(d), d.boundingBox().let { back(it.centerX(), it.bottom) }, kind(d)!!.score()) })
        // Counted at the usual bar, so the court check compares like with like.
        lastPeople = people.count { it.score >= MIN_PERSON_SCORE }
        if (court == null && sideways.wantTrial()) {
            val counts = TurnGuess.TRIED.associateWith { t ->
                if (t == turn) people.size else {
                    // No court means no cut-out: the search was over the whole copy.
                    val other = turned(bmp, t)
                    detector.detect(BitmapImageBuilder(other).build()).detections()
                        .count { d -> kind(d)?.let { it.categoryName() == "person" && it.score() >= MIN_PERSON_SCORE } == true }
                        .also { if (other !== bmp) other.recycle() }
                }
            }
            sideways.add(counts)?.let { t ->
                SessionLog.event("players_turn", "turn" to t, "people" to TurnGuess.TRIED.joinToString(" ") { "$it:${"%.1f".format(sideways.perLook(it))}" })
            }
        }
        if (cam != null && (area != null || turn != 0) && check.wantWhole()) {
            val whole = detector.detect(BitmapImageBuilder(bmp).build()).detections()
                .count { d -> kind(d)?.let { it.categoryName() == "person" && it.score() >= MIN_PERSON_SCORE } == true }
            check.add(lastPeople, whole)?.let { ok ->
                SessionLog.event("players_court_check", "via_court" to check.viaCourtPerLook(), "as_filmed" to check.wholePerLook(), "court_used" to ok)
            }
        }
        // Body points only for people standing on the court or close to it: a coach or the next pair
        // waiting would never be named, so reading their pose is wasted work.
        // A court that hid the players cannot say who is on it either: the likeliest people are taken.
        val chosen = if (court == null) people.sortedByDescending { it.score }.take(if (cam == null) MAX_PEOPLE else MAX_PLAYERS) else people
            .mapNotNull { p -> runCatching { court.imageToFloor(p.feet.x * scale, p.feet.y * scale) }.getOrNull()?.let { p to it } }
            .filter { (_, f) -> CourtArea.onCourt(f, PlayerNames.OFF_COURT_M) }
            .sortedBy { (_, f) -> kotlin.math.hypot(f.first - COURT_MID_X, f.second - COURT_MID_Y) }
            .take(MAX_PLAYERS)
            .map { it.first }
        // The detector knows tennis rackets; a badminton racket in a hand is found as one at low
        // confidence. Racket boxes away from any wrist (shoes, net-post feet) are discarded later.
        val rackets = found
            .filter { d -> kind(d)?.categoryName() == "tennis racket" }
            .map { val b = box(it); Pixel(b.centerX() * scale, b.centerY() * scale) }
        val bodies = chosen.map { p ->
            val b = p.box
            val side = maxOf(b.width(), b.height()) * PAD
            val x0 = (b.centerX() - side / 2).toInt().coerceIn(0, bmp.width - 1)
            val y0 = (b.centerY() - side / 2).toInt().coerceIn(0, bmp.height - 1)
            val x1 = (b.centerX() + side / 2).toInt().coerceIn(x0 + 1, bmp.width)
            val y1 = (b.centerY() + side / 2).toInt().coerceIn(y0 + 1, bmp.height)
            val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
            val upright = turned(crop, turn)
            val r = pose.detect(BitmapImageBuilder(upright).build())
            val points = r.landmarks().firstOrNull()?.map { m ->
                // Points the model guessed outside its box, or barely saw, are left out rather than drawn wrong.
                val seen = m.visibility().orElse(1f) >= 0.3f
                if (!seen || m.x() !in -0.05f..1.05f || m.y() !in -0.05f..1.05f) null
                else {
                    val q = Upright.back(turn, x1 - x0, y1 - y0, m.x() * upright.width.toDouble(), m.y() * upright.height.toDouble())
                    Pixel((x0 + q.u) * scale, (y0 + q.v) * scale)
                }
            }?.toMutableList() ?: MutableList<Pixel?>(Body.POINTS) { null }
            if (upright !== crop) upright.recycle()
            crop.recycle()
            // The person was found even when the pose model missed them or their feet (feet off the
            // bottom of the picture, a far player too small): the box's foot stands in, so they are
            // still counted and placed on the court, only without the body points a hitter needs.
            if (Body(points).feet() == null) {
                val feet = Pixel(p.feet.x * scale, p.feet.y * scale)
                points[Body.LEFT_ANKLE] = feet
                points[Body.RIGHT_ANKLE] = feet
            }
            Body(points)
        }
        return bodies to rackets
    }

    /** A person the detector boxed, in the copy's pixels, with where their feet meet the floor. */
    private class Person(val box: RectF, val feet: PointF, val score: Float)

    /**
     * One box per person: at a low bar the detector sometimes adds a second, weaker box over part of
     * someone already found, which would be named as a partner standing in the same place.
     */
    private fun distinct(people: List<Person>): List<Person> {
        val kept = ArrayList<Person>()
        for (p in people.sortedByDescending { it.score }) {
            val same = kept.any { k ->
                val w = minOf(p.box.right, k.box.right) - maxOf(p.box.left, k.box.left)
                val h = minOf(p.box.bottom, k.box.bottom) - maxOf(p.box.top, k.box.top)
                // Mostly inside a box already kept.
                w > 0 && h > 0 && w * h > 0.6f * p.box.width() * p.box.height()
            }
            if (!same) kept += p
        }
        return kept
    }

    /** [b] turned clockwise by [degrees]; [b] itself when no turn is needed. */
    private fun turned(b: Bitmap, degrees: Int): Bitmap =
        if (degrees == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { setRotate(degrees.toFloat()) }, false)

    fun close() {
        detector.close()
        pose.close()
    }

    /**
     * Whether the court as drawn helps the search or hides the players. Every [every]th look also
     * searches the whole picture as filmed; after [tries] of those, the court is dropped when the
     * picture as filmed showed clearly more people a look.
     */
    /**
     * Which quarter turn stands people upright when no court says so: every [every]th look also
     * searches the picture turned the other ways, and after [tries] of those the turn that found the
     * most people is kept, if it found clearly more than the one in use.
     */
    internal class TurnGuess(private val every: Int = 8, private val tries: Int = 4) {
        private var looks = 0
        private var checks = 0
        private val found = IntArray(TRIED.size)

        var turn = 0
            private set
        private var decided = false

        fun reset() {
            looks = 0; checks = 0; found.fill(0); turn = 0; decided = false
        }

        fun wantTrial(): Boolean = !decided && looks++ % every == 0

        /** People found each way in one look; returns the turn kept once enough looks have been tried. */
        fun add(people: Map<Int, Int>): Int? {
            TRIED.forEachIndexed { i, t -> found[i] += people[t] ?: 0 }
            if (++checks < tries) return null
            decided = true
            val best = TRIED.indices.maxBy { found[it] }
            if (perLook(TRIED[best]) >= perLook(turn) + MORE_PEOPLE) turn = TRIED[best]
            return turn
        }

        fun perLook(t: Int) = found[TRIED.indexOf(t)].toDouble() / maxOf(1, checks)

        companion object {
            val TRIED = listOf(0, 90, 270)
            const val MORE_PEOPLE = 1.0
        }
    }

    internal class LookCheck(private val every: Int = 10, private val tries: Int = 6) {
        private var looks = 0
        private var checks = 0
        private var viaCourt = 0
        private var whole = 0

        /** Null until decided; then whether the court is used for the search. */
        var trusted: Boolean? = null
            private set

        fun reset() {
            looks = 0; checks = 0; viaCourt = 0; whole = 0
            trusted = null
        }

        /** True when this look should also search the picture as filmed. */
        fun wantWhole(): Boolean = trusted == null && looks++ % every == 0

        /** One look both ways; returns the decision when this look made it. */
        fun add(peopleViaCourt: Int, peopleWhole: Int): Boolean? {
            viaCourt += peopleViaCourt
            whole += peopleWhole
            if (++checks < tries) return null
            return (wholePerLook() < viaCourtPerLook() + MORE_PEOPLE).also { trusted = it }
        }

        fun viaCourtPerLook() = viaCourt.toDouble() / maxOf(1, checks)
        fun wholePerLook() = whole.toDouble() / maxOf(1, checks)

        private companion object {
            // A person a look more as filmed is a player the court hid, not a detector's wobble.
            const val MORE_PEOPLE = 1.0
        }
    }

    internal companion object {
        /** True when [a] and [b] draw the court in the same place, to within a pixel: the same court, however often it was read. */
        fun sameCourt(a: CameraPose?, b: CameraPose?): Boolean {
            if (a === b) return true
            if (a == null || b == null || a.width != b.width || a.height != b.height) return false
            return com.courtcommander.court.Sport.BADMINTON.outline.all { (x, y) ->
                val p = a.project(com.courtcommander.court.Vec3(x, y, 0.0))
                val q = b.project(com.courtcommander.court.Vec3(x, y, 0.0))
                kotlin.math.hypot(p.u - q.u, p.v - q.v) <= 1.0
            }
        }

        const val TAG = "PoseFinder"

        // A box is padded this much round the person, so arms held out stay inside it.
        const val PAD = 1.3f

        // Four players plus a few people beside the court; each one costs a pose pass.
        const val MAX_PEOPLE = 6
        const val MIN_PERSON_SCORE = 0.3f

        // With the search cut to the court: on fixed-stand clips it found 6 to 8% more players per look.
        const val MIN_COURT_PERSON_SCORE = 0.2f

        // Doubles is four; each person past that costs a pose pass for nothing.
        const val MAX_PLAYERS = 4

        // Searched for people: a long lunge past a line, and a raised racket above the head.
        const val PLAYER_MARGIN_M = 2.0
        const val PLAYER_HEIGHT_M = 3.0
        val COURT_MID_X = com.courtcommander.court.Sport.BADMINTON.width / 2
        val COURT_MID_Y = com.courtcommander.court.Sport.BADMINTON.length / 2

        fun options(asset: String, delegate: Delegate): BaseOptions = BaseOptions.builder().setModelAssetPath(asset).setDelegate(delegate).build()

        // Two finders setting up on the graphics chip at once crash the whole app inside MediaPipe
        // (SIGBUS in its GL runner): live tracking and an analysis started in the same second did,
        // every time. One at a time is a few hundred milliseconds' wait at most.
        private val GPU_SETUP = Any()

        // The phone's graphics chip runs the models several times faster than its main cores, where it can.
        fun <T> withFallback(make: (Delegate) -> T): T = synchronized(GPU_SETUP) {
            runCatching { make(Delegate.GPU) }.getOrElse {
                Log.i(TAG, "graphics chip refused a model, using the main cores: ${it.message}")
                make(Delegate.CPU)
            }
        }
    }
}
