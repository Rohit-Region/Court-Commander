package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Scanner apps need a light border around the code to find its edges. */
private const val QUIET_ZONE = 4

/**
 * A QR code for [text], so a second phone can open the scoreboard by pointing
 * its camera instead of typing an IP address.
 */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    // Encode at one pixel per module; the Canvas scales it to whatever size it is given.
    val matrix = remember(text) {
        QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }
    Canvas(modifier.aspectRatio(1f)) {
        drawRect(Color.White)
        val modules = matrix.width + 2 * QUIET_ZONE
        val cell = size.minDimension / modules
        // Overlap neighbours by a hair so anti-aliasing leaves no hairlines between modules.
        val box = Size(cell + 0.5f, cell + 0.5f)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset((x + QUIET_ZONE) * cell, (y + QUIET_ZONE) * cell), box)
            }
        }
    }
}
