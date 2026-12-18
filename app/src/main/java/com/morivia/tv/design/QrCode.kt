package com.morivia.tv.design

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * A QR code, black on the white card. It is worked out away from the screen's thread and kept as one small
 * picture, one pixel a module, which is drawn sharp at any size: the page fades in without waiting for it.
 */
@Composable
internal fun QrCode(text: String, modifier: Modifier) {
    val picture by produceState<ImageBitmap?>(null, text) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
                val pixels = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else 0x00000000 }
                android.graphics.Bitmap.createBitmap(pixels, m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
            }.getOrNull()
        }
    }
    Canvas(modifier) {
        val p = picture ?: return@Canvas
        val side = size.minDimension.toInt()
        val start = ((size.width - side) / 2).toInt()
        drawImage(p, dstOffset = IntOffset(start, 0), dstSize = IntSize(side, side), filterQuality = FilterQuality.None)
    }
}
