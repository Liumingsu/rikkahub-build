package me.rerere.rikkahub.data.embedding

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * bge-small-zh-v1.5 int8 ONNX 的查询/正文编码器。
 *
 * - CPU、intra/inter-op 各 1 线程、关闭自旋，避免抢占聊天主线程；
 * - 查询侧拼 bge 中文检索前缀，正文侧不拼；
 * - 取 last_hidden_state 的 CLS（第 0 个 token）前 dim 维并 L2 归一化。
 * 非线程安全：由 ArchiveEmbeddingRuntime 串行调用。任何异常由调用方捕获并降级。
 */
internal class OnnxTextEmbedder private constructor(
    private val environment: OrtEnvironment,
    private val options: OrtSession.SessionOptions,
    private val session: OrtSession,
    private val tokenizer: BertWordPieceTokenizer,
    private val spec: EmbeddingPackSpec,
) : AutoCloseable {
    private val outputName: String = when {
        "last_hidden_state" in session.outputNames -> "last_hidden_state"
        else -> session.outputNames.firstOrNull() ?: error("ONNX 模型没有输出")
    }
    private val inputNames: Set<String> = session.inputNames

    fun encode(text: String, query: Boolean): FloatArray {
        val input = if (query) spec.queryPrefix + text else text
        val ids = tokenizer.encode(input, spec.maxTokens)
        val shape = longArrayOf(1L, ids.size.toLong())
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            tensors["input_ids"] = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape)
            val mask = LongArray(ids.size) { 1L }
            tensors["attention_mask"] = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)
            if ("token_type_ids" in inputNames) {
                tensors["token_type_ids"] = OnnxTensor.createTensor(
                    environment,
                    LongBuffer.wrap(LongArray(ids.size)),
                    shape,
                )
            }
            session.run(tensors).use { result ->
                val output = result.get(outputName).orElseThrow() as? OnnxTensor
                    ?: error("ONNX 输出不是张量")
                val buffer = output.floatBuffer
                require(buffer.remaining() >= spec.dim) {
                    "ONNX 输出维度不足（${buffer.remaining()} < ${spec.dim}）"
                }
                val vector = FloatArray(spec.dim)
                buffer.get(vector)
                return normalizeL2(vector)
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    override fun close() {
        runCatching { session.close() }
        runCatching { options.close() }
    }

    companion object {
        /** 打开模型（会整文件读入内存，调用方需在 IO 线程）。 */
        fun open(modelFile: File, vocabFile: File, spec: EmbeddingPackSpec): OnnxTextEmbedder {
            val tokenizer = vocabFile.bufferedReader(Charsets.UTF_8).use { reader ->
                BertWordPieceTokenizer.fromReader(reader)
            }
            val environment = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            var session: OrtSession? = null
            try {
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.setMemoryPatternOptimization(false)
                // 关闭自旋，省电、少抢核；x86 模拟器不认识时由 ORT 忽略或报错，交给上层降级
                runCatching { options.addConfigEntry("session.intra_op.allow_spinning", "0") }
                runCatching { options.addConfigEntry("session.inter_op.allow_spinning", "0") }
                val bytes = modelFile.readBytes()
                session = environment.createSession(bytes, options)
            } catch (t: Throwable) {
                runCatching { session?.close() }
                runCatching { options.close() }
                throw t
            }
            return OnnxTextEmbedder(environment, options, session, tokenizer, spec)
        }

        internal fun normalizeL2(vector: FloatArray): FloatArray {
            var sum = 0.0
            for (v in vector) sum += v.toDouble() * v.toDouble()
            val norm = sqrt(sum)
            check(norm > 1e-12) { "嵌入向量为零向量" }
            val inv = (1.0 / norm).toFloat()
            for (i in vector.indices) vector[i] = vector[i] * inv
            return vector
        }
    }
}
