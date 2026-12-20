package com.chisha.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File

private const val MAX_EDGE = 1600

actual fun prepareOcrImage(uri: String): ByteArray? = runCatching {
    val path = uri.removePrefix("file://")
    val file = File(path)
    if (!file.exists()) return null

    // 先只量尺寸，按 2 的幂降采样解一遍，避免整张原图进内存
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (longEdge / sample > MAX_EDGE) sample *= 2

    val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val scaled = if (maxOf(decoded.width, decoded.height) > MAX_EDGE) {
        val k = MAX_EDGE.toFloat() / maxOf(decoded.width, decoded.height)
        Bitmap.createScaledBitmap(decoded, (decoded.width * k).toInt(), (decoded.height * k).toInt(), true)
    } else decoded

    ByteArrayOutputStream().use { bos ->
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, bos)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        bos.toByteArray()
    }
}.getOrNull()
