package com.autoledger.app.ocr

import android.content.Context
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
 * 线程模型：
 *  - [InputImage.fromFilePath] 是同步磁盘读取，ML Kit 的 `process()` 返回 `Task<Text>`，
 *    两者都在 [Dispatchers.IO] 上跑，调用方可以从主线程安全地 await 而不卡 UI。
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
     * @return OCR 全文（已 trim）；纯空白图片返回空串，由上层判定为「没有识别到账单」
     * @throws IOException 图片无法解码或读取失败时抛出，方便 UI 提示换一张图
     */
    suspend fun recognizeFromUri(context: Context, uri: Uri): String =
        withContext(Dispatchers.IO) {
            val image = try {
                InputImage.fromFilePath(context, uri)
            } catch (e: IOException) {
                throw IOException("无法读取图片：$uri", e)
            }
            recognizerHolder.value.process(image).awaitText().text.trim()
        }

    /** 释放 ML Kit 识别器；未使用过则什么都不做。可重复调用。 */
    fun close() {
        if (recognizerHolder.isInitialized()) {
            runCatching { recognizerHolder.value.close() }
        }
    }
}

/**
 * `Task<Text>` -> 挂起函数。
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
