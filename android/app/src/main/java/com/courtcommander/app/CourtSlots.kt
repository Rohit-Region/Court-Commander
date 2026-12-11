package com.courtcommander.app

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * Courts kept by number, for halls played in again and again: setting a court up from nothing takes
 * minutes, while a kept one needs only today's empty court to settle its circles onto the paint.
 *
 * A slot is a copy of everything the Play screen keeps for its court (corners, circle choices, lens
 * bend) plus the empty court filmed when it was saved, so a court used with the camera busy still has
 * a picture to check the lines against.
 */
object CourtSlots {
    const val COUNT = 3

    fun has(context: Context, n: Int): Boolean = slotPrefs(context, n).contains(CORNERS)

    /** Keeps the court in use as court [n], replacing what was there. */
    fun keep(context: Context, n: Int) {
        copy(courtPrefs(context), slotPrefs(context, n))
        val bg = CourtSnapshot.backgroundFile(context)
        val kept = slotBackground(context, n)
        if (bg.exists()) bg.copyTo(kept, overwrite = true) else kept.delete()
    }

    /** Makes court [n] the one in use; false when nothing was kept there. */
    fun use(context: Context, n: Int): Boolean {
        if (!has(context, n)) return false
        copy(slotPrefs(context, n), courtPrefs(context))
        // Saved through CourtSnapshot, not copied, so the hall it belongs to is known again too.
        CourtSnapshot.loadBackground(slotBackground(context, n))?.let { CourtSnapshot.saveBackground(context, it) }
        return true
    }

    private fun copy(from: SharedPreferences, to: SharedPreferences) {
        val e = to.edit().clear()
        from.all.forEach { (k, v) ->
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        e.commit()
    }

    // The Play screen's own court store.
    private fun courtPrefs(context: Context) = context.getSharedPreferences("court", Context.MODE_PRIVATE)
    private fun slotPrefs(context: Context, n: Int) = context.getSharedPreferences("court_slot_$n", Context.MODE_PRIVATE)
    private fun slotBackground(context: Context, n: Int) = File(context.filesDir, "court_slot_$n.gray")
    private const val CORNERS = "corners"
}
