package com.courtcommander.app

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Keeps slow-motion clips from filling the phone: a minute at 240 fps is
 * several hundred megabytes. Only clips that already have a call are removed,
 * oldest first; an uncalled clip may still be waiting for the laptop, and
 * deleting it would lose the rally for good.
 */
object StoragePolicy {
    /** Choices offered in Settings; null means forever / no limit. */
    val KEEP_DAYS_CHOICES: List<Int?> = listOf(7, 30, null)
    val MAX_GB_CHOICES: List<Int?> = listOf(5, 10, 20, null)

    private const val BYTES_PER_GB = 1_000_000_000L
    private const val MS_PER_DAY = 24L * 60 * 60 * 1000

    /** Everything stored beside a clip, named after the video. */
    private val SIDECARS = listOf(
        ".frames.csv", ".court.json", ".call.json", ".phonecall.json",
        ".truth.json", ".ending.json", ".story.json", ".drop", ".drop.json", ".labels.json",
    )

    fun keepDays(context: Context): Int? = prefs(context).getInt("keep_days", 0).takeIf { it > 0 }

    fun setKeepDays(context: Context, days: Int?) = prefs(context).edit().putInt("keep_days", days ?: 0).apply()

    fun maxGb(context: Context): Int? = prefs(context).getInt("max_gb", 0).takeIf { it > 0 }

    fun setMaxGb(context: Context, gb: Int?) = prefs(context).edit().putInt("max_gb", gb ?: 0).apply()

    fun clipsDir(context: Context): File? = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)

    /** Bytes used by clips and their sidecars. */
    fun usageBytes(context: Context): Long = clipsDir(context)?.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /**
     * Deletes called clips older than the kept days, then the oldest called
     * clips until usage is under the size limit. Returns how many clips went.
     * Touches the disk, so call it off the main thread.
     */
    fun apply(context: Context): Int {
        val dir = clipsDir(context) ?: return 0
        // RallyStore lists newest first.
        val called = RallyStore.list(dir).filter { isCalled(it) }.reversed()
        val cutoff = keepDays(context)?.let { System.currentTimeMillis() - it * MS_PER_DAY }
        val (old, kept) = called.partition { cutoff != null && it.video.lastModified() < cutoff }
        old.forEach { delete(it) }
        var deleted = old.size

        maxGb(context)?.let { gb ->
            var usage = usageBytes(context)
            for (rally in kept) {
                if (usage <= gb * BYTES_PER_GB) break
                usage -= delete(rally)
                deleted++
            }
        }
        return deleted
    }

    fun isCalled(rally: SavedRally): Boolean =
        rally.callFile.exists() || sidecar(rally, ".phonecall.json").exists()

    /** Removes the clip and every sidecar; returns the bytes freed. */
    private fun delete(rally: SavedRally): Long {
        var freed = 0L
        for (f in listOf(rally.video) + SIDECARS.map { sidecar(rally, it) }) {
            val size = f.length()
            if (f.exists() && f.delete()) freed += size
        }
        return freed
    }

    private fun sidecar(rally: SavedRally, suffix: String) = File(rally.video.parentFile, rally.video.nameWithoutExtension + suffix)

    private fun prefs(context: Context) = context.getSharedPreferences("storage", Context.MODE_PRIVATE)
}
