package com.onqwer.meetingnotes

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.onqwer.meetingnotes.engine.CohereNano
import com.onqwer.meetingnotes.engine.Segments
import com.onqwer.meetingnotes.engine.Turn
import com.onqwer.meetingnotes.engine.Utterance
import com.onqwer.meetingnotes.engine.Wav
import java.io.Closeable

enum class Engine(val label: String, val pack: ModelPack) {
    NANO("Cohere Transcribe 2 Nano", Models.NANO),
    ZIPFORMER("한국어 Zipformer (빠름)", Models.ZIPFORMER),
}

interface Asr : Closeable { fun transcribe(audio: FloatArray): String }

private const val THREADS = 4

class NanoAsr : Asr {
    private val nano = CohereNano(Models.dir(Models.NANO), THREADS)
    override fun transcribe(audio: FloatArray) = nano.transcribe(audio, "ko")
    override fun close() = nano.close()
}

class ZipformerAsr : Asr {
    private val p = Models.ZIPFORMER
    private val rec = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = Models.file(p, "encoder.int8.onnx").path,
                    decoder = Models.file(p, "decoder.onnx").path,
                    joiner = Models.file(p, "joiner.int8.onnx").path,
                ),
                tokens = Models.file(p, "tokens.txt").path,
                numThreads = THREADS,
            ),
        ),
    )

    override fun transcribe(audio: FloatArray): String {
        val s = rec.createStream()
        try {
            s.acceptWaveform(audio, 16000)
            rec.decode(s)
            return rec.getResult(s).text.trim()
        } finally { s.release() }
    }

    override fun close() = rec.release()
}

object Diarizer {
    /** numSpeakers 0이면 자동(거리 기준 군집). */
    fun run(audio: FloatArray, numSpeakers: Int, progress: (Float) -> Unit): List<Turn> {
        val p = Models.DIARIZATION
        val sd = OfflineSpeakerDiarization(
            config = OfflineSpeakerDiarizationConfig(
                segmentation = OfflineSpeakerSegmentationModelConfig(
                    pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = Models.file(p, "segmentation.onnx").path),
                    numThreads = THREADS,
                ),
                embedding = SpeakerEmbeddingExtractorConfig(model = Models.file(p, "embedding.onnx").path, numThreads = THREADS),
                clustering = FastClusteringConfig(
                    numClusters = if (numSpeakers > 0) numSpeakers else -1,
                    threshold = Segments.autoThreshold(audio.size / 16000f),
                ),
                minDurationOn = 0.3f,
                minDurationOff = 0.5f,
            ),
        )
        try {
            // 진행률 콜백은 Kotlin 람다가 아니라 Java 클래스(DiarProgress)로 넘긴다.
            // sherpa JNI가 invoke(IIJ)Ljava/lang/Integer; 를 찾는데 Kotlin 2.0 람다에는 없어 강제 종료됐었다.
            val segs = sd.processWithCallback(audio, DiarProgress { done, total ->
                if (total > 0) progress(done.toFloat() / total)
            }, 0L)
            progress(1f)
            return segs.map { Turn(it.start, it.end, it.speaker) }
        } finally { sd.release() }
    }
}

/** 녹음 → 화자분리 → 구간별 음성인식 → 회의록. */
object Pipeline {
    fun process(meetingId: String, engine: Engine, useDiarization: Boolean, cancelled: () -> Boolean, report: (String, Float) -> Unit) {
        val m = Store.get(meetingId) ?: error("회의를 찾을 수 없습니다.")
        Diag.log("[처리 시작] $meetingId 엔진=$engine 화자분리=$useDiarization 인원=${m.numSpeakers}")
        report("녹음 불러오는 중", 0f)
        val audio = Wav.read16k(Store.audio(meetingId))
        val total = audio.size / 16000f
        Diag.log("[녹음] ${"%.1f".format(total)}초")
        if (total < 1f) error("녹음이 너무 짧습니다.")

        val turns: List<Turn> = if (useDiarization && Models.isInstalled(Models.DIARIZATION) && m.numSpeakers != 1) {
            report("화자 나누는 중", 0f)
            Diag.log("[화자분리] 시작")
            val d0 = System.currentTimeMillis()
            var lastReport = 0L
            val t = Diarizer.run(audio, m.numSpeakers) { f ->
                val now = System.currentTimeMillis()
                if (now - lastReport < 500 && f < 1f) return@run // 네이티브가 수천 번 부를 수 있어 0.5초에 한 번만 알림 갱신
                lastReport = now
                val el = (System.currentTimeMillis() - d0) / 1000f
                val left = if (f > 0.03f) (el / f - el).toInt() else -1
                report(if (left >= 0) "화자 나누는 중 · 약 ${left / 60}분 ${left % 60}초 남음" else "화자 나누는 중", f * 0.3f)
            }
            Diag.log("[화자분리] ${(System.currentTimeMillis() - d0) / 1000}초 걸림")
            Diag.log("[화자분리] 끝: 구간 ${t.size}개, 화자 ${t.map { it.speaker }.distinct().size}명")
            // 자동일 때는 짧게만 나온 '화자'를 주변 주요 화자로 합친다 (같은 사람이 여럿으로 쪼개지는 것 보정)
            val fixed = if (m.numSpeakers > 0) t else Segments.mergeMinorSpeakers(t).also {
                Diag.log("[화자분리] 보정 후 화자 ${it.map { x -> x.speaker }.distinct().size}명")
            }
            Segments.prepare(Segments.renumber(fixed))
        } else Segments.fixed(total)
        if (cancelled()) error("취소됨")
        if (turns.isEmpty()) error("말소리를 찾지 못했습니다.")

        report("음성인식 준비 중", 0.3f)
        Diag.log("[음성인식] 모델 불러오기: ${engine.label}")
        val utts = ArrayList<Utterance>()
        val asr: Asr = if (engine == Engine.NANO) NanoAsr() else ZipformerAsr()
        Diag.log("[음성인식] 모델 준비 완료, 구간 ${turns.size}개")
        asr.use {
            val spoken = turns.sumOf { (it.end - it.start).toDouble() }.toFloat().coerceAtLeast(1f)
            var doneSec = 0f
            val t0 = System.currentTimeMillis()
            for (t in turns) {
                if (cancelled()) error("취소됨")
                if (utts.isEmpty()) Diag.log("[음성인식] 첫 구간 ${"%.1f".format(t.start)}~${"%.1f".format(t.end)}초")
                val text = asr.transcribe(Segments.slice(audio, t.start, t.end))
                if (utts.isEmpty()) Diag.log("[음성인식] 첫 구간 결과: ${text.take(40)}")
                if (text.isNotBlank()) utts.add(Utterance(t.start, t.end, t.speaker, text))
                doneSec += t.end - t.start
                val frac = doneSec / spoken
                val elapsed = (System.currentTimeMillis() - t0) / 1000f
                val left = if (frac > 0.02f) (elapsed / frac - elapsed).toInt() else -1
                report(if (left >= 0) "음성인식 중 · 약 ${left / 60}분 ${left % 60}초 남음" else "음성인식 중", 0.3f + 0.7f * frac)
            }
        }
        Diag.log("[음성인식] 끝: 발화 ${utts.size}개")
        Store.saveUtterances(meetingId, utts)
        Store.update(meetingId) { it.copy(engine = engine.label + if (useDiarization) " + 화자분리" else "", durationSec = total) }
        Store.rebuildMinutes(meetingId)
        report("완료", 1f)
    }
}
