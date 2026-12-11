package com.courtcommander.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.courtcommander.court.ColourLimits
import com.courtcommander.court.FlightModel
import com.courtcommander.court.HallPrint
import com.courtcommander.court.HallTuning
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What this phone has learned, hall by hall, kept between sessions. Each hall is recognised by its
 * empty-court picture ([HallPrint]), so nobody has to say where they are playing, and lights learned
 * in one hall never spoil another. For each hall:
 * - the shuttle's colour under its lights, from flights the score was sure of ([HallTuning]);
 * - answers to "was that the shuttle?" for paths the score was unsure of: given by the phone itself
 *   when independent checks agree ([com.courtcommander.court.SelfAnswer]), or by a person;
 * - the flight score refitted from those answers ([FlightModel.refit]), kept only when it gets a
 *   person's answers (or, before there are enough, all answers) right more often.
 * Paths the phone could not answer itself wait, with a picture, for a person to look at.
 */
object HallLearning {
    /** One path waiting for a person's answer, from hall [hall]. */
    class Item(val id: String, val hall: String, val features: DoubleArray, val score: Double, val image: File, val lowRate: Boolean = false, val rule: Boolean? = null)

    private class Hall(val id: String, val print: DoubleArray, var tuning: HallTuning, var model: FlightModel, var lowRate: FlightModel?)

    private lateinit var dir: File
    private val lock = Any()
    @Volatile private var current: Hall? = null

    /** Paths waiting for a person, and how much the hall in use has learned; for the screens. */
    var waiting by mutableStateOf(0)
        private set
    var answered by mutableStateOf(0)
        private set
    var selfAnswered by mutableStateOf(0)
        private set
    var refitted by mutableStateOf(false)
        private set
    var halls by mutableStateOf(0)
        private set

    fun init(context: Context) {
        if (::dir.isInitialized) return
        dir = File(context.filesDir, "learning").apply { mkdirs() }
        File(dir, "review").mkdirs()
        File(dir, "halls").mkdirs()
        halls = hallDirs().size
        waiting = pendingLocked().size
        // Beside the clips, where a laptop can read it: what each hall has learned and whether it helped.
        context.getExternalFilesDir(null)?.let { ext -> runCatching { File(ext, "learning_summary.txt").writeText(summary()) } }
    }

    /**
     * Per hall: a person's answers and the phone's own, yes and no, and how many of the person's answers
     * the fitted score, the hall's refit and a fresh refit each get right.
     */
    fun summary(): String = synchronized(lock) {
        val out = StringBuilder()
        for (d in hallDirs()) {
            val a = runCatching { JSONArray(File(d, LABELS).readText()) }.getOrDefault(JSONArray())
            val all = (0 until a.length()).map { a.getJSONObject(it) }
            fun xs(o: JSONObject) = o.getJSONArray("features").let { f -> DoubleArray(f.length()) { f.getDouble(it) } }
            val people = all.filter { !it.optBoolean("self") }.map { xs(it) to it.getBoolean("shuttle") }
            val selfs = all.filter { it.optBoolean("self") }.map { xs(it) to it.getBoolean("shuttle") }
            val model = runCatching { readModel(File(d, MODEL).readText()) }.getOrNull()
            fun right(m: FlightModel) = people.count { (x, y) -> (m.score(x) >= FlightModel.THRESHOLD) == y }
            val fresh = FlightModel.train(people + selfs, FlightModel.BASE)
            out.append("hall ${d.name}: person yes ${people.count { it.second }} no ${people.count { !it.second }}, phone yes ${selfs.count { it.second }} no ${selfs.count { !it.second }}; ")
            out.append("person answers right: base ${right(FlightModel.BASE)}, hall refit ${model?.let { right(it) } ?: "none"}, fresh refit ${right(fresh)} of ${people.size}\n")
        }
        out.toString()
    }

    /**
     * Picks the hall from its empty-court picture: one already known when it looks alike enough, a
     * new one otherwise. Everything learned from here on goes to that hall.
     */
    fun useHall(print: DoubleArray) {
        if (!::dir.isInitialized) return
        synchronized(lock) {
            if (current?.let { HallPrint.likeness(it.print, print) >= HallPrint.SAME_HALL } == true) return
            val known = hallDirs().mapNotNull { d -> readPrint(d)?.let { d to HallPrint.likeness(it, print) } }
                .filter { it.second >= HallPrint.SAME_HALL }.maxByOrNull { it.second }?.first
            val d = known ?: File(dir, "halls/" + System.currentTimeMillis()).apply {
                mkdirs()
                File(this, PRINT).writeText(print.joinToString(","))
            }
            current = load(d)
            // Answers given before the refit rules allowed a refit (or before a new base score) count now,
            // not only from the next answer on.
            current?.takeIf { it.model == FlightModel.BASE }?.let { h ->
                val a = runCatching { JSONArray(File(d, LABELS).readText()) }.getOrDefault(JSONArray())
                refitFrom(h.id, (0 until a.length()).map { a.getJSONObject(it) })
            }
            halls = hallDirs().size
            refreshCounts()
            // What this hall has learned, at the moment it starts to be used: to see later whether answers changed anything.
            SessionLog.event("hall_in_use", "hall" to d.name, "new" to (known == null), "answered" to answered, "self_answered" to selfAnswered, "refitted" to refitted, "low_rate_model" to (current?.lowRate != null))
        }
    }

    fun limits(): ColourLimits = current?.tuning?.limits() ?: ColourLimits.DEFAULT

    val model: FlightModel get() = current?.model ?: FlightModel.BASE

    /** For normal-speed videos: a model learned from answers, once it beats the plain rules; null keeps the rules. */
    val lowRateModel: FlightModel? get() = current?.lowRate

    /** The hall's sure shuttles' colour band, for the colour check; null until learned. */
    fun colourBand() = current?.tuning?.band()

    fun flightsLearned(): Int = current?.tuning?.flights ?: 0

    /** Learns the hall's shuttle colour from the sightings of flights the score was sure of. */
    fun learnSure(flights: List<List<Triple<Double, Double, Double>>>) {
        val h = current ?: return
        if (flights.isEmpty()) return
        synchronized(lock) {
            flights.forEach(h.tuning::learn)
            File(hallDir(h.id), TUNING).writeText(h.tuning.toText())
            logDay("sure", flights.size)
        }
    }

    /** An answer the phone gave itself, from checks that agreed; learned from like a person's, judged less. */
    fun selfAnswer(features: DoubleArray, shuttle: Boolean, lowRate: Boolean = false, rule: Boolean? = null) {
        val h = current ?: return
        synchronized(lock) {
            if (lowRate) addLowRateLabel(h.id, features, shuttle, rule ?: false, self = true) else addLabel(h.id, features, shuttle, self = true)
            logDay("self", 1)
        }
    }

    /** Keeps one path the phone could not answer, with a picture, for a person. */
    fun addUnsure(features: DoubleArray, score: Double, picture: Bitmap, lowRate: Boolean = false, rule: Boolean? = null) {
        val h = current ?: return
        synchronized(lock) {
            val id = System.currentTimeMillis().toString() + "-" + (0..9999).random()
            val review = File(dir, "review")
            File(review, "$id.jpg").outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            File(review, "$id.json").writeText(
                JSONObject().put("hall", h.id).put("features", JSONArray(features.toList())).put("score", score)
                    .put("lowRate", lowRate).apply { rule?.let { put("rule", it) } }.toString(),
            )
            // The newest few dozen: older ones were from a session long past, and nobody will answer them.
            pendingLocked().drop(MAX_WAITING).forEach { drop(it) }
            waiting = pendingLocked().size
        }
    }

    /** Paths waiting for a person, newest first. */
    fun pending(): List<Item> = if (!::dir.isInitialized) emptyList() else synchronized(lock) { pendingLocked() }

    /** A person's answer (null to skip); it goes to the hall the path was filmed in. */
    fun answer(item: Item, shuttle: Boolean?) = synchronized(lock) {
        if (shuttle != null && hallDir(item.hall).isDirectory) {
            if (item.lowRate) addLowRateLabel(item.hall, item.features, shuttle, item.rule ?: false, self = false)
            else addLabel(item.hall, item.features, shuttle, self = false)
            logDay("person", 1)
        }
        drop(item)
        waiting = pendingLocked().size
    }

    /** Starts again everywhere: every hall's colours, answers and refitted score are forgotten. */
    fun forget() = synchronized(lock) {
        dir.listFiles()?.forEach { it.deleteRecursively() }
        File(dir, "review").mkdirs()
        File(dir, "halls").mkdirs()
        current = current?.let { Hall(it.id, it.print, HallTuning(), FlightModel.BASE, null) }
        current?.let { h -> hallDir(h.id).mkdirs(); File(hallDir(h.id), PRINT).writeText(h.print.joinToString(",")) }
        halls = hallDirs().size
        waiting = 0
        refreshCounts()
    }

    private fun addLabel(hall: String, features: DoubleArray, shuttle: Boolean, self: Boolean) {
        val f = File(hallDir(hall), LABELS)
        val all = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
        all.put(JSONObject().put("features", JSONArray(features.toList())).put("shuttle", shuttle).put("self", self))
        // The newest self-answers only: many easy cases must not drown a person's few hard ones.
        val kept = (0 until all.length()).map { all.getJSONObject(it) }
        val selfs = kept.filter { it.optBoolean("self") }
        val trimmed = kept.filter { !it.optBoolean("self") } + selfs.takeLast(MAX_SELF)
        f.writeText(JSONArray(trimmed).toString())
        val refit = refitFrom(hall, trimmed)
        if (!self) SessionLog.event(
            "hall_answer", "hall" to hall, "shuttle" to shuttle, "people_yes" to trimmed.count { !it.optBoolean("self") && it.getBoolean("shuttle") },
            "people_no" to trimmed.count { !it.optBoolean("self") && !it.getBoolean("shuttle") }, "labels" to trimmed.size, "refit_kept" to (refit != null),
        )
        if (current?.id == hall) refreshCounts()
    }

    /** Refits [hall]'s flight score from its stored answers [rows]; saves and uses it when kept. */
    private fun refitFrom(hall: String, rows: List<JSONObject>): FlightModel? {
        fun pair(o: JSONObject) = o.getJSONArray("features").let { a -> DoubleArray(a.length()) { a.getDouble(it) } } to o.getBoolean("shuttle")
        val labels = rows.map(::pair)
        val people = rows.filter { !it.optBoolean("self") }.map(::pair)
        // Judged on a person's answers once there are a few of each kind; before that on all of them.
        val judge = if (people.count { it.second } >= MIN_JUDGE && people.count { !it.second } >= FlightModel.MIN_NOT) people else labels
        val refit = FlightModel.refit(labels, FlightModel.BASE, judge) ?: return null
        File(hallDir(hall), MODEL).writeText(writeModel(refit))
        if (current?.id == hall) current?.model = refit
        logDay("refits", 1)
        return refit
    }

    /**
     * An answer about a normal-speed video's path. The low-rate model is learned from these alone,
     * from no opinion, and used only while it gets the answers (a person's, once there are a few of
     * each) right more often than the plain rules did; otherwise the rules stay.
     */
    private fun addLowRateLabel(hall: String, features: DoubleArray, shuttle: Boolean, rule: Boolean, self: Boolean) {
        val f = File(hallDir(hall), LOW_LABELS)
        val all = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
        all.put(JSONObject().put("features", JSONArray(features.toList())).put("shuttle", shuttle).put("rule", rule).put("self", self))
        val kept = (0 until all.length()).map { all.getJSONObject(it) }
        val trimmed = kept.filter { !it.optBoolean("self") } + kept.filter { it.optBoolean("self") }.takeLast(MAX_SELF)
        f.writeText(JSONArray(trimmed).toString())
        class L(val x: DoubleArray, val shuttle: Boolean, val rule: Boolean, val self: Boolean)
        val ls = trimmed.map { o -> L(o.getJSONArray("features").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }, o.getBoolean("shuttle"), o.optBoolean("rule"), o.optBoolean("self")) }
        if (ls.count { it.shuttle } < FlightModel.MIN_EACH || ls.count { !it.shuttle } < FlightModel.MIN_EACH) return
        val people = ls.filter { !it.self }
        val judge = if (people.count { it.shuttle } >= MIN_JUDGE && people.count { !it.shuttle } >= MIN_JUDGE) people else ls
        val m = FlightModel.train(ls.map { it.x to it.shuttle }, FlightModel.NONE)
        val modelRight = judge.count { (m.score(it.x) >= FlightModel.LOW_RATE_THRESHOLD) == it.shuttle }
        val ruleRight = judge.count { it.rule == it.shuttle }
        val keep = modelRight > ruleRight
        val mf = File(hallDir(hall), LOW_MODEL)
        if (keep) mf.writeText(writeModel(m)) else mf.delete()
        if (current?.id == hall) current?.lowRate = if (keep) m else null
        if (keep) logDay("refits", 1)
    }

    /** One day's learning: sure flights seen, answers the phone gave, answers a person gave, refits kept. */
    class Day(val date: String, val sure: Int, val self: Int, val person: Int, val refits: Int)

    /** The last [n] days that learned anything, newest first. */
    fun recentDays(n: Int = 7): List<Day> = if (!::dir.isInitialized) emptyList() else synchronized(lock) {
        val o = runCatching { JSONObject(File(dir, DAYS).readText()) }.getOrDefault(JSONObject())
        o.keys().asSequence().sortedDescending().take(n).map { d ->
            val v = o.getJSONObject(d)
            Day(d, v.optInt("sure"), v.optInt("self"), v.optInt("person"), v.optInt("refits"))
        }.toList()
    }

    private fun logDay(what: String, n: Int) {
        if (n <= 0) return
        val f = File(dir, DAYS)
        val o = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
        val v = o.optJSONObject(day) ?: JSONObject()
        v.put(what, v.optInt(what) + n)
        o.put(day, v)
        f.writeText(o.toString())
    }

    private fun refreshCounts() {
        val h = current
        if (h == null) {
            answered = 0; selfAnswered = 0; refitted = false
            return
        }
        val a = runCatching { JSONArray(File(hallDir(h.id), LABELS).readText()) }.getOrDefault(JSONArray())
        val selfs = (0 until a.length()).count { a.getJSONObject(it).optBoolean("self") }
        answered = a.length() - selfs
        selfAnswered = selfs
        refitted = h.model != FlightModel.BASE
    }

    private fun load(d: File) = Hall(
        d.name,
        readPrint(d) ?: DoubleArray(HallPrint.COLS * HallPrint.ROWS),
        runCatching { HallTuning.fromText(File(d, TUNING).readText()) }.getOrDefault(HallTuning()),
        // A refit of an older base score is dropped: its answers stay, and the next refit starts from this base.
        runCatching { readModel(File(d, MODEL).readText(), FlightModel.BASE_VERSION) }.getOrDefault(FlightModel.BASE),
        runCatching { readModel(File(d, LOW_MODEL).readText()) }.getOrNull(),
    )

    private fun hallDirs() = File(dir, "halls").listFiles { f -> f.isDirectory }.orEmpty().toList()
    private fun hallDir(id: String) = File(dir, "halls/$id")
    private fun readPrint(d: File) = runCatching { File(d, PRINT).readText().split(',').map { it.toDouble() }.toDoubleArray() }.getOrNull()

    private fun pendingLocked(): List<Item> =
        File(dir, "review").listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedByDescending { it.name }.mapNotNull { f ->
            runCatching {
                val o = JSONObject(f.readText())
                val a = o.getJSONArray("features")
                Item(
                    f.nameWithoutExtension, o.optString("hall"), DoubleArray(a.length()) { a.getDouble(it) }, o.optDouble("score"),
                    File(f.parentFile, f.nameWithoutExtension + ".jpg"), o.optBoolean("lowRate"), if (o.has("rule")) o.getBoolean("rule") else null,
                )
            }.getOrNull()
        }

    private fun drop(item: Item) {
        File(dir, "review/${item.id}.json").delete()
        item.image.delete()
    }

    private fun writeModel(m: FlightModel) = JSONObject().put("weights", JSONArray(m.weights.toList())).put("bias", m.bias).put("base", FlightModel.BASE_VERSION).toString()

    /** [base]: the base score version the model must have been fitted from; null accepts any (the low-rate model is learned from answers alone). */
    private fun readModel(text: String, base: Int? = null): FlightModel {
        val o = JSONObject(text)
        if (base != null) require(o.optInt("base", 1) == base) { "refit of an older base score" }
        val w = o.getJSONArray("weights")
        return FlightModel(DoubleArray(w.length()) { w.getDouble(it) }, o.getDouble("bias"))
    }

    private const val PRINT = "print.txt"
    private const val TUNING = "tuning.txt"
    private const val MODEL = "model.json"
    private const val LABELS = "labels.json"
    private const val LOW_LABELS = "labels-lowrate.json"
    private const val LOW_MODEL = "model-lowrate.json"
    private const val DAYS = "days.json"
    private const val MAX_WAITING = 40
    private const val MAX_SELF = 300
    private const val MIN_JUDGE = 3
}
