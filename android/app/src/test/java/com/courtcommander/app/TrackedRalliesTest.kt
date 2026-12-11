package com.courtcommander.app

import com.courtcommander.court.EndSeen
import com.courtcommander.court.RallyEnd
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import com.courtcommander.court.ShuttleTrack
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TrackedRalliesTest {
    /** A shot in a piece that starts [pieceStartS] into the video. */
    private fun shot(video: String, first: Int, last: Int, pieceStartS: Double = 0.0) = VideoImport.Shot(
        File(video), 30.0, 1920, 1080, 0,
        ShuttleTrack(intArrayOf(first, last), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), 30.0), pieceStartS + first / 30.0,
    )

    @Test
    fun shotsCloseTogetherInOnePieceAreOneRally() {
        val shots = listOf(
            shot("p1.mp4", 0, 20), shot("p1.mp4", 35, 60), // 0.5 s apart: hit back
            shot("p1.mp4", 120, 140), // 2 s later: a clear lost above the picture, the rally goes on
            shot("p1.mp4", 400, 420), shot("p1.mp4", 440, 470), // 8.7 s later: the next serve and its return
            shot("p2.mp4", 150, 160, pieceStartS = 20.0), shot("p2.mp4", 180, 200, pieceStartS = 20.0), // the rally after, in the next piece
        )
        assertEquals(listOf(3, 2, 2), trackedRallies(shots).map { it.size })
    }

    @Test
    fun aRallyTheCutFellInIsOneRally() {
        val shots = listOf(
            shot("p1.mp4", 200, 230), // ends at 7.67 s
            shot("p2.mp4", 5, 40, pieceStartS = 8.0), // hit back at 8.17 s, in the next piece
            shot("p3.mp4", 200, 230, pieceStartS = 16.0), shot("p3.mp4", 240, 260, pieceStartS = 16.0), // the next rally, well after
        )
        assertEquals(listOf(2, 2), trackedRallies(shots).map { it.size })
    }

    @Test
    fun theShuttlePickedUpAndPassedBackIsNotARally() {
        val shots = listOf(
            shot("p1.mp4", 0, 20), shot("p1.mp4", 35, 60), // a rally, ending at 2 s
            shot("p1.mp4", 160, 170), shot("p1.mp4", 190, 200), // over 3 s on: knocked about in the pause
            shot("p1.mp4", 330, 350), // 9 s on, alone: passed back to the server
            shot("p1.mp4", 600, 620), shot("p1.mp4", 640, 660), // the serve and its return
        )
        val rallies = trackedRallies(shots)
        assertEquals(listOf(2, 2), rallies.map { it.size })
        assertEquals(600, rallies[1].first().track.frames.first())
    }

    @Test
    fun aJoinedRallyTellsEveryShotAndEndsAsItsLastPiece() {
        fun facts(start: Int) = ShotFacts(start, start + 20, 100.0, 10.0, 3.0, 1.0, null, null)
        val a = RallyStory(listOf(facts(200)), RallyEnd.UNSEEN, EndSeen.UNSEEN, null)
        val b = RallyStory(listOf(facts(5), facts(30)), RallyEnd.IN, EndSeen.SEEN, null, startsRally = false)
        val rally = listOf(shot("p1.mp4", 200, 230), shot("p2.mp4", 5, 40, 8.0))
        val stories = mapOf(storyKey(File("p1.mp4"), 200) to a, storyKey(File("p2.mp4"), 5) to b)
        val joined = storyOf(rally, stories)!!
        assertEquals(3, joined.shots.size)
        assertEquals(RallyEnd.IN, joined.end)
        assertEquals(true, joined.startsRally)
    }

    @Test
    fun theShotPlayingIsTheLastOneStartedInItsPiece() {
        fun facts(start: Int) = ShotFacts(start, start + 20, 100.0, 10.0, 3.0, 1.0, null, null)
        val a = RallyStory(listOf(facts(200)), RallyEnd.UNSEEN, EndSeen.UNSEEN, null)
        val b = RallyStory(listOf(facts(-5), facts(30)), RallyEnd.IN, EndSeen.SEEN, null, startsRally = false)
        val rally = listOf(shot("p1.mp4", 200, 230), shot("p2.mp4", -5, 40, 8.0))
        val shots = rallyShots(rally, mapOf(storyKey(File("p1.mp4"), 200) to a, storyKey(File("p2.mp4"), -5) to b))
        assertEquals(listOf(0, 1, 1), shots.map { it.first })
        assertEquals(null, shotAt(shots, ReplayAt(0, 100)))
        assertEquals(0, shotAt(shots, ReplayAt(0, 210)))
        // The next piece's first shot began in the piece before, so it is playing from that piece's start.
        assertEquals(1, shotAt(shots, ReplayAt(1, 0)))
        assertEquals(2, shotAt(shots, ReplayAt(1, 31)))
    }

    @Test
    fun aRallys3DEndsOnItsCallAsALineCallDoes() {
        fun st(end: RallyEnd, call: com.courtcommander.court.Call?, seen: EndSeen = EndSeen.SEEN) = RallyStory(emptyList(), end, seen, call)
        val out = com.courtcommander.court.Call(com.courtcommander.court.Verdict.OUT, -0.124, 0.02)
        assertEquals("OUT" to "12.4 CM OUTSIDE", rallyStamp(st(RallyEnd.OUT, out)))
        assertEquals("NET" to "INTO THE NET", rallyStamp(st(RallyEnd.NET, null, EndSeen.NET)))
        assertEquals("IN" to "3.0 CM INSIDE · PREDICTED", rallyStamp(st(RallyEnd.IN, com.courtcommander.court.Call(com.courtcommander.court.Verdict.IN, 0.03, 0.01), EndSeen.PREDICTED)))
        assertEquals(null, rallyStamp(st(RallyEnd.UNSEEN, null, EndSeen.UNSEEN)))
    }

    @Test
    fun theCourtMapShowsThePlayersAsTheShotBeganAndWhereShotsCameDown() {
        val p = listOf(com.courtcommander.court.PlacedPlayer("P1", true, 2.0, 3.0), com.courtcommander.court.PlacedPlayer("P3", false, 4.0, 10.0))
        fun facts(start: Int, land: Pair<Double, Double>?) = ShotFacts(start, start + 20, 100.0, 10.0, 3.0, 1.0, null, land, players = p)
        val shots = listOf(0 to facts(0, 1.0 to 11.0), 0 to facts(30, null), 0 to facts(60, 3.0 to 0.2))
        val story = RallyStory(shots.map { it.second }, RallyEnd.OUT, EndSeen.SEEN, null, landing = 3.0 to -0.05)
        val first = courtMapAt(shots, 0, story)!!
        assertEquals(listOf("P1", "P3"), first.players.map { it.label })
        assertEquals(listOf(MapLanding.SHOT), first.landings.map { it.label })
        // The last shot adds the rally's call.
        assertEquals(listOf(MapLanding.SHOT, MapLanding.SHOT, "OUT"), courtMapAt(shots, 2, story)!!.landings.map { it.label })
    }

    @Test
    fun playersPerShotSurviveTheStoryFile() {
        val f = File.createTempFile("story", ".json")
        val p = listOf(com.courtcommander.court.PlacedPlayer("P2", true, 4.25, 1.5))
        StoryFile.write(f, listOf(RallyStory(listOf(ShotFacts(5, 25, 120.0, 8.0, 3.0, 0.5, null, null, players = p)), RallyEnd.IN, EndSeen.SEEN, null)))
        assertEquals(p, StoryFile.read(f).single().shots.single().players)
        f.delete()
    }
}
