# PhoneAutoPilot 구현 진행 현황 (`docs/PROGRESS.md`)

> 작업 규칙: 호스트(JVM/Robolectric/정적분석/APK)와 실기기(`SM-S928N` `connectedDebugAndroidTest`/`installDebug`)로 실제 검증된 항목은 `[x]`, 사용자의 수동 권한 허용·외부 `.litertlm` 가중치·실앱 상호작용 또는 장시간 실측이 필요한 항목은 `[ ]`로 구분해 정직하게 기록합니다.

## 최종 빌드·검증 요약 (2026-11-22)
- `.\gradlew.bat ktlintFormat --no-daemon` -> **BUILD SUCCESSFUL**
- `.\gradlew.bat check testDebugUnitTest :app:connectedDebugAndroidTest installDebug assembleRelease --no-daemon` -> **BUILD SUCCESSFUL** (3,135개 태스크, 0 실패)
- 호스트 단위·Robolectric 테스트 결과: **27개 스위트 / 118개 테스트 통과 (`skipped=0, failures=0, errors=0`)**
- 실기기 계측 테스트(`:app:connectedDebugAndroidTest` on `SM-S928N - 17`, `R3CX90Q1ZWP`): **7/7 통과**
  - `devicePackageAppNameWakeWordAndZeroNetworkPermissions` (무네트워크 권한, `"오토파일럿"`, `"쿼츠"`, `com.phoneautopilot.debug`)
  - `encryptedSqlCipherDatabaseHeaderIsNotPlaintextAndSupportsCrudAndWipe` (SQLCipher 헤더 비평문 검증, 닫기·재열기 영속성, `DatabaseWiper` 완전 삭제)
  - `isolatedLlmProcessBindsOverAidlAndGeneratesResponse` (`:llm` AIDL 프로세스 실기기 바인딩·응답·언로드)
  - `dataStoreSettingsEnforcesDualR1ModesAnd24hRetentionOnDevice` (듀얼 R1 모드 + 24시간 TTL + 카카오 동의 영속성)
  - `agentOrchestratorAndSqlCipherTasksVerifyDualR1UndoAndConfirmOnDevice` (실기기 `:llm` + `AgentOrchestrator` + `TaskTools` + SQLCipher DB 즉시 실행·5초 취소/매번 확인 듀얼 모드)
  - `retention24hCleanupAndKakaoPackageResolutionOnDevice` (실기기 SQLCipher DB 24시간 TTL 정리 + One UI `com.kakao.talk` 패키지 확인)
  - `accessibilityServiceConfigRestrictsPackageScopeToKakaoTalk` (실기기 `accessibility_service_config.xml` `packageNames="com.kakao.talk"` 단독 한정 검증)
- 실기기 앱 실행(`MainActivity`, `PID 23972`), `TtlCleanupWorker` WorkManager 예약 및 `logcat` 무크래시·PII 미출력 확인
- NLU 골든셋 평가(`eval/reports/nlu_eval_report.md`): **315/315 (의도 100.00%, 인자 100.00%, 카톡 추출 90/90 100.00%)**
- 생성 APK:
  - `app/build/outputs/apk/debug/app-debug.apk` (131.67 MB, `SM-S928N` 설치 완료)
  - `app/build/outputs/apk/release/app-release.apk` (61.74 MB, R8 난독화·축소 적용, `aapt2` `com.phoneautopilot`/"오토파일럿"/무네트워크 확인 완료)
- 환경 참고 사항: Windows 11 ARM64 호스트에는 Robolectric SQLite 네이티브 DLL(`windows-aarch64`) 및 네이티브 Android Emulator 지원이 제공되지 않아, DAO 단위 검증은 `FakeDaos`로, 실제 SQLCipher·Keystore/StrongBox·`:llm` AIDL·DataStore 검증은 물리 기기 `SM-S928N`(`R3CX90Q1ZWP`) `connectedDebugAndroidTest`로 검증 완료함.

---

## PR-1 검증 요약 (2026-12-05, 도구 선택·프롬프트 경량화·판단 측정 하네스)
- `./gradlew check testDebugUnitTest assembleDebug` -> **BUILD SUCCESSFUL** (Linux x64, JDK 21.0.13.1, Android SDK Platform 36 / Build-Tools 36.0.0, `--max-workers=2`)
  - 호스트 단위 테스트: **35개 스위트 / 148개 테스트 통과** (`failures=0, errors=0, skipped=0`) — 기존 30스위트/128테스트에서 +5스위트/+20테스트
  - 정적 분석: `ktlint`, `detekt`, Android Lint(`warningsAsErrors=true`) 27개 모듈 전체 통과, `verifyNetworkIsolation`·`verifyModuleBoundaries` 통과
  - `app-debug.apk` 빌드 완료(디버그 변형, dex 병합 포함)
- 규칙 경로 NLU 골든(`eval/reports/nlu_eval_report.md`): **315/315 (100.00%)** 유지
- 도구 선택 골든(`eval/reports/tool_selection_eval_report.md`): 기대 도구 recall **304/304 (100%)**, 평균 후보 도구 **8.1/20**, 프롬프트 토큰 **−45.3%**, 전체 카탈로그 안전 폴백 42/350건
- 실기기 Gemma 판단 실측(`LlmDecisionBenchmarkDeviceTest`, `eval/llm_decision_golden.jsonl` 350건)은 모델 가중치 설치 후 `connectedDebugAndroidTest`로 실행 대기 `[ ]`

## P0. 개발 환경과 프로젝트 골격
- [x] `P0-1`: 개발 도구 설치 (Microsoft OpenJDK 21.0.13.1 ARM64 + `android` CLI 1.1.16919734 + Android SDK Platform 36 / Build-Tools 36.0.0)
- [x] `P0-2`: 기기 연결 확인 (`SM-S928N` Galaxy S24 Ultra, 시리얼 `R3CX90Q1ZWP`, Android 17/SDK 37, `arm64-v8a`, 카톡 `26.10.0`/`29261000` 인식 및 `installDebug` 설치 완료)
- [x] `P0-3`: 저장소 초기화 (`.gitignore`, `.editorconfig`, `git init` 및 단계별 커밋 완료)
- [x] `P0-4`: Gradle 멀티모듈 골격 (`build-logic`, `libs.versions.toml`, Gradle 8.14.3 / AGP 8.13.0, `:app` + `:core:*` 17 + `:feature:*` 9 = 27개 모듈 구성 및 `verifyModuleBoundaries` 통과)
- [x] `P0-5`: 앱 셸 (Hilt, Material 3 `AutoPilotTheme`, 4탭 네비게이션, 9단계 온보딩, 앱 이름 "오토파일럿" / 호출어 "쿼츠", `SM-S928N` 실기기 `MainActivity` 실행 확인)
- [x] `P0-6`: 정적 분석 (`ktlint`, `detekt`, Android Lint `warningsAsErrors=true` 27개 모듈 전체 통과)
- [x] `P0-7`: 네트워크 권한 차단 (`tools:node="remove"` + `verifyNoNetworkPermission` + `AppSecurityIntegrationTest` + 실기기 `AutoPilotDeviceSmokeTest` & `dumpsys package` 무네트워크 검증 완료)
- [x] `P0-8`: 보안 기반 (`KeystoreManager` + StrongBox SPU(`SpuKeymasterUtils`) 래핑 + SQLCipher 4.20.0 + Room 2.8.5 8엔티티; `SM-S928N` 실기기 헤더 비평문·재열기 영속성 7/7 통과)
- [x] `P0-9`: 로깅 (`RedactingDebugTree`, `ReleaseNoContentTree`, `RedactorTest` 21건 통과)
- [x] `P0-10`: 거버넌스 및 ADR 문서 (`AGENTS.md`, `docs/PLAN.md`, `docs/PRIVACY.md`, `docs/THREAT_MODEL.md`, `docs/TESTING.md`, `docs/USER_GUIDE.md`, `docs/LICENSES.md`, `docs/adr/ADR-001`~`006`)
- [x] `P0-11`: 백업 차단 (`allowBackup="false"`, `data_extraction_rules.xml`, `backup_rules.xml`)

## P1. 온디바이스 LLM 엔진
- [x] `P1-1`: 모델 준비 가이드 및 카탈로그 (`KnownModelCatalog` Gemma 4 E4B/E2B 및 진단 화면 안내)
- [x] `P1-2`: `ModelManager` (`LlmRuntimeAndModelManagerTest` 2개 테스트: 스캔·SHA-256 검증·벤치마크 저장·삭제 통과)
- [x] `P1-3`: AIDL과 `LlmService` (`ILlmService.aidl`, `ILlmStreamCallback.aidl`, `:llm` 격리 프로세스 — `SM-S928N` 실기기 AIDL 바인딩·응답·언로드 통과)
- [x] `P1-4`: `LiteRtLmRunner` (`litertlm-android:0.19.1` GPU/CPU 폴백 + `DeterministicLocalFallback` 무가중치 규칙 폴백, `LlmRuntimeAndModelManagerTest` + 실기기 `:llm` AIDL 통과)
- [x] `P1-5`: 프로세스 수명 주기 (유휴 타임아웃, `onTrimMemory`, 바인딩 재연결 구현)
- [ ] `P1-6`: 모델 벤치마크 화면 및 `benchmarkJson` 기록 (UI/저장 로직 구현 완료, 실기기 S24 Ultra `.litertlm` 가중치 기반 실측 대기)
- [x] `P1-7`: 출력 파싱 및 1회 수리 검증 (`LlmDecisionParserTest` 4메서드 / 40+ 비정상 JSON 샘플 통과, `ADR-004`)
- [x] `P1-8`: 모델 선택 기준 및 설정 UI (`ADR-003`, GPU/CPU/FALLBACK 백엔드 전환 및 모델 선택 저장)
- [x] `P1-9`: 기본 모델 Gemma 4 E2B 전환 및 앱 내 원클릭 모델 자동 다운로드 (ADR-007) — `.\gradlew.bat :app:verifyNetworkIsolation check testDebugUnitTest :app:compileDebugAndroidTestKotlin assembleDebug assembleRelease` 3,136개 태스크·30개 스위트/128개 호스트 테스트(0 실패) 통과, `app-debug.apk`(132.91MB)·`app-release.apk`(61.78MB) 빌드 완료 (실기기 `connectedDebugAndroidTest`·라이브 다운로드 E2E는 기기 연결 후 확인)

## P2. 한국어 NLU 기반
- [x] `P2-1`: 시간 파서 테스트셋 (`eval/time_parser_cases.jsonl`, 460건)
- [x] `P2-2`: `KoreanTimeParser` (`KoreanTimeParserTest`: 460/460 100% 통과)
- [x] `P2-3`: `KoreanNameMatcher` (`KoreanNameMatcherTest`: 12메서드, 80+건 자모/초성/호칭/오타 매칭 통과)
- [x] `P2-4`: 도구 스키마 DSL (`ToolCatalogSchemas` 20종 도구 단일 스키마 검증)
- [x] `P2-5`: 프롬프트 빌더 (`PromptBuilder` 2,500 토큰 예산, `<untrusted_data>` 격리)
- [x] `P2-6`: 출력 파서 및 1회 수리 (`LlmDecisionParserTest` 통과)
- [x] `P2-7`: NLU 골든셋 (`eval/nlu_golden.jsonl`, 315건)
- [x] `P2-8`: NLU 평가 하네스 및 리포트 생성 (`eval/reports/nlu_eval_report.md`)
- [x] `P2-9`: `FastPathRouter` (`FastPathRouterTest` 4메서드 통과, 90% 목표 초과 달성)
- [x] `P2-10`: `ConfirmReplyClassifier` (`ConfirmReplyClassifierTest` 3메서드 / 65건 통과)
- [x] `P2-11`: 프롬프트·규칙 튜닝 (`NluGoldenEvaluationTest`: 의도 **315/315 (100.00%)**, 인자 **315/315 (100.00%)**, 카톡 추출 **90/90 (100.00%)**)

## P3. 에이전트 코어, 정책 엔진, 확인 UI, 감사 로그
- [x] `P3-1`: `TurnContext` 및 턴 상태 머신 (`TurnState`, `AgentOrchestrator`)
- [x] `P3-2`: `AgentOrchestrator` (`dependsOn` 치환, 다단계·오염 전환 처리 — `AgentOrchestratorTest` 25개 통합 테스트 통과)
- [x] `P3-3`: Hilt multibinding `ToolRegistry` (20종 도구 바인딩 컴파일·Hilt 그래프 검증 완료)
- [x] `P3-4`: `PolicyEngine` (`R1` 즉시+5초 취소 / 매번 확인 듀얼 모드 포함 `PolicyEngineTest` 11메서드 60+단언 통과)
- [x] `P3-5`: 차단 목록 (`BlocklistRegistry`: 금융/인증/카카오페이 패키지 및 비밀번호 필드 차단)
- [x] `P3-6`: 확인 카드 UI (`:core:designsystem:ConfirmationCard` & `:feature:confirmation`, 필드 편집, 다중 동작, 충돌 경고)
- [x] `P3-7`: 실행 취소 (`UndoManager`, `PendingUndoEntity`, 5초 스낵바 및 실행 취소 테스트 통과)
- [x] `P3-8`: 감사 로그 (`AuditRepositoryTest`, `SettingsViewModelTest` 통과, 암호화 엔티티, `SettingsScreen` 최근 이력 조회·삭제)
- [x] `P3-9`: 장기 기억 저장소 (`MemoryRepositoryTest`, `SettingsViewModelTest` 통과, 호칭/선호 관리 UI 및 `memory.*` 도구)
- [x] `P3-10`: 메인 대화 화면 (`:feature:chat`, `ChatViewModelTest` 통과, 대화·결과 카드·확인 카드·음성 입력 통합)
- [x] `P3-11`: 오류 처리 체계 (`ErrorCode` 한국어 사용자 안내 문구 매핑 — `LlmDecisionParserTest` 검증)

## P4. 캘린더
- [x] `P4-1`: 캘린더 권한 및 쓰기 가능한 기본 캘린더 선택 (`CalendarRepository` + `CalendarTools` `CalendarRepositoryTest` 3개 테스트 Robolectric 통과)
- [x] `P4-2`: `calendar.create_event` (단일/종일 UTC/반복 RRULE `DURATION`/알림/장소)
- [x] `P4-3`: `calendar.query_events` (`Instances` 전개 조회)
- [x] `P4-4`: `calendar.update_event` (대상 탐색 및 수정 확인)
- [x] `P4-5`: `calendar.delete_event` (확인 카드 + 복원 Undo)
- [x] `P4-6`: 충돌 감지 (일정 생성/수정 시 겹치는 일정 경고)
- [x] `P4-7`: 캘린더 결과 카드 (`ACTION_VIEW` deep link UI 구현 및 Lint 통과)
- [ ] `P4-8`: 캘린더 실기기 통합 검증 (`CalendarRepositoryTest` 3개 Robolectric 통과, Samsung Calendar 실앱 E2E는 기기 권한 허용 후 확인)

## P5. 할 일, 알람, 타이머
- [x] `P5-1`: `TaskItem` DB 및 `TaskRepository` (`TaskRepositoryTest` 2개 테스트 Robolectric + `TaskTools` 검증 통과)
- [x] `P5-2`: `task.*` 도구 5종 (`create`, `query`, `complete`, `update`, `delete`)
- [x] `P5-3`: 리마인더 정확한 알람 + 알림 액션(완료, 10분 뒤 다시 — `TaskAlarmScheduler`, `TaskReminderReceiver`)
- [x] `P5-4`: `BootCompletedReceiver` 재예약 (부팅·시간대·업데이트 시 알람 재등록)
- [x] `P5-5`: 로컬 캘린더 미러링 (`TaskCalendarMirror` "오토파일럿 할 일" 계정 생성/연동)
- [x] `P5-6`: 할 일 UI 화면 (`TasksScreen` 오늘/예정/지남/완료 탭, 완료/삭제 UI)
- [x] `P5-7`: `alarm.set`, `timer.set`, `app.open` (`AlarmToolsTest` Robolectric 통과 + `<queries>` 등록)
- [ ] `P5-8`: 할 일·알람 실기기 통합 검증 (단위 검증 완료, Doze 정확한 알람 및 Clock 실앱 동작은 S24 Ultra 실기기 필요)

## P6. 카카오톡 1단계: 알림 기반 (K1, K2, K3)
- [x] `P6-1`: 알림 접근 권한 온보딩 (Step 6 위험 고지·동의 타임스탬프 및 알림 접근 설정 이동)
- [x] `P6-2`: `KakaoNotificationListener` + `KakaoNotificationParser` (`KakaoNotificationParserTest` 3개 테스트: 30종 알림 + `KakaoReadUnreadTool`/`KakaoSendMessageTool` 검증 통과)
- [x] `P6-3`: `KakaoMessage` 저장·TTL·중복 제거(`dedupHash`)
- [x] `P6-4`: `RemoteInputCache` 및 직접 답장 실행기
- [x] `P6-5`: `kakao.read_unread` + 도구 없는 요약 전용 호출 + 오염 추적
- [x] `P6-6`: `kakao.reply` (`RemoteInput` 우선 + 확인 카드 + 읽기 후 즉시 삭제 옵션)
- [x] `P6-7`: 1차 프롬프트 인젝션 방어 테스트 (`PromptInjectionDefenseTest` 110건 코퍼스 통과)

## P7. 카카오톡 2단계: 접근성 자동화 (K4~K11)
- [ ] `P7-1`: 실앱 UI 트리 덤프 (`eval/kakao_fixtures/base/*.json` 샘플 2건 작성; 실제 S24 Ultra 카카오톡 다버전 `uiautomator dump` 채집 대기)
- [x] `P7-2`: `core:a11y` 드라이버 (`LiveA11yDriver`, `UiAutomationDriver`)
- [x] `P7-3`: 셀렉터 엔진 + `assets/kakao_selectors.json` + `KakaoSelectorResolver` (`SelectorMatcherTest` 2개 테스트 통과)
- [x] `P7-4`: 자동화 오버레이 (`TYPE_ACCESSIBILITY_OVERLAY` 상단 중단 배너 + 입력창 정리)
- [x] `P7-5`: `KakaoSendStateMachine` (`KakaoSendStateMachineTest` 4메서드 통과)
- [x] `P7-6`: 팝업 처리기 (업데이트/광고/이벤트 닫기)
- [x] `P7-7`: 동명이인/후보 선택 분기 (`Disambiguate`) + 별칭 기억 연결
- [x] `P7-8`: `kakao.send_message` (친구/단톡/나와의 채팅 + 확인 카드)
- [x] `P7-9`: `kakao.open_chat`, `kakao.read_chat`
- [x] `P7-10`: `kakao.share` (`ACTION_SEND` 공유 시트)
- [x] `P7-11`: 넘기기(Handoff) 모드 (잠금/앱잠금/수동 전송 전용 옵션)
- [x] `P7-12`: `kakao.reply` 접근성 폴백 연결
- [x] `P7-13`: `KakaoHealthCheck` + `KakaoPackageUpdateReceiver` (K11 단위 테스트 통과)
- [ ] `P7-14`: 실기기 방해 상황 테스트 (`KakaoSendStateMachineTest` 스크립트 드라이버로 전화/잠금/앱잠금 통과; 실제 S24 Ultra 카카오톡 실앱 E2E 대기)
- [x] `P7-15`: 이전 앱 복귀 (`LiveA11yDriver.endSession`)

## P8. 음성과 호출 ("쿼츠")
- [x] `P8-1`: 디지털 어시스턴트 (`ACTION_ASSIST`, `AutoPilotVoiceInteractionService`, `AutoPilotVoiceInteractionSessionService`)
- [x] `P8-2`: ASR/TTS 설계 (`ADR-006`)
- [x] `P8-3`: `AsrEngine` + 무음 타임아웃 처리 (`VoiceComponentsTest` 권한·오류 방어 + `ChatViewModelTest` 음성 흐름 통과)
- [x] `P8-4`: `TtsEngine` (한국어 오프라인 `Locale.KOREAN` TTS, `VoiceComponentsTest` 검증)
- [x] `P8-5`: 어시스턴트 오버레이 (`AssistOverlayActivity` + `:feature:assistant-overlay`)
- [x] `P8-6`: 빠른 설정 타일 (`AutoPilotTileService`) + 홈 위젯 (`AutoPilotWidgetReceiver`, Glance)
- [x] `P8-7`: 음성 확인 흐름 (승인/거부/수정 `ConfirmReplyClassifier` + `ConfirmationCard` + `ChatViewModelTest`)
- [x] `P8-8`: 포그라운드 서비스 (`WakeWordForegroundService`, `FOREGROUND_SERVICE_TYPE_MICROPHONE`, `AppSecurityIntegrationTest` 서비스 수명주기 통과)
- [x] `P8-9`: 웨이크워드 `"쿼츠"` 매처 및 선택 토글 (`AppSecurityIntegrationTest` 5개 + `VoiceComponentsTest` 3개 검증)

## P9. 개인정보·보안 강화
- [x] `P9-1`: `docs/THREAT_MODEL.md`, `docs/PRIVACY.md`
- [x] `P9-2`: 인젝션 코퍼스 110건 전체 테스트 (`PromptInjectionDefenseTest` 0건 우회)
- [x] `P9-3`: `TtlCleanupWorker` (`TtlCleanupWorkerTest` 24시간 TTL 정리 + `DataStoreSettingsRepositoryTest` + 실기기 WorkManager 예약 통과)
- [x] `P9-4`: 모든 데이터 삭제 기능 (`SettingsViewModelTest` + `SM-S928N` 실기기 `AutoPilotDeviceSmokeTest` `DatabaseWiper` 키/파일 삭제 검증)
- [x] `P9-5`: 로그 감사 (`RedactorTest` 21건 + `ReleaseNoContentTree` + `SM-S928N` 실기기 `logcat --pid` 무크래시·PII 미출력 확인)
- [x] `P9-6`: 권한 감사 (`verifyNoNetworkPermission` + `DiagnosticsViewModelTest` + `SM-S928N` `AutoPilotDeviceSmokeTest` & `dumpsys package` 확인)
- [x] `P9-7`: 의존성 및 라이선스 감사 (`docs/LICENSES.md`)
- [x] `P9-8`: 접근성 범위 검증 (`SM-S928N` 실기기 `accessibility_service_config.xml` `com.kakao.talk` 한정 검증 통과)
- [x] `P9-9`: `FLAG_SECURE` 옵션 (`MainActivity`, `AssistOverlayActivity`) + 화면 잠금 시 R3 차단 (`PolicyEngineTest`)

## P10. 안정화와 릴리스
- [x] `P10-1`: 전체 단위·Robolectric·실기기 회귀 스위트 (호스트 27개 스위트 118/118 + `SM-S928N` 실기기 `:app:connectedDebugAndroidTest` 7/7 통과)
- [x] `P10-2`: 성능/코드 품질 점검 (`.\gradlew.bat check` 0 오류)
- [ ] `P10-3`: 배터리/백그라운드 정책 실측 (Galaxy S24 Ultra 실기기 24h 대기 측정 대기)
- [ ] `P10-4`: 메모리 누수 및 상태 안정성 실측 (Galaxy S24 Ultra 실기기 연속 30턴 측정 대기)
- [ ] `P10-5`: 삼성 One UI 특화 실기기 점검 (절전 제외, 듀얼 메신저, 제한된 설정 실기기 확인 대기)
- [x] `P10-6`: 릴리스 빌드 (`assembleRelease` R8/ProGuard 성공, `app-release.apk` 61.74 MB)
- [x] `P10-7`: 사용자 가이드 (`docs/USER_GUIDE.md`)
- [x] `P10-8`: `CHANGELOG.md` 및 v1.0.0 태그·Git 저장소 준비

## P11. 도구 선택·프롬프트 경량화·LLM 판단 측정 (PR-1)
- [x] `P11-1`: `ToolCatalogSchemas.renderToolCatalog(subset)`/`renderToolCatalogByName` — 카탈로그 순서를 유지하는 부분집합 렌더링 (`ToolSelectorTest`·기존 프롬프트 테스트 통과)
- [x] `P11-2`: `PromptBuilder.buildPlanningPrompt(..., tools = ...)` — 후보 도구 주입, few-shot 예시를 `usedTools` 기준으로 필터링(부분집합에 없는 도구를 부르는 예시는 숨김)
- [x] `P11-3`: `ToolSelector`(`core/agent`) — 결정적 카테고리/키워드 선택, 불확실 시 전체 카탈로그 폴백, `MIN_CANDIDATES=6` 패딩, 다중 카테고리 합집합 (`ToolSelectorTest` 8건)
- [x] `P11-4`: `AgentOrchestrator` 연결 — 선택된 부분집합으로 프롬프트 생성, 렌더링에 없는 도구를 모델이 부르면 전체 카탈로그로 수리 재요청 1회 (`AgentOrchestratorTest` 25건 유지)
- [x] `P11-5`: 부정/모호 few-shot 5건 추가("날씨", "그거 취소해줘", "회의 준비 챙겨줘", "너 뭐 할 수 있어?", "지난달 매출 정리") + 규칙 6번(도구 목록에 없는 기능은 respond 안내)
- [x] `P11-6`: `KoreanEnumNormalizer` — 한국어/영문 enum 표면형을 스키마 선언값으로 정규화(`높음→high`, `밀린→overdue`, `단톡→room`), 선언되지 않은 값은 그대로 두어 수리 재요청 유지 (`KoreanEnumNormalizerTest` 5건)
- [x] `P11-7`: `eval/llm_decision_golden.jsonl` 350건(기존 315건 + 무관/모호/잡담/다중호출/enum 35건, 83건은 인자 기대값 포함) (`LlmDecisionGoldenSetTest` 4건: 중복 ID·도구 존재·인자명/enum 정합·완벽 결정 100% 검증)
- [x] `P11-8`: `LlmDecisionEvaluator` 측정 하네스 — 의도/인자 정확도, 무도구 케이스 불필요 호출률, 파싱 실패율, 수리 복구 수, 카테고리별 표 (`LlmDecisionEvaluatorTest` 2건)
- [x] `P11-9`: 실기기 실측 테스트 `LlmDecisionBenchmarkDeviceTest`(`eval/` androidTest assets, 카테고리 라운드로빈 샘플링, 모델 없으면 `Assume` 스킵, 리포트를 외부 저장소에 기록) — 컴파일 검증 완료, 실기기 실행 대기
- [x] `P11-10`: 문서 갱신 (`ADR-008`, `docs/PROGRESS.md`, `docs/TESTING.md` §5, `CHANGELOG.md`)

## P12. 턴 상한·취소·진행 상태 (Phase 1)
- [x] `P12-1`: 계측 마커 — `turn/start`·`turn/stage`·`turn/end`·`turn/metrics`(`AgentOrchestrator`), `llm/generate/start|end`(`ttft`·`total`·`outTokens`·`backend` 실제 측정, `LiteRtLmRunner`/`LlmService`), `engine/state(Ready(name, GPU|CPU|FALLBACK))`, `kakao/step`·`kakao/outcome`(`KakaoSendStateMachine`). 메시지 본문·연락처는 남기지 않는다. `LlmResponse` 메트릭은 `AgentUiState.lastTurnMetrics`로도 노출.
- [x] `P12-2`: AIDL 비동기화(`ADR-009`) — `ILlmService.generate`/`streamGenerate`를 `oneway generateAsync(String, ILlmStreamCallback)`로 통일하고 `oneway cancelGenerate(String)` 추가. `LlmService`의 binder 스레드 `runBlocking` 제거, `ConcurrentHashMap<requestId, Job>` 추적.
- [x] `P12-3`: 취소 전파 — 클라이언트 취소/타임아웃 시 `NonCancellable`로 `cancelGenerate` 전송, `:llm`은 Job 취소 후 `LiteRtLmRunner`가 `Conversation.cancelProcess()`를 직접 호출(라이브러리 빈 `awaitClose` 우회). 추론 중 유휴 언로드·`onTrimMemory`는 엔진을 닫지 않는다.
- [x] `P12-4`: 단계별 예산 — `TurnBudgets`(생성 경고 20초/강제 취소 45초, 도구 실행 25초, 턴 90초). 생성 취소는 `withTimeoutOrNull` → `cancelGenerate` → 네이티브 중단으로 실제 동작.
- [x] `P12-5`: 단일 턴 보장 — `ChatViewModel`의 `turnJob` 가드로 진행 중 재전송 무시, `ChatScreen` 보내기 버튼은 `IDLE`/`CLARIFYING`/`AWAITING_CONFIRMATION`에서만 활성.
- [x] `P12-6`: UI 정직성 — 입력 즉시 로컬 말풍선, `생각 중 · n초`(실행 단계에서는 `실행 중 · n초`), `그만` 버튼(턴 코루틴 취소), 단계별 상태 문구.
- 검증: `./gradlew testDebugUnitTest assembleDebug` **BUILD SUCCESSFUL** — 호스트 **35스위트/153테스트** 통과(`AgentOrchestratorTest` 25→29, `ChatViewModelTest` 1→2, 0 실패), `app-debug.apk` 빌드 완료. 변경 모듈(`:core:agent`·`:core:llm-api`·`:core:llm-runtime`·`:feature:chat`·`:feature:kakao`·`:core:testing`)의 `detekt`·`ktlintCheck`·`lintDebug`와 `:app:lintDebug`·`:app:verifyNetworkIsolation` 통과. 프로젝트 정책("전체 검사는 돌리지 않는다")에 따라 27모듈 전체 `check`(release 변형 lint 포함)는 실행하지 않았다. 실기기 `isolatedLlmAidlCancellationKeepsServiceHealthy`와 APK 재현은 기기 연결 후 대기.
