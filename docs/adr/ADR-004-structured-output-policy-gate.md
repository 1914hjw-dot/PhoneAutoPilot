# ADR-004: 구조화 출력 방식과 PolicyEngine 게이트

- **상태**: 확정
- **날짜**: 2026-11-21

## 배경
LLM이 직접 OS 도구를 실행하면 프롬프트 인젝션이나 환각으로 인해 확인 없이 외부 메시지 전송이 발생할 위험이 있다.

## 결정
- LLM은 오직 `LlmDecision` JSON(`calls`, `clarify`, `respond`)만 생성한다.
- LiteRT-LM 네이티브 `ToolSet`을 사용하더라도 콜백 내부에서는 절대 실제 동작을 실행하지 않고 `ToolCall` 목록만 수집하는 **기록 전용 프록시**로만 사용한다.
- `LlmDecisionParser`는 코드블록/잡음을 제거해 JSON을 파싱하고, 스키마 검증 실패 시 오류 원인을 피드백해 최대 1회 재요청(수리)한다.
- 모든 `ToolCall`은 각 `Tool.resolve()`(시간 파싱·수신자 확정)와 `PolicyEngine.evaluate()`를 거친 뒤에만 실행된다.
- 요약 작업(`kakao.read_unread`, `kakao.read_chat`)은 도구 스키마가 완전히 비활성화된 별도 호출 + `<untrusted_data>` 래핑으로만 수행한다.
