package com.courtcommander.app

import android.content.Context
import java.io.File

/**
 * What a person said the app got wrong, kept two ways: the fix itself, written into the rally's story
 * so every screen shows it, and a line in a log of corrections. That log is the best teaching the app
 * can get, the way the answers about shuttle photos taught it the hall's yellow: each line says what
 * the rules chose and what was true.
 */
internal object Corrections {
    private const val FILE = "corrections.csv"

    /** [label] hit the shot starting at [startFrame] in [video]'s piece; null means nobody did (not a shot). */
    fun fixHitter(context: Context, video: File, startFrame: Int, label: String?) {
        val file = storyFileOf(video)
        val stories = StoryFile.read(file)
        var was: String? = null
        val fixed = stories.map { st ->
            st.copy(shots = st.shots.mapNotNull { s ->
                if (s.startFrame != startFrame) s
                else {
                    was = s.hitter
                    if (label == null) null else s.copy(hitter = label)
                }
            })
        }.filter { it.shots.isNotEmpty() }
        StoryFile.write(file, fixed)
        runCatching {
            File(context.filesDir, FILE).appendText("${System.currentTimeMillis()},hitter,${video.name},$startFrame,${was.orEmpty()},${label ?: "not a shot"}\n")
        }
        SessionLog.event("correction", "kind" to "hitter", "video" to video.name, "frame" to startFrame, "was" to was, "now" to (label ?: "not a shot"))
    }
}
