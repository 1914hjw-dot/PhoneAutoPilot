# PhoneAutoPilot 테스트 가이드 (`docs/TESTING.md`)

## 1. 전체 검증 명령

```powershell
# 1) 네트워크 권한 0건 검사 + ktlint/detekt/Android Lint
.\gradlew.bat check

# 2) 전체 JVM 단위 테스트 (시간 파서 400+, NLU 골든 300+, 인젝션 100+, 정책, 상태머신, 카카오 파서)
.\gradlew.bat testDebugUnitTest

# 3) 디버그 & 릴리스 APK 빌드
.\gradlew.bat assembleDebug assembleRelease

# 4) 실기기 계측 테스트 (S24 Ultra 연결 시)
.\gradlew.bat connectedDebugAndroidTest
```

## 2. 카카오 E2E 안전 수칙
- 기본 E2E 대상은 **"나와의 채팅"**입니다.
- 테스트 메시지에는 반드시 `[APTEST]` 접두어와 타임스탬프를 붙입니다.
- 친구/단톡 테스트는 `local.properties`에 명시한 `kakao.test.friend`, `kakao.test.room` 대상에만 실행합니다.

## 3. 규칙 경로 NLU 골든 (기존)
- 데이터: `eval/nlu_golden.jsonl` (315건)
- 채점: `NluGoldenEvaluationTest` — `FastPathRouter`/`DeterministicLocalFallback` 기준. **모델 판단 점수가 아님**에 주의.
- 리포트: `eval/reports/nlu_eval_report.md` (테스트가 매 실행마다 갱신)

## 4. 도구 선택 골든 (PR-1)
- 채점: `ToolSelectionGoldenTest` — `eval/llm_decision_golden.jsonl`의 350건에 대해 `ToolSelector`가 기대 도구를 포함하는지(recall 100%), 후보 도구 수, 프롬프트 토큰 절감률을 잰다.
- 리포트: `eval/reports/tool_selection_eval_report.md` (테스트가 매 실행마다 갱신)
- 기준선 실패 조건: 기대 도구 누락 1건 이상, 평균 후보 도구 10개 초과, 토큰 절감률 30% 미만.

## 5. 실모델 LLM 판단 측정 (PR-1, 실기기 필요)
목적: `LlmDecision -> 파싱 -> 도구 선택` 경로를 **실제 Gemma 모델**로 채점한다(규칙 경로 점수와 분리).

```powershell
# 모델 가중치를 앱에 설치한 뒤, S24 Ultra 연결 상태에서:
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=com.phoneautopilot.LlmDecisionBenchmarkDeviceTest

# 전체 350건(기본은 카테고리 라운드로빈 60건):
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=com.phoneautopilot.LlmDecisionBenchmarkDeviceTest `
  -Pandroid.testInstrumentationRunnerArguments.llmEvalLimit=350
```
- 골든셋은 `app/build.gradle.kts`의 `androidTest` assets(`eval/`)로 APK에 포함된다(배포 APK에는 미포함).
- 결과 리포트: `/sdcard/Android/data/com.phoneautopilot(.debug)/files/llm_decision_eval_report.md`
  ```powershell
  adb pull /sdcard/Android/data/com.phoneautopilot.debug/files/llm_decision_eval_report.md eval/reports/
  ```
- 모델 가중치가 없으면 테스트는 `Assume`으로 **스킵**된다(실패 아님). 스킵 후에는 반드시 원인을 기록한다.
- 지표: 의도 정확도, 인자 정확도(기대 인자가 있는 83건), 무도구 케이스(35건) 불필요 도구 호출률, 파싱 실패율, 수리 복구 수, 평균 프롬프트 토큰/후보 도구 수.
- 골든셋을 수정할 때: `LlmDecisionGoldenSetTest`가 데이터 정합성(중복 ID, 카탈로그에 없는 도구, 선언되지 않은 인자/enum 값, 완벽 결정 100% 채점)을 검증하므로 먼저 이 테스트를 통과시킨다.

## 6. 턴 상한·취소·계측 (Phase 1, P12)
- 호스트: `AgentOrchestratorTest`의 `FakeLlmEngine` 지연/무한대기 케이스가 (a) 생성 예산 초과 시 취소·`GENERATION_TIMEOUT` (b) 20초 경고 상태 문구 (c) 도구 예산 초과 시 안전 실패 (d) 사용자 취소 시 `CANCELLED` 복귀를 검증한다. `ChatViewModelTest`가 중복 제출 무시와 취소 후 IDLE 복귀를 검증한다.
- 실기기: `AutoPilotDeviceSmokeTest.isolatedLlmAidlCancellationKeepsServiceHealthy` — AIDL 취소 후에도 `:llm`이 다음 요청을 정상 처리하는지 확인한다.
- 수집 명령(실기기 1회 재현):
  ```powershell
  adb logcat -c; adb logcat -v time | Select-String "turn/|llm/generate|engine/state|kakao/"
  ```
- 판별: `llm/generate/start`만 있고 `end`가 45초간 없으면 생성 지연, `turn/stage LLM_PLANNING`에서 멈추면 `:llm` 대기, `engine/state Ready(…, CPU)`면 조용한 CPU 폴백, `kakao/step find:* hit=miss`가 반복되면 셀렉터 불일치다.
