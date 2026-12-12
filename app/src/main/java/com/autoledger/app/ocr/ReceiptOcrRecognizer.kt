package com.autoledger.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 零权限截图记账入口的第一步：本地中文 OCR + 空间坐标行重组。
 *
 * v1.6.0 升级亮点：
 *  1. **BoundingBox 空间坐标行重组（[OcrSpatialLayoutReconstructor]）**：
 *     不再直接拿 ML Kit 按 TextBlock 拼接的 `visionText.text`（遇到左右分栏账单列表会把商户列
 *     和金额列拆成两段导致错位），而是提取所有 `line.boundingBox` 按视觉 Y 轴聚类、X 轴排序，
 *     精准还原每一行原始版面（如 `瑞幸咖啡  -19.90`、`付款方式  账户余额`）。
 *  2. **低清小图智能放大**：
 *     微信转发压缩后的模糊截图（宽 < 720px）按比例安全放大至 ~1080px 再送入识别，提升小数点
 *     和 `¥` 符号识别率。
 *  3. **超长截图安全分块 + 接缝去重**：
 *     高度 > 2400px 时使用 [BitmapRegionDecoder] 分块重叠识别并立刻回收位图，峰值内存低、
 *     不 OOM，且每块均经坐标行重组后再按最长公共接缝去重合并。
 */
class ReceiptOcrRecognizer {

    /** 懒加载：只有真正识别时才初始化 native 识别器，避免冷启动开销。 */
    private val recognizerHolder = lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 识别 `content://` / `file://` 图片里的全部文字。
     *
     * 普通截图一次性识别（低清小图自动适度放大）；长截图自动分块识别后按视觉行合并。
     *
     * @return 按真实视觉行序重组后的 OCR 全文（已 trim）
     * @throws IOException 图片无法解码或读取失败时抛出
     */
    suspend fun recognizeFromUri(context: Context, uri: Uri): String =
        withContext(Dispatchers.IO) {
            val bounds = readBounds(context, uri)
            when {
                bounds == null -> recognizeWholeImage(context, uri)
                bounds.second > NORMAL_MAX_HEIGHT -> recognizeTiled(context, uri, bounds.first, bounds.second)
                bounds.first in 1 until LOW_RES_WIDTH_THRESHOLD -> recognizeUpscaled(context, uri, bounds.first, bounds.second)
                else -> recognizeWholeImage(context, uri)
            }
        }

    /** 释放 ML Kit 识别器；未使用过则什么都不做。可重复调用。 */
    fun close() {
        if (recognizerHolder.isInitialized()) {
            runCatching { recognizerHolder.value.close() }
        }
    }

    // ------------------------------------------------------------------ 单块路径

    /** 普通截图：交给 ML Kit 读文件（自动处理 EXIF 旋转），再按坐标重组视觉行。 */
    private suspend fun recognizeWholeImage(context: Context, uri: Uri): String {
        val image = try {
            InputImage.fromFilePath(context, uri)
        } catch (e: IOException) {
            throw IOException("无法读取图片：$uri", e)
        }
        val visionText = recognizerHolder.value.process(image).awaitText()
        return extractVisualLines(visionText).joinToString("\n").trim()
    }

    /** 低清小图放大路径：改善聊天转发压缩截图的小数点与货币符号识别。 */
    private suspend fun recognizeUpscaled(
        context: Context,
        uri: Uri,
        width: Int,
        height: Int
    ): String {
        val original = try {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        } ?: return recognizeWholeImage(context, uri)

        val scale = (TARGET_UPSCALE_WIDTH.toFloat() / width.toFloat()).coerceIn(1f, MAX_UPSCALE_FACTOR)
        val targetW = (width * scale).toInt().coerceAtLeast(width)
        val targetH = (height * scale).toInt().coerceAtLeast(height)
        val scaled = try {
            Bitmap.createScaledBitmap(original, targetW, targetH, true)
        } catch (e: OutOfMemoryError) {
            original
        }
        if (scaled !== original) {
            original.recycle()
        }
        return try {
            val visionText = recognizerHolder.value
                .process(InputImage.fromBitmap(scaled, 0))
                .awaitText()
            extractVisualLines(visionText).joinToString("\n").trim()
        } finally {
            scaled.recycle()
        }
    }

    // ------------------------------------------------------------------ 长截图路径

    private fun readBounds(context: Context, uri: Uri): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            val stream = context.contentResolver.openInputStream(uri) ?: return null
            stream.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (e: IOException) {
            throw IOException("无法读取图片：$uri", e)
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        return options.outWidth to options.outHeight
    }

    private suspend fun recognizeTiled(
        context: Context,
        uri: Uri,
        width: Int,
        height: Int
    ): String {
        val decoder = openRegionDecoder(context, uri) ?: return recognizeWholeImage(context, uri)
        val mergedLines = mutableListOf<String>()
        val tileOptions = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        try {
            var top = 0
            while (top < height) {
                val tileHeight = minOf(TILE_HEIGHT, height - top)
                if (tileHeight <= 0) break
                val rect = Rect(0, top, width, top + tileHeight)
                val decoded = try {
                    decoder.decodeRegion(rect, tileOptions)
                } catch (e: Exception) {
                    null
                }
                val tile = decoded ?: break

                val tileLines = try {
                    val visionText = recognizerHolder.value
                        .process(InputImage.fromBitmap(tile, 0))
                        .awaitText()
                    extractVisualLines(visionText)
                } finally {
                    tile.recycle()
                }

                mergeLines(mergedLines, tileLines)
                if (top + tileHeight >= height) break
                top += TILE_HEIGHT - TILE_OVERLAP
            }
        } finally {
            runCatching { decoder.recycle() }
        }
        return mergedLines.joinToString("\n").trim()
    }

    /**
     * Extracts spatially reconstructed visual lines from ML Kit [Text].
     * Falls back to raw `visionText.text` if bounding boxes are unavailable.
     */
    private fun extractVisualLines(visionText: Text): List<String> {
        val boxes = mutableListOf<OcrLineBox>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val rect = line.boundingBox
                val text = line.text.trim()
                if (text.isNotEmpty() && rect != null) {
                    boxes.add(
                        OcrLineBox(
                            text = text,
                            left = rect.left,
                            top = rect.top,
                            right = rect.right,
                            bottom = rect.bottom
                        )
                    )
                }
            }
        }
        if (boxes.isNotEmpty()) {
            return OcrSpatialLayoutReconstructor.reconstructLines(boxes)
        }
        return splitLines(visionText.text).map { OcrSpatialLayoutReconstructor.normalizeOcrArtifacts(it) }
    }

    private fun openRegionDecoder(context: Context, uri: Uri): BitmapRegionDecoder? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            BitmapRegionDecoder.newInstance(descriptor.fileDescriptor, false)
        }
    } catch (e: Exception) {
        null
    }

    private fun splitLines(text: String): List<String> =
        text.replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun mergeLines(target: MutableList<String>, incoming: List<String>) {
        if (incoming.isEmpty()) return
        if (target.isEmpty()) {
            target.addAll(incoming)
            return
        }

        var overlap = 0
        val maxCheck = minOf(MAX_SEAM_LINES, target.size, incoming.size)
        for (size in maxCheck downTo 1) {
            var same = true
            for (index in 0 until size) {
                if (!sameLine(target[target.size - size + index], incoming[index])) {
                    same = false
                    break
                }
            }
            if (same) {
                overlap = size
                break
            }
        }
        if (overlap == 0 && sameLine(target.last(), incoming.first())) {
            overlap = 1
        }
        for (index in overlap until incoming.size) target.add(incoming[index])
    }

    private fun sameLine(left: String, right: String): Boolean =
        left.filterNot { it.isWhitespace() } == right.filterNot { it.isWhitespace() }

    private companion object {
        const val NORMAL_MAX_HEIGHT = 2400
        const val LOW_RES_WIDTH_THRESHOLD = 720
        const val TARGET_UPSCALE_WIDTH = 1080
        const val MAX_UPSCALE_FACTOR = 2.0f
        const val TILE_HEIGHT = 2000
        const val TILE_OVERLAP = 160
        const val MAX_SEAM_LINES = 60
    }
}

private suspend fun Task<Text>.awaitText(): Text = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        if (continuation.isActive) {
            continuation.resume(result)
        }
    }
    addOnFailureListener { error ->
        if (continuation.isActive) {
            continuation.resumeWithException(error)
        }
    }
    addOnCanceledListener {
        if (continuation.isActive) {
            continuation.cancel()
        }
    }
}
