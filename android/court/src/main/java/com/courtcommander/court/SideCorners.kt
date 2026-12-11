package com.courtcommander.court

/** Where the second phone stands, as the user picks it; each comes with the lens and frame rate it needs. */
enum class SidePlacement(val label: String, val wideLens: Boolean, val fps: Int) {
    /** Beside the net, a few metres out, the wide lens seeing the whole court: the best angle, at 30 fps. */
    SIDE_WIDE("Beside the net, wide lens", true, 30),
    /** Raised behind the far corner, the main lens at 120 fps: room behind most courts, a shallower angle. */
    FAR_CORNER("Far corner, raised", false, 120),
    /** Beside the net with the main lens at 120 fps, aimed at the far half, where the main phone sees least. */
    SIDE_FAR_HALF("Beside the net, far half", false, 120),
}

/**
 * Numbers a side phone's four court corners as the main phone numbers its own (near left, near right,
 * far right, far left, as seen from behind the main phone's baseline), so both phones mean the same
 * corner and their sightings share one court. The user places the four circles on the corners in any
 * order and says which side of the main phone this phone stands on; the rest follows from where the
 * corners show in this phone's upright picture (u to the right, v down: nearer to this phone is lower).
 */
object SideCorners {
    /**
     * [corners] in any order, in upright picture pixels; [onMainsRight] true when this phone stands to
     * the right of the main phone, looking from the main phone down the court.
     */
    fun toMainOrder(corners: List<Pixel>, placement: SidePlacement, onMainsRight: Boolean): List<Pixel> {
        require(corners.size == 4) { "Need the four corners" }
        return when (placement) {
            SidePlacement.SIDE_WIDE, SidePlacement.SIDE_FAR_HALF -> beside(corners, onMainsRight)
            SidePlacement.FAR_CORNER -> farCorner(corners)
        }
    }

    /**
     * Beside the net: the main phone's end shows at the left of the picture for a phone on its right,
     * and at the right for one on its left. Of each end's two corners, the lower is the nearer sideline.
     */
    private fun beside(corners: List<Pixel>, onRight: Boolean): List<Pixel> {
        val byU = corners.sortedBy { it.u }
        val mainEnd = if (onRight) byU.take(2) else byU.takeLast(2)
        val farEnd = corners - mainEnd.toSet()
        val (mainNear, mainFar) = mainEnd.sortedByDescending { it.v }.let { it[0] to it[1] }
        val (farNear, farFar) = farEnd.sortedByDescending { it.v }.let { it[0] to it[1] }
        // On the main phone's right, the nearer sideline is its right one.
        return if (onRight) listOf(mainFar, mainNear, farNear, farFar) else listOf(mainNear, mainFar, farFar, farNear)
    }

    /**
     * Behind the far corner: the main phone's end is the far end, at the top of the picture. Facing back
     * towards the main phone, its left sideline is on this phone's right, whichever corner it stands at.
     */
    private fun farCorner(corners: List<Pixel>): List<Pixel> {
        val byV = corners.sortedBy { it.v }
        val mainEnd = byV.take(2).sortedBy { it.u }
        val farEnd = byV.takeLast(2).sortedBy { it.u }
        return listOf(mainEnd[1], mainEnd[0], farEnd[0], farEnd[1])
    }
}
