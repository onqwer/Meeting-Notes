package com.onqwer.meetingnotes;

import kotlin.jvm.functions.Function3;

/**
 * sherpa-onnx 화자분리 진행률 콜백.
 * JNI는 콜백 객체에서 정확히 invoke(IIJ)Ljava/lang/Integer; 를 찾는다.
 * Kotlin 2.0 람다에는 이 메서드가 없어 앱이 강제 종료되므로, 그 시그니처를 가진 Java 클래스로 만든다.
 */
public final class DiarProgress implements Function3<Integer, Integer, Long, Integer> {
    public interface Sink {
        void on(int done, int total);
    }

    private final Sink sink;

    public DiarProgress(Sink sink) {
        this.sink = sink;
    }

    /** JNI가 부르는 메서드. 네이티브 쪽으로 예외가 새지 않게 막는다. 0을 돌려주면 계속 진행. */
    public Integer invoke(int done, int total, long arg) {
        try {
            sink.on(done, total);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    @Override
    public Integer invoke(Integer done, Integer total, Long arg) {
        return invoke(done.intValue(), total.intValue(), arg.longValue());
    }
}
