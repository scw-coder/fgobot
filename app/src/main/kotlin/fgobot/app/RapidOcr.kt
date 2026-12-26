package fgobot.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import fgobot.vision.Frame
import fgobot.vision.ocr.RecModel
import fgobot.vision.ocr.RecOutput
import fgobot.vision.ocr.RecResult
import fgobot.vision.ocr.TextRecognizer
import fgobot.vision.ocr.TimedRecognizer
import fgobot.vision.ocr.onnxMetadata
import fgobot.vision.ocr.recCharset
import java.nio.FloatBuffer

class RapidOcr(context: Context) : NameOcr {

    private val timed: TimedRecognizer

    init {
        val env = OrtEnvironment.getEnvironment()
        val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val session = env.createSession(bytes, OrtSession.SessionOptions())
        // 字表从模型文件自己解析，不用 session.metadata.customMetadata——理由见 onnxMetadata 的注释。
        val charset = recCharset(onnxMetadata(bytes).getValue("character"))
        val inputName = session.inputNames.first()
        // 这个 ORT 适配器与 core-vision 单测 TextRecognizerTest 里那份是刻意的重复：这里是
        // onnxruntime-android，那边是桌面版 onnxruntime（testImplementation），两者不能共用一份代码。
        // 改一边（张量形状、取输出方式）必须同步改另一边。
        val model = RecModel { input, width ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, 48, width.toLong())).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val out = result.get(0) as OnnxTensor
                    val shape = out.info.shape
                    val buf = out.floatBuffer
                    val probs = FloatArray(buf.remaining()).also { buf.get(it) }
                    RecOutput(probs, steps = shape[1].toInt(), classes = shape[2].toInt())
                }
            }
        }
        timed = TimedRecognizer(
            TextRecognizer(model, charset),
            threadName = "rapid-ocr",
            onWarn = { msg, e -> Log.w(TAG, msg, e) },
            // 由 TimedRecognizer 排在进行中的推理之后、在工作线程上执行
            onClose = { session.close() },
        )
    }

    /**
     * 识别一条单行文字裁图；超时、出错或已关闭返回 `null` 并记一条 warning。
     * 调用线程被打断时恢复中断标志并抛 [InterruptedException]（停循环靠它）。
     */
    @Throws(InterruptedException::class)
    override fun read(crop: Frame): RecResult? = read(crop, 2000)

    fun read(crop: Frame, timeoutMs: Long): RecResult? = timed.read(crop, timeoutMs)

    /** 关会话与工作线程；会话排在进行中的推理之后关闭。 */
    override fun close() = timed.close()

    private companion object {
        const val TAG = "RapidOcr"
        const val MODEL_ASSET = "ocr/ch_PP-OCRv3_rec_infer.onnx"
    }
}
