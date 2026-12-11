package com.courtcommander.court

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The geometry behind the 3D replay: points along the fitted flight, and a
 * virtual camera that flies around the court to look at the landing. Kept free
 * of Android so the replay can be checked against the call it illustrates.
 *
 * Court coordinates as everywhere: x across from the left doubles sideline,
 * y from the near baseline, z up, all in metres.
 */
object Replay3D {
    /**
     * [n] points along the fitted flight from its first observation to floor
     * contact. The replay starts where the camera first saw the shuttle, not at
     * the racket: the fit says nothing reliable about the part it never saw.
     * Null when the flight never reaches the floor.
     */
    fun flightPath(p0: Vec3, v0: Vec3, vt: Double = Physics.DEFAULT_VT, n: Int = 40): List<Vec3>? {
        require(n >= 2) { "a path needs at least two points" }
        val contact = Physics.floorContact(p0, v0, vt) ?: return null
        val times = DoubleArray(n) { contact.timeS * it / (n - 1) }
        val states = Physics.simulate(p0, v0, times, vt)
        // The last sample is replaced by the interpolated contact so the arc ends exactly on the floor.
        return states.dropLast(1).map { it.position } + contact.position.copy(z = 0.0)
    }

    /** Flattens a path for JSON, rounded to the millimetre. */
    fun encode(path: List<Vec3>): DoubleArray =
        path.flatMap { listOf(it.x, it.y, it.z) }.map { Math.round(it * 1000) / 1000.0 }.toDoubleArray()

    /** The inverse of [encode]; null when the numbers cannot be read as points. */
    fun decode(flat: DoubleArray): List<Vec3>? =
        if (flat.size < 6 || flat.size % 3 != 0) null else List(flat.size / 3) { Vec3(flat[3 * it], flat[3 * it + 1], flat[3 * it + 2]) }

    /** Where the replay camera is at [progress] (0 to 1), for a flight landing at [landing]. */
    /**
     * A rally's fitted shots as paths, in order: each from where it was first seen to the floor. Shots
     * without a fit (no speed) have no path and are left out; the replay says how many.
     */
    fun rallyPaths(shots: List<ShotFacts>, vt: Double = Physics.DEFAULT_VT, n: Int = 40): List<Pair<ShotFacts, List<Vec3>>> =
        shots.mapNotNull { s ->
            val p0 = s.hit ?: return@mapNotNull null
            val v0 = s.velocity ?: return@mapNotNull null
            flightPath(p0, v0, vt, n)?.let { s to it }
        }

    /** A camera looking across the whole court from behind and above the near baseline, for a rally's arcs. */
    fun rallyCamera(sport: Sport = Sport.BADMINTON): OrbitCamera =
        OrbitCamera(Vec3(sport.width / 2, sport.length / 2, 0.8), distance = 17.0, azimuth = 0.35, elevation = 0.62)

    /**
     * A camera framing one shot's [path] from the side, so its arc shows as an arc and not a line
     * straight at the viewer: square to the shot's way across the court, on the near side, close
     * enough that the whole flight fills the picture.
     */
    fun shotCamera(path: List<Vec3>): OrbitCamera {
        val a = path.first()
        val b = path.last()
        val top = path.maxOf { it.z }
        val target = Vec3((a.x + b.x) / 2, (a.y + b.y) / 2, top / 2)
        val dx = b.x - a.x
        val dy = b.y - a.y
        val span = sqrt(dx * dx + dy * dy + top * top)
        // Square to the flight, on the near side: offset (x, y) gives azimuth atan2(x, -y).
        val (ox, oy) = if (dx > 0) -dy to dx else dy to -dx
        val side = kotlin.math.atan2(ox, -oy)
        val az = (side * SIDE_SHARE).coerceIn(-MAX_SHOT_AZIMUTH, MAX_SHOT_AZIMUTH)
        return OrbitCamera(target, distance = (span * 1.25 + 3.0).coerceIn(5.0, 16.0), azimuth = az, elevation = deg(24.0))
    }

    /** Close over [landing], as the call replay ends: steep enough that a centimetre to the line shows. */
    fun landingCamera(landing: Vec3, sport: Sport = Sport.BADMINTON): OrbitCamera {
        val side = if (landing.x < sport.width / 2) -1.0 else 1.0
        return OrbitCamera(landing, distance = 1.4, azimuth = side * deg(70.0), elevation = deg(68.0))
    }

    // A shot straight down the court seen square from the side loses where the court is; part way
    // round from behind keeps both the arc and the court's shape.
    private const val SIDE_SHARE = 0.75
    private val MAX_SHOT_AZIMUTH = 75 * PI / 180

    fun cameraAt(progress: Double, landing: Vec3, sport: Sport = Sport.BADMINTON): OrbitCamera {
        val centre = Vec3(sport.width / 2, sport.length / 2, 0.0)
        // Swing out over the side the shuttle landed on, so the line in question faces the camera.
        val side = if (landing.x < sport.width / 2) -1.0 else 1.0
        val wide = OrbitCamera(centre, distance = 17.0, azimuth = 0.0, elevation = deg(32.0))
        val orbit = OrbitCamera(lerp(centre, landing, 0.5), distance = 11.0, azimuth = side * deg(55.0), elevation = deg(26.0))
        // Close and steep enough that a 1 cm gap to the line is several pixels wide on a phone.
        val close = OrbitCamera(landing, distance = 1.2, azimuth = side * deg(70.0), elevation = deg(70.0))
        val p = progress.coerceIn(0.0, 1.0)
        return when {
            p < ORBIT_END -> wide.towards(orbit, smooth(p / ORBIT_END))
            p < ZOOM_START -> orbit
            else -> orbit.towards(close, smooth((p - ZOOM_START) / (1 - ZOOM_START)))
        }
    }

    /** Fraction of the replay spent flying from the wide view to the orbit while the arc draws. */
    const val ORBIT_END = 0.6
    /** Where the rings have had their moment and the camera dives to the landing. */
    const val ZOOM_START = 0.75

    private fun deg(d: Double) = d * PI / 180
    private fun lerp(a: Vec3, b: Vec3, t: Double) = a + (b - a) * t
    private fun smooth(t: Double) = t * t * (3 - 2 * t)
}

/**
 * A camera looking at [target] from [distance] metres away. [azimuth] 0 stands
 * behind the near baseline; positive swings towards the right sideline.
 * [elevation] is the angle above the floor.
 */
data class OrbitCamera(
    val target: Vec3,
    val distance: Double,
    val azimuth: Double,
    val elevation: Double,
    /** Field of view across the narrower side of the picture, so the court fits in portrait and landscape alike. */
    val fov: Double = 40 * PI / 180,
) {
    val position: Vec3
        get() = target + Vec3(sin(azimuth) * cos(elevation), -cos(azimuth) * cos(elevation), sin(elevation)) * distance

    fun towards(o: OrbitCamera, t: Double) = OrbitCamera(
        target + (o.target - target) * t,
        distance + (o.distance - distance) * t,
        azimuth + (o.azimuth - azimuth) * t,
        elevation + (o.elevation - elevation) * t,
        fov + (o.fov - fov) * t,
    )

    /** Screen position of [p] in a [width] x [height] picture, or null when it is behind the camera. */
    fun project(p: Vec3, width: Double, height: Double): Pair<Double, Double>? {
        val eye = position
        val forward = unit(target - eye)
        val right = unit(forward cross UP)
        val up = right cross forward
        val rel = p - eye
        val depth = rel dot forward
        if (depth < NEAR) return null
        val f = min(width, height) / 2 / tan(fov / 2)
        return Pair(width / 2 + f * (rel dot right) / depth, height / 2 - f * (rel dot up) / depth)
    }

    /** Distance of [p] in front of the camera along its line of sight; negative behind it. */
    fun depth(p: Vec3): Double = (p - position) dot unit(target - position)

    /**
     * The part of the closed polygon [pts] in front of the camera. Close shots put
     * the camera over the court, where whole shapes would vanish if any corner
     * behind it were simply dropped.
     */
    fun clipPolygon(pts: List<Vec3>): List<Vec3> {
        val out = mutableListOf<Vec3>()
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            val da = depth(a) - CLIP
            val db = depth(b) - CLIP
            if (da >= 0) out += a
            if ((da >= 0) != (db >= 0)) out += a + (b - a) * (da / (da - db))
        }
        return out
    }

    /** The part of segment [a]-[b] in front of the camera, or null when none of it is. */
    fun clipSegment(a: Vec3, b: Vec3): Pair<Vec3, Vec3>? {
        val da = depth(a) - CLIP
        val db = depth(b) - CLIP
        return when {
            da >= 0 && db >= 0 -> a to b
            da < 0 && db < 0 -> null
            da >= 0 -> a to a + (b - a) * (da / (da - db))
            else -> b + (a - b) * (db / (db - da)) to b
        }
    }

    private fun unit(v: Vec3): Vec3 = v * (1 / sqrt(v dot v))

    private companion object {
        val UP = Vec3(0.0, 0.0, 1.0)
        const val NEAR = 0.05
        // Clipping stops short of the projection limit, so a cut corner always projects despite rounding.
        const val CLIP = 0.1
    }
}
