# ADR-006: 한국어 오프라인 ASR·TTS 및 호출어 "쿼츠"

- **상태**: 확정
- **날짜**: 2026-11-21

## 배경
100% 오프라인·무료 조건을 만족하는 한국어 음성 인식·합성과 선택형 호출어("쿼츠") 감지가 필요하다.

## 결정
- `AsrEngine`과 `TtsEngine`, `WakeWordDetector`를 인터페이스(`core:voice`)로 추상화한다.
- ASR 기본 구현: Android 14+ 온디바이스 `SpeechRecognizer.createOnDeviceSpeechRecognizer()`를 우선 사용하고, 오프라인 팩 미설치·미지원 시 플러그인 가능한 `SherpaOnnxAsrAdapter`(외부 ONNX 모델 파일 임포트 지원) 또는 텍스트 수정 모드로 폴백한다.
- 끝점 검출(VAD): 무음 0.8초 감지 시 발화 종료(최대 15초).
- TTS 기본 구현: Android `TextToSpeech` (`Locale.KOREAN`, 오프라인 음성 우선 확인).
- 웨이크워드 `"쿼츠"`: 배터리를 아끼기 위해 기본 꺼짐(Opt-in). 활성화 시 `FOREGROUND_SERVICE_MICROPHONE` 포그라운드 서비스 + 저전력 음향 에너지/음소 패턴 감지기(또는 sherpa-onnx KWS 모델 파일 연결)로 동작한다.
