# ADR-007: 기본 모델 Gemma 4 E2B 전환 및 앱 내 모델 자동 다운로드 정책

- **상태**: 확정 (사용자 승인)
- **날짜**: 2026-11-27
- **관련 문서**: [ADR-002](ADR-002-local-llm-models.md), [PRIVACY.md](../PRIVACY.md), [THREAT_MODEL.md](../THREAT_MODEL.md)

## 배경
1. 기존 기본 모델(`Gemma 4 E4B`, 3.66GB)은 Galaxy S24 Ultra(12GB RAM) 기준 메모리·발열 부담과 5분 유휴 언로드 후 재로딩 지연이 상대적으로 컸다.
2. PhoneAutoPilot의 단일 명령·날짜/시간·이름 처리는 결정적 NLU가 담당하고, LLM은 짧은 JSON 라우팅(50~80토큰) 및 카톡 요약이 주 역할이므로 안정성·발열·속도·정확도의 균형이 가장 뛰어난 모델이 필요하다.
3. 또한 PC에서 `adb push`나 브라우저로 수동 복사하는 방식 대신 앱 내부에서 원클릭으로 모델을 자동 다운로드·검증·관리할 수 있어야 한다.

## 결정
### 1. 기본 모델 전환 (`ADR-002` 개정)
- **기본(권장) 모델**: `litert-community/gemma-4-E2B-it-litert-lm` (`gemma-4-E2B-it.litertlm`, `2,588,147,712` 바이트 / 약 2.59GB, Apache 2.0, 비게이팅 공개 HTTPS)
  - 프리필/디코드 속도 2.4~3배 향상, 통합 RAM 약 절반(~1.5~2.2GB)으로 OOM 위험 대폭 감소, 발열·쓰로틀링 완화, CPU 폴백 시에도 실사용 가능.
- **선택(고정밀) 모델 유지**: `litert-community/gemma-4-E4B-it-litert-lm` (`gemma-4-E4B-it.litertlm`, `3,659,530,240` 바이트 / 약 3.66GB)을 카탈로그 선택 옵션으로 유지한다.

### 2. 제한적 네트워크 허용 및 보안 가드레일
- `AndroidManifest.xml`에 `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE_DATA_SYNC` 권한을 선언하고 WorkManager `SystemForegroundService(dataSync)`를 등록한다.
- 단, 네트워크 사용은 **허용된 모델 배포 도메인(`huggingface.co`, `www.huggingface.co`, `*.hf.co`)에 대한 HTTPS 모델 파일 다운로드**로만 엄격히 제한한다.
  - `android:usesCleartextTraffic="false"` 및 `network_security_config.xml`(`cleartextTrafficPermitted="false"`) 강제.
  - 모든 리다이렉트 홉(301/302/303/307/308)마다 `ModelDownloadAllowlist`로 HTTPS 및 도메인 화이트리스트를 재검증.
  - 네트워크 소켓(`java.net.*`, `javax.net.*`)은 단일 감사 대상 클래스(`ModelDownloadHttpClient.kt`)에서만 사용하며 Detekt 및 `verifyNetworkIsolation` Gradle 태스크로 다른 모든 소스·서드파티 HTTP/텔레메트리 SDK(`okhttp3`, `retrofit2`, `ktor`, `volley`, `firebase`) 유입을 빌드 타임에 차단한다.
  - 추론(`:llm`), 카카오톡, 캘린더, 할 일, 대화 기록, 감사 로그는 100% 로컬 오프라인을 유지한다.

### 3. 대용량 이어받기 및 무결성 검증
- WorkManager + `ForegroundInfo(FOREGROUND_SERVICE_TYPE_DATA_SYNC)`로 화면 꺼짐·백그라운드 전환 중에도 안정적으로 다운로드를 지속한다.
- HTTP `Range` 헤더와 `.part` 임시 파일 이어받기(64비트 `Content-Length` 파싱, 서명된 CDN URL 만료 대비 매 재시작 시 정규 URL에서 재요청)를 사용한다.
- 다운로드 전 `StatFs` 여유 저장공간(잔여 바이트 + 512MB 여유) 확인, 이미 설치·검증된 모델 재다운로드 방지, 완료 시 전체 스트리밍 SHA-256 검증 후 원자적 교체를 수행한다.

## 결과
- 사용자는 초기 온보딩 또는 진단 화면에서 원클릭으로 `Gemma 4 E2B`(또는 선택 시 `E4B`)를 안전하게 내려받아 즉시 사용할 수 있다.
- 기존 `verifyNoNetworkPermission`은 `verifyNetworkIsolation`으로 대체되어 무단 네트워크 코드·서드파티 SDK·평문 HTTP 차단을 지속 보장한다.
