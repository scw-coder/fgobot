package fgobot.app

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

class OcrBootstrap {

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /**
     * 同步读一张图上的文本，失败或读不到返回 `null`。
     *
     * ML Kit 的接口是异步的（返回 `Task`），这里用 [Tasks.await] 阻塞等待——
     * 调用方是 `BattleLoop` 的工作线程，本来就不在主线程上，
     * 而且这一步整局只跑一两次。
     */
    fun readText(bitmap: Bitmap): String? = runCatching {
        val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
        result.textBlocks
            .flatMap { it.lines }
            .joinToString("") { it.text }
            .trim()
            .ifEmpty { null }
    }.getOrNull()
}
