# Changelog

## [1.0.0] - 2026-11-22

### Added
- **27개 모듈 클린 아키텍처**: `:app`, `:core:*` 17개, `:feature:*` 9개 구성 및 `verifyModuleBoundaries` 빌드 경계 강제.
- **100% 오프라인 보안 보장**: `INTERNET`·`ACCESS_NETWORK_STATE` 매니페스트 제거(`tools:node="remove"`), `verifyNoNetworkPermission` Gradle 검증 태스크, `Redactor` 로그 마스킹, `FLAG_SECURE` 제어, Android Keystore + SQLCipher Room 암호화 DB, `TtlCleanupWorker`(기본 24시간 TTL) 및 암호화 키 완전 삭제.
- **온디바이스 LLM 런타임 (`:llm` 격리 프로세스)**: AIDL 통신 기반 `LiteRtLmRunner` (`litertlm-android:0.19.1` GPU/CPU 폴백) + 무가중치 환경용 `DeterministicLocalFallback`, `ModelManager` SAF 가져오기/SHA-256 무결성 검증.
- **결정적 한국어 NLU & 에이전트 코어**: `KoreanTimeParser`(460/460 통과), `KoreanNameMatcher`(자모/초성/호칭/별칭), `FastPathRouter`, `ConfirmReplyClassifier`, `AgentOrchestrator`(`dependsOn` 치환, 다단계/오염 상태 머신), `PolicyEngine`(`R1` 즉시 실행+5초 취소 / 매번 확인 듀얼 모드, `BlocklistRegistry`), `UndoManager`.
- **로컬 기능 & 카카오톡 자동화**: 기기 캘린더(생성/조회/수정/삭제/충돌감지/RRULE), 로컬 할 일(알림/부팅 복구/캘린더 미러링), 알람·타이머·앱 열기, 카카오톡 알림 파서/즉시 답장(`RemoteInput`) + 접근성 상태 머신(`K4~K11` 셀프 체크 및 안전 넘기기 Handoff).
- **음성 호출("쿼츠") & UX**: 9단계 온보딩 위저드, 4탭 메인 UI, 플로팅 어시스턴트 오버레이, `VoiceInteractionService`(측면 버튼), Quick Settings 타일, Glance 홈 위젯, 선택형 `"쿼츠"` 웨이크워드 서비스.
- **검증 완료**: `ktlintFormat`, `check`, `testDebugUnitTest`(27개 스위트 118/118 통과), `:app:connectedDebugAndroidTest`(Galaxy S24 Ultra `SM-S928N` 실기기 7/7 통과 — SQLCipher DB·StrongBox·`:llm` AIDL·DataStore·무네트워크·`AgentOrchestrator`+`TaskTools` 듀얼 R1·24시간 TTL 정리·접근성 `com.kakao.talk` 범위), NLU 골든셋 315건(의도/인자/카톡 추출 100%), 프롬프트 인젝션 코퍼스 110건(우회 0건), Debug/Release(R8, `aapt2` 검증) APK 빌드 및 실기기 `installDebug` 설치 완료.
