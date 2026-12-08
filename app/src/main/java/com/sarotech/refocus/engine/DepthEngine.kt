package com.sarotech.refocus.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class DepthEngine(private val context: Context) {

    private val env = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null

    private fun ensureSession(): OrtSession? {
        if (session != null) return session
        val modelBytes = loadModelBytes("models/depth_anything_v2_small_int8.onnx") ?: return null
        return runCatching {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                runCatching { addNnapi() }
            }
            env.createSession(modelBytes, opts).also { session = it }
        }.getOrNull()
    }

    private fun loadModelBytes(assetPath: String): ByteArray? {
        val localFile = File(context.filesDir, assetPath)
        if (localFile.exists()) return localFile.readBytes()
        return runCatching { context.assets.open(assetPath).use { it.readBytes() } }.getOrNull()
    }

    suspend fun estimateDepth(source: Bitmap): Bitmap = withContext(Dispatchers.Default) {
        val maxDim = 384
        val scale = min(1f, maxDim.toFloat() / max(source.width, source.height))
        val outW = (source.width * scale).toInt().coerceAtLeast(32)
        val outH = (source.height * scale).toInt().coerceAtLeast(32)
        val guideBitmap = Bitmap.createScaledBitmap(source, outW, outH, true)

        val rawDepth = runOnnxDepth(source, outW, outH) ?: generateSmartFallbackDepth(guideBitmap)
        val refined = applyGuidedFilter(guideBitmap, rawDepth, outW, outH, radius = 6, eps = 0.008f)
        guideBitmap.recycle()

        val pixels = IntArray(outW * outH)
        for (i in pixels.indices) {
            val v = (refined[i].coerceIn(0f, 1f) * 255f).toInt()
            pixels[i] = Color.rgb(v, v, v)
        }
        Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun runOnnxDepth(source: Bitmap, outW: Int, outH: Int): FloatArray? {
        val ortSession = ensureSession() ?: return null
        val modelSize = 518
        val resized = Bitmap.createScaledBitmap(source, modelSize, modelSize, true)
        val px = IntArray(modelSize * modelSize)
        resized.getPixels(px, 0, modelSize, 0, 0, modelSize, modelSize)
        resized.recycle()

        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val buf = FloatBuffer.allocate(3 * modelSize * modelSize)

        for (c in 0..2) {
            for (i in px.indices) {
                val v = when (c) {
                    0 -> ((px[i] shr 16) and 0xFF) / 255f
                    1 -> ((px[i] shr 8) and 0xFF) / 255f
                    else -> (px[i] and 0xFF) / 255f
                }
                buf.put((v - mean[c]) / std[c])
            }
        }
        buf.rewind()

        return runCatching {
            val shape = longArrayOf(1, 3, modelSize.toLong(), modelSize.toLong())
            OnnxTensor.createTensor(env, buf, shape).use { tensor ->
                ortSession.run(mapOf(ortSession.inputNames.first() to tensor)).use { res ->
                    val raw = extract2DDepth(res[0].value, modelSize, modelSize)
                    var minV = Float.MAX_VALUE
                    var maxV = -Float.MAX_VALUE
                    for (v in raw) {
                        if (v < minV) minV = v
                        if (v > maxV) maxV = v
                    }
                    val range = (maxV - minV).coerceAtLeast(1e-5f)
                    val out = FloatArray(outW * outH)
                    for (y in 0 until outH) {
                        val sy = (y * modelSize / outH).coerceIn(0, modelSize - 1)
                        for (x in 0 until outW) {
                            val sx = (x * modelSize / outW).coerceIn(0, modelSize - 1)
                            out[y * outW + x] = ((raw[sy * modelSize + sx] - minV) / range).coerceIn(0f, 1f)
                        }
                    }
                    out
                }
            }
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun extract2DDepth(value: Any, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        if (value is Array<*>) {
            val first = value[0]
            if (first is Array<*>) {
                val second = first[0]
                if (second is FloatArray) {
                    val mat = first as Array<FloatArray>
                    for (y in 0 until h) System.arraycopy(mat[y], 0, out, y * w, w)
                } else if (second is Array<*>) {
                    val mat = second as Array<FloatArray>
                    for (y in 0 until h) System.arraycopy(mat[y], 0, out, y * w, w)
                }
            }
        }
        return out
    }

    private fun generateSmartFallbackDepth(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val luma = FloatArray(w * h) { i ->
            val r = (px[i] shr 16) and 0xFF
            val g = (px[i] shr 8) and 0xFF
            val b = px[i] and 0xFF
            (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        val depth = FloatArray(w * h)
        for (y in 0 until h) {
            val ny = y.toFloat() / h
            for (x in 0 until w) {
                val nx = x.toFloat() / w
                val idx = y * w + x
                val gx = if (x in 1 until w - 1) abs(luma[idx + 1] - luma[idx - 1]) else 0f
                val gy = if (y in 1 until h - 1) abs(luma[idx + w] - luma[idx - w]) else 0f
                val detail = ((gx + gy) * 1.8f).coerceIn(0f, 1f)

                val distCenter = hypot((nx - 0.5f) * 1.15f, (ny - 0.56f) * 0.95f)
                val radial = exp(-(distCenter * distCenter) * 3.2f)
                val ground = (ny * 0.45f).coerceIn(0f, 0.45f)

                depth[idx] = (radial * 0.65f + ground * 0.20f + detail * 0.15f).coerceIn(0f, 1f)
            }
        }
        return boxFilter(depth, w, h, 8)
    }

    private fun applyGuidedFilter(
        guide: Bitmap,
        p: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val n = w * h
        val px = IntArray(n)
        guide.getPixels(px, 0, w, 0, 0, w, h)
        val iGuide = FloatArray(n) { k ->
            val r = (px[k] shr 16) and 0xFF
            val g = (px[k] shr 8) and 0xFF
            val b = px[k] and 0xFF
            (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        val meanI = boxFilter(iGuide, w, h, radius)
        val meanP = boxFilter(p, w, h, radius)
        val ii = FloatArray(n) { iGuide[it] * iGuide[it] }
        val ip = FloatArray(n) { iGuide[it] * p[it] }
        val meanII = boxFilter(ii, w, h, radius)
        val meanIP = boxFilter(ip, w, h, radius)

        val a = FloatArray(n)
        val b = FloatArray(n)
        for (k in 0 until n) {
            val varI = (meanII[k] - meanI[k] * meanI[k]).coerceAtLeast(0f)
            val covIP = meanIP[k] - meanI[k] * meanP[k]
            a[k] = covIP / (varI + eps)
            b[k] = meanP[k] - a[k] * meanI[k]
        }

        val meanA = boxFilter(a, w, h, radius)
        val meanB = boxFilter(b, w, h, radius)
        return FloatArray(n) { k -> (meanA[k] * iGuide[k] + meanB[k]).coerceIn(0f, 1f) }
    }

    private fun boxFilter(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            var count = 0
            for (x in 0..min(r, w - 1)) { sum += src[row + x]; count++ }
            for (x in 0 until w) {
                tmp[row + x] = sum / count
                val addIdx = x + r + 1
                val remIdx = x - r
                if (addIdx < w) { sum += src[row + addIdx]; count++ }
                if (remIdx >= 0) { sum -= src[row + remIdx]; count-- }
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            var count = 0
            for (y in 0..min(r, h - 1)) { sum += tmp[y * w + x]; count++ }
            for (y in 0 until h) {
                dst[y * w + x] = sum / count
                val addY = y + r + 1
                val remY = y - r
                if (addY < h) { sum += tmp[addY * w + x]; count++ }
                if (remY >= 0) { sum -= tmp[remY * w + x]; count-- }
            }
        }
        return dst
    }

    fun close() {
        runCatching { session?.close() }
        session = null
    }
}
