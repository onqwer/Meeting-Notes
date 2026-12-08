package com.onqwer.meetingnotes.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Cohere Transcribe 2 Nano (450M) — ONNX 변환본(AugmentedHearing/cohere-transcribe-2.0-nano-onnx) 디코더.
 *
 * 파일: preprocessor.onnx (파형 → log-mel), encoder.int8.onnx (→ cross_k/v), decoder.int8.onnx (한 단계, KV 캐시), vocab.txt
 * 프롬프트: ▁ <|startofcontext|> <|startoftranscript|> <|pnc|> <|clean|·verbatim|> <|ko|> → 탐욕적 디코딩, 토큰 3에서 멈춤.
 * 한 번에 35초 이하 음성만 넣는다 (호출하는 쪽에서 나눈다).
 */
class CohereNano(modelDir: File, threads: Int = 4) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val pre = env.createSession(File(modelDir, "preprocessor.onnx").path, opts)
    private val enc = env.createSession(File(modelDir, "encoder.int8.onnx").path, opts)
    private val dec = env.createSession(File(modelDir, "decoder.int8.onnx").path, opts)
    private val vocab: Array<String>
    private val ids: Map<String, Int>

    init {
        val pieces = HashMap<Int, String>()
        File(modelDir, "vocab.txt").forEachLine(Charsets.UTF_8) { line ->
            val sp = line.lastIndexOf(' ')
            if (sp > 0) pieces[line.substring(sp + 1).trim().toInt()] = line.substring(0, sp)
        }
        vocab = Array((pieces.keys.maxOrNull() ?: -1) + 1) { pieces[it] ?: "" }
        ids = pieces.entries.associate { (k, v) -> v to k }
    }

    fun transcribe(audio: FloatArray, language: String = "ko", verbatim: Boolean = false, maxTokens: Int = 448): String {
        if (audio.size < SAMPLE_RATE / 10) return ""
        val features = OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())).use { wave ->
            pre.run(mapOf("waveform" to wave)).use { r -> (r[0] as OnnxTensor).let { copy(it) } }
        }
        val (crossK, crossV) = features.use { f ->
            enc.run(mapOf("features" to f)).use { r -> copy(r.get("cross_k").get() as OnnxTensor) to copy(r.get("cross_v").get() as OnnxTensor) }
        }
        val prompt = listOf("▁", "<|startofcontext|>", "<|startoftranscript|>", "<|pnc|>",
            if (verbatim) "<|verbatim|>" else "<|clean|>", "<|$language|>")
            .map { ids[it] ?: error("토큰 없음: $it") }

        val out = ArrayList<Int>()
        var pastK = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(4, 1, 4, 0, 128))
        var pastV = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(4, 1, 4, 0, 128))
        var step: List<Int> = prompt
        try {
            repeat(maxTokens) {
                val input = OnnxTensor.createTensor(env, LongBuffer.wrap(step.map { it.toLong() }.toLongArray()), longArrayOf(1, step.size.toLong()))
                var next = EOS
                input.use {
                    dec.run(mapOf("input_ids" to input, "past_k" to pastK, "past_v" to pastV, "cross_k" to crossK, "cross_v" to crossV)).use { r ->
                        val logits = (r.get("logits").get() as OnnxTensor).floatBuffer
                        next = argmax(logits)
                        val nk = copy(r.get("present_k").get() as OnnxTensor)
                        val nv = copy(r.get("present_v").get() as OnnxTensor)
                        pastK.close(); pastV.close()
                        pastK = nk; pastV = nv
                    }
                }
                if (next == EOS) return detok(out)
                out.add(next)
                step = listOf(next)
            }
        } finally {
            pastK.close(); pastV.close(); crossK.close(); crossV.close()
        }
        return detok(out)
    }

    /** 결과 텐서는 run 결과를 닫으면 사라지므로 복사해 둔다. */
    private fun copy(t: OnnxTensor): OnnxTensor {
        val src = t.floatBuffer
        val dst = FloatBuffer.allocate(src.remaining()).put(src).also { it.rewind() }
        return OnnxTensor.createTensor(env, dst, t.info.shape)
    }

    private fun argmax(b: FloatBuffer): Int {
        var best = 0
        var bestV = Float.NEGATIVE_INFINITY
        for (i in 0 until b.remaining()) {
            val v = b.get(i)
            if (v > bestV) { bestV = v; best = i }
        }
        return best
    }

    /** SentencePiece 조각을 문자열로. <0xNN> 바이트 조각은 모아서 UTF-8로 푼다. */
    fun detok(tokens: List<Int>): String {
        val buf = java.io.ByteArrayOutputStream()
        for (t in tokens) {
            val p = vocab.getOrNull(t) ?: continue
            if (p.startsWith("<|") || p == "<unk>" || p == "<s>" || p == "</s>" || p == "<pad>") continue
            if (p.length == 6 && p.startsWith("<0x") && p.endsWith(">")) buf.write(p.substring(3, 5).toInt(16))
            else buf.write(p.replace('▁', ' ').toByteArray(Charsets.UTF_8))
        }
        return buf.toString(Charsets.UTF_8.name()).trim().replace(Regex("\\s+"), " ")
    }

    override fun close() {
        pre.close(); enc.close(); dec.close(); opts.close()
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 30f
        private const val EOS = 3
        val FILES = listOf("preprocessor.onnx", "encoder.int8.onnx", "decoder.int8.onnx", "vocab.txt")
    }
}
