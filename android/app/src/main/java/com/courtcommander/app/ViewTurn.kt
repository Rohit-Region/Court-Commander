package com.courtcommander.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.courtcommander.court.Pixel

/**
 * How the camera's picture is turned to look upright on the screen right now.
 *
 * The sensor always records the same way round, whatever way the phone is held. All the court
 * maths (calibration, detection, flight fit, calls) works in that recorded pixel grid, so it is
 * the same in portrait and landscape; only what the user sees and taps is turned. [degrees] is
 * the clockwise turn from the recorded picture to the upright view; [width] x [height] is the
 * recorded size.
 */
data class ViewTurn(val degrees: Int, val width: Int, val height: Int) {
    val quarter get() = degrees % 180 != 0
    val uprightWidth get() = if (quarter) height else width
    val uprightHeight get() = if (quarter) width else height

    /** A point on the upright view, as fractions of its size, to a recorded pixel. */
    fun toBuffer(o: Offset): Pixel {
        val x = o.x.toDouble()
        val y = o.y.toDouble()
        return when (degrees) {
            90 -> Pixel(y * width, (1 - x) * height)
            180 -> Pixel((1 - x) * width, (1 - y) * height)
            270 -> Pixel((1 - y) * width, x * height)
            else -> Pixel(x * width, y * height)
        }
    }

    /** A recorded pixel to its place on the upright view, as fractions. */
    fun toView(p: Pixel): Offset {
        val u = p.u / width
        val v = p.v / height
        return when (degrees) {
            90 -> Offset((1 - v).toFloat(), u.toFloat())
            180 -> Offset((1 - u).toFloat(), (1 - v).toFloat())
            270 -> Offset(v.toFloat(), (1 - u).toFloat())
            else -> Offset(u.toFloat(), v.toFloat())
        }
    }

    /** A point on the upright view to fractions of the recorded frame, which stay put when the phone turns. */
    fun toSensor(o: Offset): Offset = toBuffer(o).let { Offset((it.u / width).toFloat(), (it.v / height).toFloat()) }

    /** Fractions of the recorded frame back to the upright view. */
    fun fromSensor(s: Offset): Offset = toView(Pixel(s.x.toDouble() * width, s.y.toDouble() * height))

    /** A point on the upright view in upright pixels: what the placement coach reasons in, so "left" and "level" mean what the user sees. */
    fun toUpright(o: Offset): Pixel = Pixel(o.x.toDouble() * uprightWidth, o.y.toDouble() * uprightHeight)

    companion object {
        fun of(context: Context, cameraId: String, width: Int, height: Int): ViewTurn {
            val sensor = runCatching {
                context.getSystemService(CameraManager::class.java).getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.SENSOR_ORIENTATION)
            }.getOrNull() ?: 90
            return ViewTurn(((sensor - displayDegrees(context)) % 360 + 360) % 360, width, height)
        }

        @Suppress("DEPRECATION") // Context.display needs Android 11; the app supports Android 10
        fun displayDegrees(context: Context): Int {
            val rotation = if (android.os.Build.VERSION.SDK_INT >= 30) context.display?.rotation
            else context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
            return when (rotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
        }
    }
}

/**
 * The current turn, recomputed whenever the screen rotates.
 *
 * The new configuration can reach the app before the display reports its new rotation (seen on a
 * Razr), so a turn read at that moment keeps the old rotation and points court corners at the
 * wrong pixels. Listening to the display itself catches the rotation once it does change.
 */
@Composable
fun rememberViewTurn(cameraId: String, width: Int, height: Int): ViewTurn {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    // Only the rotation is kept: the display also reports refresh-rate and brightness changes.
    var rotation by remember { mutableIntStateOf(ViewTurn.displayDegrees(context)) }
    DisposableEffect(context) {
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) { rotation = ViewTurn.displayDegrees(context) }
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
        displays?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { displays?.unregisterDisplayListener(listener) }
    }
    return remember(cameraId, width, height, configuration.orientation, configuration.screenWidthDp, rotation) {
        ViewTurn.of(context, cameraId, width, height)
    }
}
