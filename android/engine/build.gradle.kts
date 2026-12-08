// 안드로이드에 의존하지 않는 처리 엔진 (Cohere Transcribe 2 Nano 디코더, 회의록 만들기, WAV 읽기·쓰기).
// 그램(데스크톱 JVM)에서 테스트로 바로 검증할 수 있게 분리했다.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

val ortVersion = "1.32.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { jvmToolchain(17) }

dependencies {
    // 안드로이드 앱은 onnxruntime-android를, 데스크톱 테스트는 onnxruntime(데스크톱)을 쓴다 (같은 ai.onnxruntime API)
    compileOnly("com.microsoft.onnxruntime:onnxruntime:$ortVersion")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$ortVersion")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // 모델 폴더·시험 음성은 -Pnano=... -Pwav=... 로 넘긴다 (없으면 해당 테스트는 건너뜀)
    systemProperty("nano", (project.findProperty("nano") ?: "").toString())
    systemProperty("wav", (project.findProperty("wav") ?: "").toString())
    testLogging { showStandardStreams = true; events("passed", "skipped", "failed") }
}
