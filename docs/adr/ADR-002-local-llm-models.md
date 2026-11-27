# ADR-002: 온디바이스 무료 LLM 모델 및 라이선스 정책

- **상태**: 개정됨 ([ADR-007](ADR-007-in-app-model-download.md) 참조 — 기본 모델 E2B 전환 및 앱 내 HTTPS 자동 다운로드)
- **날짜**: 2026-11-21 (2026-11-27 ADR-007로 개정)

## 배경
클라우드 API·유료 SDK 없이 S24 Ultra(RAM 12GB, Snapdragon 8 Gen 3)에서 무료로 실행 가능한 한국어 지원 로컬 LLM이 필요하다.

## 결정
- **기본 모델** *(ADR-007 반영)*: Google `litert-community/gemma-4-E2B-it-litert-lm` (`.litertlm`, 약 2.59GB, 2/4/8비트 혼합 모바일 양자화, 32K 컨텍스트) — 안정성·속도·발열·배터리 균형 최우선.
- **고정밀 선택 옵션**: `litert-community/gemma-4-E4B-it-litert-lm` (`.litertlm`, 약 3.66GB).
- 모델 파일은 APK에 포함하지 않고, 앱 내 원클릭 HTTPS 다운로드(`huggingface.co` / `*.hf.co` 화이트리스트 전용, [ADR-007](ADR-007-in-app-model-download.md)) 또는 SAF 파일 선택기/`adb push`로 앱 전용 외부 디렉터리(`Android/data/com.phoneautopilot/files/models/`)에 저장한다.
- 모델 가중치 미설치 상태에서도 FastPath + 결정적 한국어 NLU 폴백으로 기본 캘린더·할 일·알람·카톡 알림 읽기 기능이 동작하도록 설계한다.

## 결과
- APK 크기가 80MB 이하로 유지되며 유료 과금이나 추론 시 네트워크 의존성이 전혀 없다.
