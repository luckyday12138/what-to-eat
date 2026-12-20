package com.chisha.core

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

private const val MAX_EDGE = 1600

actual fun prepareOcrImage(uri: String): ByteArray? = try {
    encode(uri)
} catch (e: Throwable) {
    System.err.println("[ImagePrep] " + e)
    e.printStackTrace()
    null
}

private fun encode(uri: String): ByteArray? {
    val path = uri.removePrefix("file://")
    val file = File(path)
    if (!file.exists()) return null

    val src = ImageIO.read(file) ?: return null
    val longEdge = maxOf(src.width, src.height)
    val image = if (longEdge > MAX_EDGE) {
        val k = MAX_EDGE.toDouble() / longEdge
        val w = (src.width * k).toInt().coerceAtLeast(1)
        val h = (src.height * k).toInt().coerceAtLeast(1)
        BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { out ->
            out.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                drawImage(src, 0, 0, w, h, null)
                dispose()
            }
        }
    } else BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB).also { out ->
        out.createGraphics().apply { drawImage(src, 0, 0, null); dispose() }
    }

    return ByteArrayOutputStream().use { bos ->
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        // 压缩参数必须从 writer 自己取默认值，new 出来的那种不认压缩模式
        val param = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = 0.85f
        }
        ImageIO.createImageOutputStream(bos).use { ios ->
            writer.output = ios
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        bos.toByteArray()
    }
}
