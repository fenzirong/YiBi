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
 * 零权限截图记账入口的第一步：本地中文 OCR。
 *
 * 为什么用 ML Kit 的「中文识别」而不是 General Text Recognition：
 *  - 支付截图里全是中文标签（`收款方`、`实付款`、`当前状态`），中文模型对竖排/等宽数字的
 *    切分更稳，直接决定 [ReceiptTextParser] 能不能拿到干净的「金额行 + 商户行」。
 *  - 模型随 App 打包，识别在设备本地完成，不上传图片，也不需要任何运行时权限。
 *
 * 长截图（微信/支付宝/银行的「账单列表」整屏截图，高几千像素）单独走分块路径：
 *  - 先只读图片头拿到宽高（`inJustDecodeBounds`），不解码像素，几十毫秒且几乎不吃内存；
 *  - 普通截图（高度不超过 [NORMAL_MAX_HEIGHT]）维持原来的一次性识别，路径最短；
 *  - 长截图用 [BitmapRegionDecoder] 按高度 [TILE_HEIGHT] 横向切块、相邻块重叠
 *    [TILE_OVERLAP] 像素，逐块识别后立刻回收，峰值内存只有一块位图，
 *    不会因为一张 1080x12000 的图被整张解码而 OOM；
 *  - 重叠区会让同一行文字被识别两次，合并时按「尾行 == 首行」的连续重叠去掉重复，
 *    保证 [ReceiptTextParser] 拿到的行序与真实版面一致。
 *
 * 线程模型：
 *  - 边界解码、切块解码都是同步磁盘/CPU 读取，ML Kit 的 `process()` 返回 `Task<Text>`，
 *    统一在 [Dispatchers.IO] 上跑，调用方可以从主线程安全地 await 而不卡 UI。
 *  - `Task` 用 [suspendCancellableCoroutine] 手写桥接，不引入
 *    `kotlinx-coroutines-play-services` 这个额外依赖（本工程未声明它）。
 *  - Task 本身不可取消，协程取消时只是丢弃回调结果，不会中断底层推理。
 *
 * 每个实例持有一个识别器；页面级复用，退出时调 [close] 释放 native 资源。
 */
class ReceiptOcrRecognizer {

    /** 懒加载：只有真正识别时才初始化 native 识别器，避免冷启动开销。 */
    private val recognizerHolder = lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 识别 `content://` / `file://` 图片里的全部文字。
     *
     * 普通截图一次性识别；长截图自动分块识别后按行合并。
     *
     * @return OCR 全文（已 trim）；纯空白图片返回空串，由上层判定为「没有识别到账单」
     * @throws IOException 图片无法解码或读取失败时抛出，方便 UI 提示换一张图
     */
    suspend fun recognizeFromUri(context: Context, uri: Uri): String =
        withContext(Dispatchers.IO) {
            val bounds = readBounds(context, uri)
            if (bounds == null || bounds.second <= NORMAL_MAX_HEIGHT) {
                recognizeWholeImage(context, uri)
            } else {
                recognizeTiled(context, uri, bounds.first, bounds.second)
            }
        }

    /** 释放 ML Kit 识别器；未使用过则什么都不做。可重复调用。 */
    fun close() {
        if (recognizerHolder.isInitialized()) {
            runCatching { recognizerHolder.value.close() }
        }
    }

    // ------------------------------------------------------------------ 单块路径

    /** 普通截图：交给 ML Kit 直接读文件，路径最短、内存占用由框架自己控制。 */
    private suspend fun recognizeWholeImage(context: Context, uri: Uri): String {
        val image = try {
            InputImage.fromFilePath(context, uri)
        } catch (e: IOException) {
            throw IOException("无法读取图片：$uri", e)
        }
        return recognizerHolder.value.process(image).awaitText().text.trim()
    }

    // ------------------------------------------------------------------ 长截图路径

    /**
     * 只读图片头拿宽高，不解码像素。
     *
     * @return 宽 to 高；图片头坏掉或流打不开时返回 `null`，调用方退回整图识别
     */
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

    /**
     * 长截图分块识别。
     *
     * 逐块串行处理：ML Kit 的识别器本身不保证重入，串行也保证输出顺序与版面一致。
     * 每块识别完立刻回收，避免整屏位图常驻。
     */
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

                val tileText = try {
                    recognizerHolder.value
                        .process(InputImage.fromBitmap(tile, 0))
                        .awaitText()
                        .text
                } finally {
                    tile.recycle()
                }

                mergeLines(mergedLines, splitLines(tileText))
                if (top + tileHeight >= height) break
                top += TILE_HEIGHT - TILE_OVERLAP
            }
        } finally {
            runCatching { decoder.recycle() }
        }
        return mergedLines.joinToString("\n").trim()
    }

    /** 打开 [BitmapRegionDecoder]；打不开（格式不支持、图超大）返回 `null`。 */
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

    /**
     * 合并分块识别结果并去掉重叠区的重复行。
     *
     * 相邻块有 [TILE_OVERLAP] 像素重叠，重叠区里的文字会被识别两次，通常表现为
     * 「上一块的尾部若干行 == 下一块的开头若干行」。因此先找最长公共接缝整体裁掉；
     * 接缝对不齐时退回「末行 == 首行」的弱判据，至少不会把同一行记两遍。
     */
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

    /** 行比较前把空白归一：OCR 在两张切图上对同一行的空格数量经常不同。 */
    private fun sameLine(left: String, right: String): Boolean =
        left.filterNot { it.isWhitespace() } == right.filterNot { it.isWhitespace() }

    private companion object {

        /** 超过这个高度就当长截图处理；普通手机截图一般 1600~2400。 */
        const val NORMAL_MAX_HEIGHT = 2400

        /** 单块高度：1080 宽时约 8.6 MB 位图，是识别质量与内存的折中点。 */
        const val TILE_HEIGHT = 2000

        /** 相邻块重叠高度：覆盖一行文字的上下半边，避免行被切成两截。 */
        const val TILE_OVERLAP = 160

        /** 接缝比对最多向后看 60 行。 */
        const val MAX_SEAM_LINES = 60
    }
}

/**
 * `Task<Text>` 转挂起函数。
 *
 * 三个回调都先判 `isActive`：ML Kit 在取消/超时场景下可能先后触发
 * success 与 failure，重复 resume 会抛 IllegalStateException。
 */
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
