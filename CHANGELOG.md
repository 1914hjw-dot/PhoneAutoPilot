# Changelog

## [Unreleased]

### Added
- **턴 계측 마커(Phase 1)**: `turn/start`·`turn/stage`·`turn/end`·`turn/metrics`, `llm/generate/start|end`(`ttftMs`·`totalMs`·`outTokens`·`backend` 실측), `engine/state(Ready(name, GPU|CPU|FALLBACK))`, `kakao/step`·`kakao/outcome`. 실기기 로그만으로 어느 단계에서 시간이 사라지는지 판별할 수 있다(본문·연락처 미기록).
- **턴 예산(`TurnBudgets`)**: 생성 20초 경고·**45초 강제 취소**, 도구 실행 25초 제한, 턴 전체 90초 상한을 `AgentOrchestrator`에서 실제로 강제한다. `Code 0`이던 90초 상한이 처음으로 동작한다.
- **채팅 진행 UI**: 입력 즉시 내 말풍선 표시, `생각 중 · n초`/`실행 중 · n초` 경과 표시, `그만` 버튼, 단계별 상태 문구, 진행 중 재전송 차단(단일 턴 보장).
- **테스트**: `FakeLlmEngine` 지연/무한대기 모드, `AgentOrchestratorTest` 4건(생성 예산 취소·경고 문구·도구 예산·사용자 취소), `ChatViewModelTest` 중복 제출·취소, 실기기 `isolatedLlmAidlCancellationKeepsServiceHealthy`.
- **문서**: `ADR-009`, `docs/PROGRESS.md` P12, `docs/TESTING.md` §6.

### Changed
- **AIDL 계약(ADR-009)**: `ILlmService.generate`/`streamGenerate` → `oneway generateAsync(String, ILlmStreamCallback)` + `oneway cancelGenerate(String)`. `LlmService`의 binder 스레드 `runBlocking`을 제거하고 `requestId → Job`으로 추적한다.
- **취소 전파**: 클라이언트 취소·타임아웃 시 `cancelGenerate`가 `:llm`에 전달되고 `LiteRtLmRunner`가 `Conversation.cancelProcess()`를 직접 호출해 네이티브 추론까지 멈춘다. 추론 중에는 유휴 언로드/`onTrimMemory`가 엔진을 닫지 않는다.
- `LlmResponse.ttftMs`가 `totalMs` 복사값이 아니라 실제 첫 토큰 시간으로 기록된다.
- 음성 턴도 확인 카드·되묻기 대기 중에는 후속 응답(`submitFollowUpReply`) 경로로 처리된다.

### Verification
- `./gradlew testDebugUnitTest assembleDebug` **BUILD SUCCESSFUL**: 호스트 35스위트/153테스트 0 실패, `app-debug.apk` 빌드.
- 변경 모듈 `detekt`·`ktlintCheck`·`lintDebug` + `:app:lintDebug`·`:app:verifyNetworkIsolation` 통과. 프로젝트 정책에 따라 전체 27모듈 `check`(release 변형 lint)는 생략.
- 실기기 APK 재현(`§3 판별표`)과 `connectedDebugAndroidTest`는 기기 연결 후 대기.

## [Unreleased] (PR-1: 도구 선택·프롬프트 경량화·판단 측정)

### Added
- **도구 선택기(`ToolSelector`, `core:agent`)**: 결정적 카테고리/키워드로 해당 턴에 필요한 도구 부분집합만 프롬프트에 넣는다. 매칭이 없으면 전체 카탈로그로 안전 폴백하고, 후보가 6개 미만이면 핵심 도구를 보충하며, 여러 계열이 걸리면 합집합을 쓴다. 렌더링에 없는 도구를 모델이 부르면 전체 카탈로그로 수리 재요청 1회(`ADR-008`).
- **`ToolCatalogSchemas.renderToolCatalog(subset)`**: 카탈로그 순서를 유지하는 도구 부분집합 렌더링. `PromptBuilder.buildPlanningPrompt(..., tools = ...)`로 후보 주입, few-shot 예시도 후보에 맞춰 필터링.
- **부정/모호 few-shot 5건**: "날씨", "그거 취소해줘", "회의 준비 챙겨줘", "너 뭐 할 수 있어?", "지난달 매출 정리" + 규칙 6번(도구 목록에 없는 기능은 `respond`로 안내).
- **`KoreanEnumNormalizer`**: `높음→high`, `밀린→overdue`, `단톡→room` 처럼 한국어 enum 표면형을 스키마 선언값으로 정규화해 수리 재요청을 줄인다. 선언되지 않은 값은 그대로 두어 실제 오류는 여전히 수리 대상으로 남긴다.
- **LLM 판단 측정 하네스**: `eval/llm_decision_golden.jsonl`(350건: 기존 315 + 무관/모호/잡담/다중호출/enum 35, 83건은 인자 기대값 포함), `LlmDecisionEvaluator`(의도/인자 정확도, 무도구 케이스 불필요 호출률, 파싱 실패·수리 복구, 카테고리별 리포트), 실기기 `LlmDecisionBenchmarkDeviceTest`(모델 없으면 스킵, 리포트 파일 기록).
- **문서**: `ADR-008`, `docs/PROGRESS.md` P11, `docs/TESTING.md` §3~§5, `eval/reports/tool_selection_eval_report.md`.

### Changed
- `LlmDecisionParser`가 JSON 디코드 직후·스키마 검증 직전에 enum 정규화를 수행한다(생성자에 `KoreanEnumNormalizer` 주입).
- `AgentOrchestrator`가 LLM 계획 단계에서 `ToolSelector` 결과를 프롬프트에 넘기고, 선택 카테고리를 Timber 디버그 로그로 남긴다(메시지 본문·연락처는 남기지 않음).

### Verification
- `./gradlew check testDebugUnitTest assembleDebug` **BUILD SUCCESSFUL**: 35스위트/148테스트 통과(기존 30/128), ktlint·detekt·Android Lint·`verifyNetworkIsolation`·`verifyModuleBoundaries` 통과, `app-debug.apk` 빌드.
- 규칙 경로 NLU 골든 315/315(100%) 유지, 도구 선택 골든 기대 도구 recall 304/304(100%)·평균 후보 8.1/20·프롬프트 토큰 −45.3%.
- 실기기 Gemma 실측은 모델 가중치 설치 후 `LlmDecisionBenchmarkDeviceTest`로 대기.

## [1.0.0] - 2026-11-22

### Added
- **27개 모듈 클린 아키텍처**: `:app`, `:core:*` 17개, `:feature:*` 9개 구성 및 `verifyModuleBoundaries` 빌드 경계 강제.
- **100% 오프라인 보안 보장**: `INTERNET`·`ACCESS_NETWORK_STATE` 매니페스트 제거(`tools:node="remove"`), `verifyNoNetworkPermission` Gradle 검증 태스크, `Redactor` 로그 마스킹, `FLAG_SECURE` 제어, Android Keystore + SQLCipher Room 암호화 DB, `TtlCleanupWorker`(기본 24시간 TTL) 및 암호화 키 완전 삭제.
- **온디바이스 LLM 런타임 (`:llm` 격리 프로세스)**: AIDL 통신 기반 `LiteRtLmRunner` (`litertlm-android:0.19.1` GPU/CPU 폴백) + 무가중치 환경용 `DeterministicLocalFallback`, `ModelManager` SAF 가져오기/SHA-256 무결성 검증.
- **결정적 한국어 NLU & 에이전트 코어**: `KoreanTimeParser`(460/460 통과), `KoreanNameMatcher`(자모/초성/호칭/별칭), `FastPathRouter`, `ConfirmReplyClassifier`, `AgentOrchestrator`(`dependsOn` 치환, 다단계/오염 상태 머신), `PolicyEngine`(`R1` 즉시 실행+5초 취소 / 매번 확인 듀얼 모드, `BlocklistRegistry`), `UndoManager`.
- **로컬 기능 & 카카오톡 자동화**: 기기 캘린더(생성/조회/수정/삭제/충돌감지/RRULE), 로컬 할 일(알림/부팅 복구/캘린더 미러링), 알람·타이머·앱 열기, 카카오톡 알림 파서/즉시 답장(`RemoteInput`) + 접근성 상태 머신(`K4~K11` 셀프 체크 및 안전 넘기기 Handoff).
- **음성 호출("쿼츠") & UX**: 9단계 온보딩 위저드, 4탭 메인 UI, 플로팅 어시스턴트 오버레이, `VoiceInteractionService`(측면 버튼), Quick Settings 타일, Glance 홈 위젯, 선택형 `"쿼츠"` 웨이크워드 서비스.
- **검증 완료**: `ktlintFormat`, `check`, `testDebugUnitTest`(27개 스위트 118/118 통과), `:app:connectedDebugAndroidTest`(Galaxy S24 Ultra `SM-S928N` 실기기 7/7 통과 — SQLCipher DB·StrongBox·`:llm` AIDL·DataStore·무네트워크·`AgentOrchestrator`+`TaskTools` 듀얼 R1·24시간 TTL 정리·접근성 `com.kakao.talk` 범위), NLU 골든셋 315건(의도/인자/카톡 추출 100%), 프롬프트 인젝션 코퍼스 110건(우회 0건), Debug/Release(R8, `aapt2` 검증) APK 빌드 및 실기기 `installDebug` 설치 완료.
