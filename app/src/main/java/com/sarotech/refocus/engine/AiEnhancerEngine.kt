package com.sarotech.refocus.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.min

class AiEnhancerEngine(private val context: Context) {

    private val env = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null

    private fun ensureSession(): OrtSession? {
        if (session != null) return session
        val local = File(context.filesDir, "models/realesrgan_x2_natural_int8.onnx")
        val bytes = when {
            local.exists() -> local.readBytes()
            else -> runCatching {
                context.assets.open("models/realesrgan_x2_natural_int8.onnx").use { it.readBytes() }
            }.getOrNull()
        } ?: return null

        return runCatching {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                runCatching { addNnapi() }
            }
            env.createSession(bytes, opts).also { session = it }
        }.getOrNull()
    }

    suspend fun enhance(
        input: Bitmap,
        mode: EnhanceMode,
        naturalBlendAlpha: Float = 0.85f,
        onProgress: suspend (Float) -> Unit
    ): Bitmap = withContext(Dispatchers.Default) {
        val ort = ensureSession()
        if (ort != null && mode != EnhanceMode.CLARITY_BOOST) {
            runTiledOnnx(ort, input, scale = 2, naturalBlendAlpha = naturalBlendAlpha, onProgress = onProgress)
        } else {
            runBuiltInNaturalRestore(input, mode, naturalBlendAlpha, onProgress)
        }
    }

    private suspend fun runTiledOnnx(
        ort: OrtSession,
        input: Bitmap,
        scale: Int,
        naturalBlendAlpha: Float,
        onProgress: suspend (Float) -> Unit
    ): Bitmap {
        val tileSize = 256
        val overlap = 16
        val stride = tileSize - overlap * 2

        val outW = (input.width * scale).coerceAtMost(4096)
        val outH = (input.height * scale).coerceAtMost(4096)
        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)

        val cols = (input.width + stride - 1) / stride
        val rows = (input.height + stride - 1) / stride
        val total = (cols * rows).coerceAtLeast(1)
        var done = 0

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val startX = (c * stride - overlap).coerceAtLeast(0)
                val startY = (r * stride - overlap).coerceAtLeast(0)
                val endX = min(startX + tileSize, input.width)
                val endY = min(startY + tileSize, input.height)
                val tileW = endX - startX
                val tileH = endY - startY

                val tile = Bitmap.createBitmap(input, startX, startY, tileW, tileH)
                val enhanced = runOnnxTile(ort, tile, scale)
                tile.recycle()

                val validLeft = if (c == 0) 0 else overlap * scale
                val validTop = if (r == 0) 0 else overlap * scale
                val srcRect = Rect(validLeft, validTop, enhanced.width, enhanced.height)
                val dstRect = Rect(
                    startX * scale + validLeft,
                    startY * scale + validTop,
                    min(startX * scale + enhanced.width, outW),
                    min(startY * scale + enhanced.height, outH)
                )
                canvas.drawBitmap(enhanced, srcRect, dstRect, null)
                enhanced.recycle()

                done++
                withContext(Dispatchers.Main) { onProgress(done.toFloat() / total) }
            }
        }

        if (naturalBlendAlpha < 0.99f) {
            val baseScaled = Bitmap.createScaledBitmap(input, outW, outH, true)
            val paint = Paint().apply { alpha = ((1f - naturalBlendAlpha) * 255).toInt() }
            canvas.drawBitmap(baseScaled, 0f, 0f, paint)
            baseScaled.recycle()
        }
        return output
    }

    @Suppress("UNCHECKED_CAST")
    private fun runOnnxTile(ort: OrtSession, tile: Bitmap, scale: Int): Bitmap {
        val w = tile.width
        val h = tile.height
        val px = IntArray(w * h)
        tile.getPixels(px, 0, w, 0, 0, w, h)

        val buf = FloatBuffer.allocate(3 * h * w)
        for (i in px.indices) buf.put(((px[i] shr 16) and 0xFF) / 255f)
        for (i in px.indices) buf.put(((px[i] shr 8) and 0xFF) / 255f)
        for (i in px.indices) buf.put((px[i] and 0xFF) / 255f)
        buf.rewind()

        val shape = longArrayOf(1, 3, h.toLong(), w.toLong())
        return runCatching {
            OnnxTensor.createTensor(env, buf, shape).use { tensor ->
                ort.run(mapOf(ort.inputNames.first() to tensor)).use { res ->
                    val outArr = (res[0].value as Array<Array<Array<FloatArray>>>)[0]
                    val outW = outArr[0][0].size
                    val outH = outArr[0].size
                    val outPx = IntArray(outW * outH)
                    var k = 0
                    for (y in 0 until outH) {
                        for (x in 0 until outW) {
                            val r = (outArr[0][y][x].coerceIn(0f, 1f) * 255f).toInt()
                            val g = (outArr[1][y][x].coerceIn(0f, 1f) * 255f).toInt()
                            val b = (outArr[2][y][x].coerceIn(0f, 1f) * 255f).toInt()
                            outPx[k++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                    Bitmap.createBitmap(outPx, outW, outH, Bitmap.Config.ARGB_8888)
                }
            }
        }.getOrElse {
            Bitmap.createScaledBitmap(tile, w * scale, h * scale, true)
        }
    }

    private suspend fun runBuiltInNaturalRestore(
        input: Bitmap,
        mode: EnhanceMode,
        naturalBlendAlpha: Float,
        onProgress: suspend (Float) -> Unit
    ): Bitmap {
        withContext(Dispatchers.Main) { onProgress(0.15f) }
        val targetScale = if (mode == EnhanceMode.HD_UPSCALE_2X) 2f else 1f
        val maxSide = 3200f
        val safeScale = min(targetScale, maxSide / maxOf(input.width, input.height).coerceAtLeast(1))
        val w = (input.width * safeScale).toInt().coerceAtLeast(input.width)
        val h = (input.height * safeScale).toInt().coerceAtLeast(input.height)

        val working = if (w != input.width || h != input.height) {
            Bitmap.createScaledBitmap(input, w, h, true)
        } else {
            input.copy(Bitmap.Config.ARGB_8888, true)
        }

        val px = IntArray(w * h)
        working.getPixels(px, 0, w, 0, 0, w, h)
        withContext(Dispatchers.Main) { onProgress(0.45f) }

        val out = IntArray(w * h)
        val sharpAmount = when (mode) {
            EnhanceMode.NATURAL_RESTORE -> 0.55f * naturalBlendAlpha
            EnhanceMode.HD_UPSCALE_2X -> 0.65f * naturalBlendAlpha
            EnhanceMode.CLARITY_BOOST -> 0.80f * naturalBlendAlpha
        }
        val denoiseThresh = if (mode == EnhanceMode.NATURAL_RESTORE) 18 else 10

        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val c = px[idx]
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) {
                    out[idx] = c
                    continue
                }
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val n1 = px[idx - 1]
                val n2 = px[idx + 1]
                val n3 = px[idx - w]
                val n4 = px[idx + w]

                val avgR = (((n1 shr 16) and 0xFF) + ((n2 shr 16) and 0xFF) + ((n3 shr 16) and 0xFF) + ((n4 shr 16) and 0xFF)) / 4
                val avgG = (((n1 shr 8) and 0xFF) + ((n2 shr 8) and 0xFF) + ((n3 shr 8) and 0xFF) + ((n4 shr 8) and 0xFF)) / 4
                val avgB = ((n1 and 0xFF) + (n2 and 0xFF) + (n3 and 0xFF) + (n4 and 0xFF)) / 4

                val diff = abs(r - avgR) + abs(g - avgG) + abs(b - avgB)
                val nr: Int
                val ng: Int
                val nb: Int

                if (diff < denoiseThresh) {
                    nr = (r * 3 + avgR) / 4
                    ng = (g * 3 + avgG) / 4
                    nb = (b * 3 + avgB) / 4
                } else {
                    nr = (r + ((r - avgR) * sharpAmount).toInt()).coerceIn(0, 255)
                    ng = (g + ((g - avgG) * sharpAmount).toInt()).coerceIn(0, 255)
                    nb = (b + ((b - avgB) * sharpAmount).toInt()).coerceIn(0, 255)
                }
                out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
            if (y % 200 == 0) {
                val p = 0.45f + 0.5f * (y.toFloat() / h)
                withContext(Dispatchers.Main) { onProgress(p) }
            }
        }

        val result = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        working.recycle()
        withContext(Dispatchers.Main) { onProgress(1f) }
        return result
    }

    fun close() {
        runCatching { session?.close() }
        session = null
    }
}
