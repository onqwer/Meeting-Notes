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
                clustering = FastClusteringConfig(numClusters = if (numSpeakers > 0) numSpeakers else -1, threshold = 0.5f),
                minDurationOn = 0.3f,
                minDurationOff = 0.5f,
            ),
        )
        try {
            val segs = sd.processWithCallback(audio, { done, total, _ ->
                if (total > 0) progress(done.toFloat() / total)
                0
            }, 0L)
            return segs.map { Turn(it.start, it.end, it.speaker) }
        } finally { sd.release() }
    }
}

/** 녹음 → 화자분리 → 구간별 음성인식 → 회의록. */
object Pipeline {
    fun process(meetingId: String, engine: Engine, useDiarization: Boolean, cancelled: () -> Boolean, report: (String, Float) -> Unit) {
        val m = Store.get(meetingId) ?: error("회의를 찾을 수 없습니다.")
        report("녹음 불러오는 중", 0f)
        val audio = Wav.read16k(Store.audio(meetingId))
        val total = audio.size / 16000f
        if (total < 1f) error("녹음이 너무 짧습니다.")

        val turns: List<Turn> = if (useDiarization && Models.isInstalled(Models.DIARIZATION) && m.numSpeakers != 1) {
            report("화자 나누는 중", 0f)
            val t = Diarizer.run(audio, m.numSpeakers) { report("화자 나누는 중", it * 0.3f) }
            Segments.prepare(Segments.renumber(t))
        } else Segments.fixed(total)
        if (cancelled()) error("취소됨")
        if (turns.isEmpty()) error("말소리를 찾지 못했습니다.")

        report("음성인식 준비 중", 0.3f)
        val utts = ArrayList<Utterance>()
        val asr: Asr = if (engine == Engine.NANO) NanoAsr() else ZipformerAsr()
        asr.use {
            val spoken = turns.sumOf { (it.end - it.start).toDouble() }.toFloat().coerceAtLeast(1f)
            var doneSec = 0f
            val t0 = System.currentTimeMillis()
            for (t in turns) {
                if (cancelled()) error("취소됨")
                val text = asr.transcribe(Segments.slice(audio, t.start, t.end))
                if (text.isNotBlank()) utts.add(Utterance(t.start, t.end, t.speaker, text))
                doneSec += t.end - t.start
                val frac = doneSec / spoken
                val elapsed = (System.currentTimeMillis() - t0) / 1000f
                val left = if (frac > 0.02f) (elapsed / frac - elapsed).toInt() else -1
                report(if (left >= 0) "음성인식 중 · 약 ${left / 60}분 ${left % 60}초 남음" else "음성인식 중", 0.3f + 0.7f * frac)
            }
        }
        Store.saveUtterances(meetingId, utts)
        Store.update(meetingId) { it.copy(engine = engine.label + if (useDiarization) " + 화자분리" else "", durationSec = total) }
        Store.rebuildMinutes(meetingId)
        report("완료", 1f)
    }
}
