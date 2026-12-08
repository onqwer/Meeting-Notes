# 회의록 폴드 (안드로이드)

폴드 한 대로 **녹음 → 화자 나누기 → 음성인식 → 회의록**까지 끝내는 앱입니다.
서버·인터넷 없이 폰 안에서만 처리하며, 모든 모델은 무료 오픈소스입니다 (처음 한 번 받을 때만 인터넷 사용).

| 단계 | 사용 모델 | 비고 |
|---|---|---|
| 음성인식 (기본) | Cohere Transcribe 2 Nano (450M, ONNX int8) | onnxruntime-android로 직접 실행 |
| 음성인식 (빠름) | sherpa-onnx 한국어 Zipformer | 매우 빠르지만 오인식이 더 많음 |
| 화자분리 | pyannote segmentation 3.0 + 3D-Speaker CAM++ | sherpa-onnx |
| 회의록 | 규칙 기반 (LLM 없음) | 결정 사항·할 일·질문 후보 + 화자별 대화록 |

그램 CPU 측정 (33.8초 한국어 음성): Nano 3.3초, Zipformer 0.9초, 화자분리 3.0초. 폴드 실측은 아직 없음.

## 쓰는 법

1. APK를 폴드에 설치합니다 (출처를 알 수 없는 앱 설치 허용 필요).
2. 처음 열면 **받기**로 모델(약 760MB)을 받습니다. 와이파이 권장.
3. **새 회의 녹음** → 녹음 끝 → **회의록 만들기** (참석 인원을 고르면 화자 나누기가 정확해짐).
4. 완료되면 **화자 이름·제목** 탭에서 이름을 넣고, 오른쪽 위 공유로 `.md` 회의록을 보냅니다.
5. 삼성 녹음 앱 등의 파일은 **녹음 파일 가져오기** 또는 녹음 앱에서 **공유 → 회의록 폴드**.

## 구조

- `engine/` — 안드로이드와 무관한 Kotlin 모듈: `CohereNano` (전처리·인코더·KV 캐시 디코더, 탐욕적 디코딩), `Segments`, `Minutes`, `Wav`.
  데스크톱에서 테스트 가능: `gradlew :engine:test -Pnano=<모델폴더> -Pwav=<wav>`
- `app/` — 녹음(`RecorderService`, 16kHz WAV, 화면 꺼도 계속), 작업 대기열(`WorkService`: 모델 받기·가져오기·처리),
  `Pipeline` (화자분리 → 구간 정리 → 음성인식 → 회의록), `AudioImport` (m4a 등 → 16kHz WAV), Compose 화면.
- sherpa-onnx는 onnxruntime을 정적으로 묶은 AAR을 써서 onnxruntime-android와 겹치지 않게 했습니다 (빌드 때 자동으로 받음).

## 그램에서 빌드

JDK 17, Android SDK(platform 35, build-tools 35)가 `C:\Users\jtkim\Android`에 있습니다.

```powershell
$env:JAVA_HOME = (Get-ChildItem C:\Users\jtkim\Android\jdk -Directory)[0].FullName
cd android
.\gradlew.bat :app:assembleRelease
```

결과: `app/build/outputs/apk/release/app-release.apk` (디버그 키로 서명된 개인 설치용).
