package com.courtcommander.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 17's local network protection: an app needs this permission before
 * other devices on the same Wi-Fi or hotspot can reach it, or it them. Without
 * it the system drops the traffic silently, which looks like a dead network.
 */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Android 17 is API 37; earlier versions have no such permission and allow local traffic. */
    private const val FIRST_SDK = 37

    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < FIRST_SDK || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun needsAsking(context: Context): Boolean = !granted(context)
}
