package com.onqwer.meetingnotes

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

data class RemoteFile(val name: String, val url: String, val size: Long)

data class ModelPack(
    val id: String,
    val title: String,
    val desc: String,
    val files: List<RemoteFile>,
) {
    val totalBytes get() = files.sumOf { it.size }
}

/** 처음 실행할 때 받는 모델들. 모두 무료 오픈소스이며 앱 폴더 models/<id>/ 에 저장한다. */
object Models {
    private const val HF = "https://huggingface.co"

    val NANO = ModelPack(
        "cohere-nano", "Cohere Transcribe 2 Nano",
        "기본 음성인식. 정확도가 가장 좋음 (450M, Apache 2.0)",
        listOf(
            RemoteFile("preprocessor.onnx", "$HF/AugmentedHearing/cohere-transcribe-2.0-nano-onnx/resolve/main/preprocessor.onnx", 1_190_501),
            RemoteFile("encoder.int8.onnx", "$HF/AugmentedHearing/cohere-transcribe-2.0-nano-onnx/resolve/main/encoder.int8.onnx", 569_336_058),
            RemoteFile("decoder.int8.onnx", "$HF/AugmentedHearing/cohere-transcribe-2.0-nano-onnx/resolve/main/decoder.int8.onnx", 152_210_239),
            RemoteFile("vocab.txt", "$HF/AugmentedHearing/cohere-transcribe-2.0-nano-onnx/resolve/main/vocab.txt", 207_432),
        ),
    )

    val ZIPFORMER = ModelPack(
        "zipformer-ko", "한국어 Zipformer (빠름)",
        "가볍고 매우 빠르지만 오인식이 더 많음 (sherpa-onnx, Apache 2.0)",
        listOf(
            RemoteFile("encoder.int8.onnx", "$HF/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/resolve/main/encoder-epoch-99-avg-1.int8.onnx", 70_784_728),
            RemoteFile("decoder.onnx", "$HF/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/resolve/main/decoder-epoch-99-avg-1.onnx", 11_309_084),
            RemoteFile("joiner.int8.onnx", "$HF/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/resolve/main/joiner-epoch-99-avg-1.int8.onnx", 2_581_421),
            RemoteFile("tokens.txt", "$HF/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/resolve/main/tokens.txt", 60_246),
        ),
    )

    val DIARIZATION = ModelPack(
        "diarization", "화자분리",
        "누가 말했는지 나누기 (pyannote segmentation 3.0 + 3D-Speaker CAM++)",
        listOf(
            RemoteFile("segmentation.onnx", "$HF/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx", 5_992_913),
            RemoteFile("embedding.onnx", "$HF/csukuangfj/speaker-embedding-models/resolve/main/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28_281_165),
        ),
    )

    val ALL = listOf(NANO, DIARIZATION, ZIPFORMER)

    private lateinit var root: File
    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed

    fun init(ctx: Context) {
        root = File(ctx.filesDir, "models").apply { mkdirs() }
        refresh()
    }

    fun dir(p: ModelPack) = File(root, p.id)
    fun file(p: ModelPack, name: String) = File(dir(p), name)
    fun isInstalled(p: ModelPack) = p.files.all { file(p, it.name).length() == it.size }

    fun refresh() { _installed.value = ALL.filter { isInstalled(it) }.map { it.id }.toSet() }

    fun delete(p: ModelPack) { dir(p).deleteRecursively(); refresh() }

    /** 이어받기를 지원하는 다운로드. progress(받은 바이트, 전체 바이트). */
    fun download(p: ModelPack, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val d = dir(p).apply { mkdirs() }
        var done = p.files.sumOf { f -> File(d, f.name).length().coerceAtMost(f.size) + File(d, f.name + ".part").length() }
        for (f in p.files) {
            val target = File(d, f.name)
            if (target.length() == f.size) continue
            val part = File(d, f.name + ".part")
            var have = part.length()
            if (have > f.size) { part.delete(); have = 0 }
            var url = URL(f.url)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000; readTimeout = 60_000; instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "meeting-notes-fold")
                    if (have > 0) setRequestProperty("Range", "bytes=$have-")
                }
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 8) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
                if (code != 200 && code != 206) error("${f.name} 받기 실패 (HTTP $code)")
                if (code == 200 && have > 0) { done -= have; have = 0; part.delete() } // 서버가 이어받기를 무시함
                break
            }
            RandomAccessFile(part, "rw").use { out ->
                out.seek(have)
                conn.inputStream.use { input ->
                    val buf = ByteArray(256 * 1024)
                    var last = 0L
                    while (true) {
                        if (cancelled()) { conn.disconnect(); error("취소됨") }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 300) { progress(done, p.totalBytes); last = now }
                    }
                }
            }
            conn.disconnect()
            if (part.length() != f.size) error("${f.name} 크기가 맞지 않습니다 (${part.length()} / ${f.size}). 다시 받아 주세요.")
            target.delete()
            check(part.renameTo(target)) { "${f.name} 저장 실패" }
            progress(done, p.totalBytes)
        }
        refresh()
    }
}
