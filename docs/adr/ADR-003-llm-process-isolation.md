# ADR-003: 모델 선택 및 :llm 프로세스 격리 아키텍처

- **상태**: 확정 (디바이스 벤치마크 기준 정의)
- **날짜**: 2026-11-21

## 배경
온디바이스 LLM은 2~4GB 메모리를 사용하므로, 추론 엔진 크래시나 OOM이 접근성 서비스(`AccessibilityService`)와 알림 리스너를 함께 종료시켜서는 안 된다.

## 결정
- `LlmService`를 `android:process=":llm"` 별도 프로세스로 격리하고 AIDL(`ILlmService`, `ILlmStreamCallback`)로 통신한다.
- LiteRT-LM(`com.google.ai.edge.litertlm:litertlm-android`) GPU 백엔드를 우선 시도하고 실패 시 CPU 백엔드로 폴백한다.
- 유휴 상태 5분 경과 또는 `TRIM_MEMORY_RUNNING_CRITICAL` 수신 시 모델을 언로드하고 `:llm` 프로세스를 종료해 RAM을 즉시 회수한다.
- S24 Ultra 성능 목표: E4B 기준 콜드 로드 ≤ 10초, warm 첫 토큰 ≤ 1.0초, 80토큰 JSON 생성 ≤ 3.0초, 최대 RSS ≤ 4.5GB. 목표 초과 시 E2B로 자동 전환 옵션을 제공한다.
