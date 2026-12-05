# ADR-008: 도구 부분집합 선택, 한국어 enum 정규화, LLM 판단 측정 하네스

- 상태: 승인됨 (2026-12-05)
- 관련: `docs/PLAN.md` §8(도구 스키마)·§9.1(턴 상태)·§10.3(프롬프트), `ADR-004`(구조화 출력·정책 게이트), `ADR-007`(모델 다운로드)

## 배경

1. `PromptBuilder`는 매 턴 20개 도구 전체 목록과 18개 few-shot 예시를 프롬프트에 넣는다. 도구를 추가할 때마다 프롬프트가 선형으로 커져 2,500토큰 예산이 먼저 소진되고, 예산이 넘치면 대화 기억·최근 턴이 먼저 잘려 다중 턴 문맥이 사라진다.
2. few-shot 예시가 전부 "도구 호출 성공" 예시라서, 날씨·번역·매출 정리처럼 지원하지 않는 요청에도 모델이 억지로 도구를 부르거나(무관 도구 민감도 부족), 모호한 요청에서 되묻지 않고 추측 실행할 위험이 있다.
3. `task.create.priority`(`low|normal|high`), `task.query.filter`(`today|overdue|all|completed`), `kakao.send_message.recipient_type`(`friend|room|self`) 같은 enum 인자에 모델이 `높음`·`밀린`·`단톡` 같은 한국어 값을 내면 스키마 검증이 실패해 1회 수리 재요청을 낭비한다.
4. `NluGoldenEvaluationTest`의 315/315(100%)는 `FastPathRouter`·`DeterministicLocalFallback`으로 채점한 **규칙 경로 점수**다. Gemma 모델이 실제로 프롬프트를 읽고 어떤 결정을 내리는지 측정하는 수단이 없어서, 프롬프트 개선이 실제로 개선인지 판단할 수 없다.

## 선택지

- **도구 선택**
  1. 전체 카탈로그 유지(현행): 토큰 증가, 예산 압박.
  2. 임베딩 기반 ToolRAG(온디바이스 임베딩 모델 필요): 정확도는 좋지만 모델·의존성 추가 부담.
  3. 결정적 카테고리/키워드 선택 + 불확실 시 전체 카탈로그 폴백: 학습·추가 모델 없이 즉시 적용, 동작이 예측 가능.
- **enum 정규화**
  1. 수리 재요청에 맡김(현행): 턴당 모델 호출 2회, 지연·토큰 2배.
  2. `LlmDecisionParser` 앞단 결정적 정규화기: 스키마의 `enumValues`에 실제로 존재하는 값으로만 매핑.
- **측정**
  1. 규칙 경로 골든셋 유지(현행): 모델 판단은 미측정.
  2. 실모델 계측 벤치마크 + 호스트에서 검증 가능한 채점 하네스 분리.

## 결정

1. **`ToolSelector`(`core/agent`)** — `ToolCategory`(CALENDAR/TASK/ALARM_TIMER/KAKAO/MEMORY/APP) 키워드 매칭으로 후보 도구 부분집합을 고른다.
   - 카테고리는 해당 계열의 CRUD 도구를 **전부** 포함한다(`일정 취소해줘`가 `calendar.delete_event`를 잃지 않도록).
   - 매칭된 카테고리가 없으면 **전체 카탈로그**를 그대로 쓴다(`uncertain = true`). 추측으로 좁히지 않는다.
   - 후보가 `MIN_CANDIDATES = 6`개 미만이면 고정 `PADDING_ORDER`로 핵심 도구를 보충한다.
   - 여러 계열이 걸리면 합집합("회의 잡고 팀방에 공유" → calendar + kakao).
   - 선택은 프롬프트 렌더링만 좁힌다. **스키마 검증은 전체 카탈로그 기준**이며, 모델이 렌더링에 없는 도구를 부르면 `AgentOrchestrator`가 전체 카탈로그 프롬프트로 **수리 재요청 1회**를 수행한다.
2. **`ToolCatalogSchemas.renderToolCatalog(subset)`** — 카탈로그 순서를 유지해 결정적으로 렌더링하고, `PromptBuilder.buildPlanningPrompt(..., tools = ...)`로 후보를 주입한다. few-shot 예시는 `usedTools` 메타데이터로 필터링해 부분집합에 없는 도구를 부르는 예시는 함께 숨긴다(예시와 도구 목록의 불일치 방지).
3. **few-shot 보강** — "도구 호출 불필요(respond)" 3건과 "모호해서 되묻기(clarify)" 2건을 추가하고, 규칙 6번("도구 목록에 없는 기능은 respond로 안내")을 시스템 프롬프트에 명시한다.
4. **`KoreanEnumNormalizer`(`core/prompt`)** — `LlmDecisionParser.parseAndValidate`가 JSON 디코드 직후·스키마 검증 직전에 호출한다. 동의어 사전은 **해당 인자가 선언한 `enumValues`로 제한**해(`low|normal|high` 도구에 `today`가 들어가지 않음) 다른 도구의 값으로 오염되지 않게 한다. 매핑되지 않는 값은 그대로 두어 실제 오류는 여전히 수리 프롬프트로 이어진다.
5. **측정 하네스** — `core/prompt/.../eval/LlmDecisionEval.kt`
   - `eval/llm_decision_golden.jsonl`: 350건 = 기존 `eval/nlu_golden.jsonl` 315건(도구 호출 300 + clarify 15) + 무관/모호/잡담/다중호출/enum 35건. 83건은 기대 인자까지 지정.
   - `PlannerUnderTest` 인터페이스로 "프롬프트→생성→파싱→수리" 경로만 주입받아 채점하므로, 호스트(JVM)에서는 스크립트 응답으로 채점 로직을, 실기기에서는 `IsolatedProcessLlmEngine`(Gemma)으로 **같은 코드**를 돌린다.
   - 지표: 의도 정확도, 인자 정확도, **무도구 케이스에서의 불필요 도구 호출률**, 파싱 실패율, 수리 시도/복구 수, 평균 프롬프트 토큰, 카테고리별 표.
   - 실기기 테스트(`LlmDecisionBenchmarkDeviceTest`)는 모델 가중치가 없으면 `Assume`으로 건너뛰고, 리포트를 앱 외부 저장소에 남긴다.

## 결과

- 도구 선택 골든 평가(`eval/reports/tool_selection_eval_report.md`): 기대 도구 recall **304/304 (100%)**, 평균 후보 도구 **8.1/20**, 프롬프트 토큰 **−45.3%**(전체 카탈로그 대비). 350건 중 42건(무관·모호·잡담·키워드 없음)은 전체 카탈로그로 안전 폴백.
- 호스트 테스트 35스위트/148테스트 통과(기존 30스위트/128 → +5스위트/+20테스트). 규칙 경로 NLU 골든은 **315/315(100%) 유지**.
- 실기기 Gemma 실측은 모델 가중치 설치 후 `LlmDecisionBenchmarkDeviceTest` 실행으로 채워진다(`docs/TESTING.md` §5). 이 ADR은 그 측정값이 나오기 전까지 "개선"이 아니라 "측정 가능"까지만 주장한다.
- 리스크: 카테고리 키워드가 잡지 못하는 표현은 전체 카탈로그로 폴백되어 절감 효과가 줄어든다(정확도 손실은 없음). 키워드 사전은 `ToolCategory` 한 곳에서 관리한다.
