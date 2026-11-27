# AI 에이전트 작업 규칙 (PhoneAutoPilot)

1. **한 번에 한 작업 ID만** 진행한다. 시작할 때 `docs/PROGRESS.md`에 "진행 중"으로, 끝나면 "완료"로 표시하고 검증 결과를 한 줄로 남긴다.
2. 작업을 끝내기 전에 반드시 실행한다: `gradlew.bat check testDebugUnitTest assembleDebug`. 기기가 필요한 작업은 `connectedDebugAndroidTest` 또는 해당 E2E까지 실행한다.
3. 완료 기준을 하나라도 충족하지 못하면 완료로 표시하지 않는다. 막히면 원인과 시도한 내용을 기록하고 사용자에게 묻는다.
4. **절대 금지**
   - `ADR-007`에서 허용된 Hugging Face 모델 다운로드(`huggingface.co`, `*.hf.co` HTTPS 전용) 외의 모든 네트워크 권한·소켓·서드파티 HTTP/텔레메트리 라이브러리 추가 (`verifyNetworkIsolation`으로 검증)
   - 메시지 본문·전화번호·이름을 Logcat에 출력 (디버그 빌드도 `Redactor`를 거친다)
   - `PolicyEngine`을 우회하는 실행 경로 작성
   - 테스트에서 "나와의 채팅"이나 지정 테스트 상대가 아닌 대상에게 카톡 전송
   - `fallbackToDestructiveMigration`, `!!` 남용, `GlobalScope`
   - "완료" 처리된 코드에 TODO나 임시 구현 남기기
5. 아키텍처·라이브러리·인터페이스를 바꾸는 결정은 `docs/adr/ADR-NNN-*.md`로 남긴다 (배경, 선택지, 결정, 결과).
6. 새 도구를 추가할 때 함께 해야 하는 것: 스키마, 위험도, 정책 테스트, 골든셋 10건 이상, 사용자 문구.
7. 커밋은 작업 ID 단위로 한다: `P4-2: calendar.create_event 구현 (종일/반복/알림)`.
8. 사용자 기기 조작(권한 허용, 로그인, 모델 다운로드)이 필요하면 정확한 단계를 안내하고 기다린다. 사용자 권한 설정을 스크립트로 우회하지 않는다.
9. 외부 사실(라이브러리 API, 버전)은 추측하지 말고 공식 문서나 `android docs`로 확인한다.
10. 코드 스타일: 공개 API에 KDoc, 함수는 40줄 이하 권장, 결과는 예외 대신 `Result`/sealed 타입, UI 문자열은 `strings.xml` (한국어 기본).
