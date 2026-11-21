# PhoneAutoPilot 구현 계획서 (확정본)

> **버전**: v1.1 (확정 결정 반영, 2026-11-21)

## 1. 확정 요구사항

| 항목 | 결정 |
|---|---|
| 패키지명 | `com.phoneautopilot` |
| 앱 / 호출어 | 앱 `"오토파일럿"` / 호출어 `"쿼츠"` |
| 플랫폼 | Android 전용 |
| 지원 기기 | Galaxy S24 Ultra 이상 (Snapdragon 8 Gen 3, RAM 12GB 이상) |
| OS | `minSdk 34` (Android 14), `compileSdk` / `targetSdk 36` (또는 공개 SDK 기준 35) |
| 비용 | 100% 무료. 유료 API, 유료 SDK, 클라우드 금지 |
| 실행 위치 | **100% 온디바이스**. `INTERNET` 및 `ACCESS_NETWORK_STATE` 권한 자체를 제거하고 빌드 검사로 강제 |
| R1 정책 모드 | **두 가지 모두 구현**: `즉시 실행 + 5초 실행 취소(ALLOW_WITH_5S_UNDO)`(기본) 및 `매번 확인 받기(ALWAYS_REQUIRE_CONFIRMATION)` — 설정에서 즉시 전환 가능 |
| 대화 기록 보존 기간 | **기본 24시간** (설정에서 끔 / 24시간 / 7일 / 30일 선택) |
| 카카오 자동화 위험 고지 | 사용자 동의 완료 (온보딩에서 고지·동의 내역 DataStore 저장) |
| 개발 도구 | 경량 `android` CLI / SDK Command-line Tools + JDK 21 (Windows ARM64) |
| 핵심 기능 1 | **카카오톡**: 알림 수신·요약(`K1`,`K2`), 알림 답장(`K3`), 접근성 새 메시지/단톡/나와의 채팅/열기/읽기/공유(`K4`~`K9`), 넘기기(`K10`), 업데이트 감지 및 자가 진단(`K11`) |
| 핵심 기능 2 | **캘린더**: 일정 등록·조회·수정·삭제, 반복(RRULE), 종일(UTC), 알림, 충돌 감지, 실행 취소 |
| 핵심 기능 3 | **할 일·알람·타이머**: 암호화 로컬 할 일 DB, 정확한 리마인더, 재부팅 복원, 로컬 캘린더 미러링, 시계 앱 알람·타이머 |

## 2. 아키텍처 요약
- 멀티 모듈 Clean Architecture (`:app`, `:core:*`, `:feature:*`, `:eval`)
- 격리된 `:llm` 프로세스 (`android:process=":llm"`) + AIDL + LiteRT-LM (및 오프라인 결정적 NLU/규칙 폴백)
- `PolicyEngine` 단일 게이트: `R0_READ`, `R1_LOCAL_CREATE`, `R2_LOCAL_MODIFY`, `R3_EXTERNAL_SEND`, `R4_FORBIDDEN`
- 프롬프트 인젝션 방어: 오염(`tainted`) 추적, 도구 없는 요약 전용 LLM 호출, `<untrusted_data>` 격리, 비신뢰 출처 수신자 차단
- 저장소 암호화: SQLCipher + Android Keystore (AES-256-GCM, StrongBox 우선)
- 상세 아키텍처, 모듈 구조, 도메인 모델, 테스트 기준은 마스터 플랜 및 각 ADR 문서를 따른다.
