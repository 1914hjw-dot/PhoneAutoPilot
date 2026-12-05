# ADR-009: LLM 생성 AIDL 비동기화와 취소 전파

- 상태: 승인됨 (2026-12-05)
- 관련: `docs/PLAN.md` §9.1(턴 상태), `ADR-003`(`:llm` 프로세스 격리), `ADR-004`(구조화 출력·정책 게이트), `PhoneAutoPilot-무응답-원인-분석-2026-12-05.md` §1.3·Phase 1

## 배경

1. 기존 AIDL 계약은 `String generate(String requestJson)`로 **동기 트랜잭션**이었다. `LlmService`는 `:llm`의 binder 스레드에서 `runBlocking { runner.generate(request) }`로 추론이 끝날 때까지 그 스레드를 붙잡았다.
2. `AgentOrchestrator`는 턴 전체를 `withTimeoutOrNull(90초)`로 감쌌지만, 코루틴 취소는 **일시중단 지점에서만** 반영된다. 블로킹 binder 호출은 취소를 검사하지 않으므로 90초가 지나도 호출이 반환될 때까지 아무 일도 일어나지 않았다. 즉 **실효 상한이 없는 턴**이었다(카톡 요청 후 2분 이상 무응답의 직접 원인).
3. 클라이언트가 기다리기를 포기해도 `:llm`의 네이티브 추론은 계속 돌았다. `Conversation.sendMessageAsync`는 `callbackFlow` + `awaitClose { }` 형태이고 **`awaitClose` 람다가 비어 있어**(litertlm 0.19.1 바이트코드 확인) 수집 취소만으로는 `Conversation.cancelProcess()`가 호출되지 않는다. 발열·배터리·다음 턴 지연으로 이어졌다.
4. 기존 `streamGenerate(String, ILlmStreamCallback)`은 `oneway`라 반환은 막지 않았지만, 요청 식별자·취소 API가 없어 **어떤 요청을 멈출지** 지정할 수 없었고 `LlmResponse`의 `ttftMs`도 실제 값이 아니라 `totalMs`를 복사한 값이었다.

## 선택지

1. **폴링 + 상태 JSON**: `generate`를 백그라운드 스레드에 두고 `getResult(requestId)`를 폴링. 취소는 플래그 확인.
   - 장점: AIDL 변경 최소. 단점: 폴링 지연·상태 저장소 추가, 네이티브 추론은 여전히 취소 불가.
2. **동기 `generate` 유지 + 별도 취소 AIDL**: 취소는 보내되 호출 스레드는 계속 블록.
   - 장점: 호출부 변경 없음. 단점: `withTimeout` 상한이 여전히 무력하고 binder 스레드가 계속 점유된다.
3. **비동기 `generateAsync` + `cancelGenerate` + 콜백**(채택): 기존 `ILlmStreamCallback`을 재사용해 요청 즉시 반환하고, 결과(완료/오류/토큰)는 콜백으로 받는다. 클라이언트 취소·타임아웃은 `requestId`로 `:llm`에 전달되어 네이티브 추론까지 멈춘다.

## 결정

1. **AIDL 계약**(`ILlmService.aidl`)
   - `String generate(...)`와 `oneway void streamGenerate(...)`를 제거하고 `oneway void generateAsync(String requestJson, ILlmStreamCallback callback)`로 통일한다.
   - `oneway void cancelGenerate(String requestId)`를 추가한다.
   - `getStateJson`, `loadModel`, `unloadModel`, `runBenchmark`는 유지한다(진단 탭의 일회성 호출).
2. **`:llm` 서비스**(`LlmService`)
   - binder 스레드는 요청을 파싱하고 `serviceScope.launch`로 추론을 시작한 뒤 즉시 반환한다(블로킹 `runBlocking` 제거).
   - `ConcurrentHashMap<requestId, Job>`로 진행 중 작업을 추적하고 `cancelGenerate`는 해당 Job을 취소한다. `onDestroy`/`unloadModel`은 모든 작업을 먼저 취소한다.
   - 유휴 언로드와 `onTrimMemory`는 **진행 중 생성이 있으면 엔진을 닫지 않는다**(추론 중 `Engine.close()`로 인한 hang/크래시 방지).
3. **네이티브 취소**(`LiteRtLmRunner.generate`)
   - `sendMessageAsync` 수집을 감싼 `try/catch (CancellationException)`에서 `conversation.cancelProcess()`를 직접 호출한다(라이브러리의 빈 `awaitClose` 우회).
   - 첫 토큰 시각을 실제로 측정해 `LlmResponse.ttftMs`에 넣고, `llm/generate/start|end` 마커에 `ttft`·`total`·`outTokens`·`backend`를 남긴다. 모델 미설치 폴백 경로도 동일하게 계측한다.
4. **클라이언트**(`IsolatedProcessLlmEngine`)
   - `generate`는 `CompletableDeferred`로 콜백 완료를 기다린다. 대기는 일시중단 지점이므로 `withTimeoutOrNull`이 실제로 동작한다.
   - 대기 중 취소(상위 타임아웃 또는 사용자 중단)가 발생하면 `NonCancellable` 안에서 `cancelGenerate(requestId)`를 보낸 뒤 `CancellationException`을 다시 던진다. 60초 클라이언트 안전 상한을 넘기면 취소 후 `LlmTimeoutException`, `:llm`이 오류를 보고하면 `LlmGenerationException`을 던진다.
   - `stream()`은 같은 `generateAsync` 위에 `callbackFlow`로 구현하고, 수집 종료 시 `awaitClose`에서 `cancelGenerate`를 보낸다.
5. **오케스트레이터 연계**(Phase 1의 나머지 항목)
   - `TurnBudgets`로 생성 20초 경고·45초 강제 취소, 도구 실행 25초 제한, 턴 전체 90초 상한을 강제한다. 생성 취소는 위 경로로 `:llm`까지 전파된다.
   - 진행 중 재전송은 `ChatViewModel`의 단일 턴 가드로 막고, 사용자에게는 즉시 말풍선·"생각 중 · n초"·"그만" 버튼을 제공한다.

## 결과

- 턴 지연의 실효 상한이 **90초(무한) → 45초(생성) + 90초(턴)** 로 확정되고, 사용자가 "그만"으로 중단할 수 있게 됐다. 취소 시 네이티브 추론도 멈춘다.
- `:llm`의 binder 스레드가 추론 동안 점유되지 않아 다른 AIDL 호출(상태 조회·언로드)이 막히지 않는다.
- 계측 마커(`turn/stage`, `llm/generate/*`, `engine/state`, `kakao/step`, `kakao/outcome`)로 실기기에서 어느 단계에서 시간이 사라지는지 바로 판별할 수 있다. 로그에는 메시지 본문·연락처·전화번호를 남기지 않는다(문자 수·소요 시간·백엔드만).
- 호스트 테스트: `FakeLlmEngine`의 지연/무한대기 모드로 (a) 생성 예산 초과 시 취소·`GENERATION_TIMEOUT` (b) 20초 경고 상태 문구 (c) 도구 예산 초과 시 안전 실패 (d) 사용자 취소 시 `CANCELLED` 복귀 (e) `ChatViewModel` 중복 제출 무시·취소 후 IDLE를 검증한다. 실기기 `AutoPilotDeviceSmokeTest.isolatedLlmAidlCancellationKeepsServiceHealthy`가 취소 후 서비스 재사용을 확인한다(APK 설치 후 실행).
- 리스크: 콜백은 binder 스레드에서 오므로 `CompletableDeferred`/`callbackFlow`에 대한 완료는 스레드 안전하지만, `onToken` 소비자는 UI 스레드가 아니다. 토큰을 UI에 직접 그리는 경로를 추가할 때는 디스패처 전환을 명시해야 한다.
