package com.kc.board.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal data class PhotoLook(
    val brightness: Float = 1f, val contrast: Float = 1f, val saturation: Float = 1f,
    val blur: Float = 0f, val opacity: Float = 1f
)

internal data class PhotoRecipe(val zoom: Float, val x: Float, val y: Float, val rotation: Int, val aspect: Float, val look: PhotoLook) {
    fun encode() = listOf(zoom, x, y, rotation.toFloat(), aspect, look.brightness, look.contrast, look.saturation, look.blur, look.opacity).joinToString(",")
    companion object {
        fun initial(slot: ImageSlot, aspect: Float) = PhotoRecipe(1f, .5f, .5f, 0, aspect,
            PhotoLook(opacity = defaultOpacity(slot)))
        fun read(context: Context, slot: ImageSlot, aspect: Float): PhotoRecipe {
            val data = profilePrefs(context).getString("recipe." + slot.name, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            if (data == null || data.size != 10 || data.any { !it.isFinite() }) return initial(slot, aspect)
            return PhotoRecipe(data[0].coerceIn(1f, 4f), data[1].coerceIn(0f, 1f), data[2].coerceIn(0f, 1f),
                data[3].toInt().coerceIn(0, 3), data[4].coerceIn(.18f, 5f),
                PhotoLook(data[5].coerceIn(.4f, 1.6f), data[6].coerceIn(.4f, 1.8f), data[7].coerceIn(0f, 2f),
                    data[8].coerceIn(0f, 12f), data[9].coerceIn(0f, 1f)))
        }
    }
}

internal fun imageAsset(context: Context, slot: ImageSlot, version: String, master: Boolean): File {
    require(version.matches(Regex("[a-f0-9-]{36}")))
    return File(context.filesDir, "board-art/" + slot.name.lowercase() + "-" + version + (if (master) "-source.jpg" else ".jpg"))
}

internal fun editorSource(context: Context, slot: ImageSlot): File? {
    val version = profilePrefs(context).getString(slot.key, "") ?: return null
    return runCatching { imageAsset(context, slot, version, true) }.getOrNull()?.takeIf { it.isFile }
}

internal fun renderPhoto(source: Bitmap, crop: Rect, side: Int, look: PhotoLook, flattenOpacity: Boolean): Bitmap {
    val ratio = minOf(1f, side.toFloat() / max(crop.width(), crop.height()))
    val w = max(1, (crop.width() * ratio).roundToInt())
    val h = max(1, (crop.height() * ratio).roundToInt())
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(0xff182d26.toInt())
    val brightness = (look.brightness - 1f) * 160f
    val bias = 128f * (1f - look.contrast) + brightness
    val c = look.contrast
    val matrix = ColorMatrix().apply {
        setSaturation(look.saturation)
        postConcat(ColorMatrix(floatArrayOf(c,0f,0f,0f,bias, 0f,c,0f,0f,bias, 0f,0f,c,0f,bias, 0f,0f,0f,1f,0f)))
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(matrix)
        if (flattenOpacity) alpha = (look.opacity * 255).roundToInt()
    }
    canvas.drawBitmap(source, crop, Rect(0,0,w,h), paint)
    val radius = (look.blur * max(w, h) / 512f).roundToInt().coerceIn(0, 35)
    if (radius > 0) soften(out, radius)
    return out
}

// Sliding sums give a constant amount of work per pixel, even on large backgrounds.
private fun soften(bitmap: Bitmap, radius: Int) {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val middle = IntArray(pixels.size)
    val diameter = radius * 2 + 1
    fun pass(src: IntArray, dst: IntArray, lines: Int, length: Int, lineStride: Int, stride: Int) {
        for (line in 0 until lines) {
            val offset = line * lineStride
            var r = 0; var g = 0; var b = 0
            fun update(pos: Int, sign: Int) {
                val p = src[offset + pos.coerceIn(0, length - 1) * stride]
                r += sign * (p ushr 16 and 255); g += sign * (p ushr 8 and 255); b += sign * (p and 255)
            }
            for (i in -radius..radius) update(i, 1)
            for (i in 0 until length) {
                dst[offset + i * stride] = (255 shl 24) or (r / diameter shl 16) or (g / diameter shl 8) or (b / diameter)
                update(i - radius, -1); update(i + radius + 1, 1)
            }
        }
    }
    pass(pixels, middle, h, w, w, 1)
    pass(middle, pixels, w, h, 1, w)
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}
