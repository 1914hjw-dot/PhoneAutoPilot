# 오픈소스 라이선스 및 의존성 감사 (`docs/LICENSES.md`)

모든 라이브러리는 무료·오프라인 사용 가능 라이선스이며, 광고/분석/네트워크 전송 SDK는 일절 포함하지 않습니다.

| 라이브러리 | 용도 | 라이선스 | 네트워크 권한 여부 |
|---|---|---|---|
| AndroidX Core / Activity / Lifecycle / Navigation / Work / Glance | 앱 프레임워크 및 위젯 | Apache-2.0 | 없음 |
| Jetpack Compose / Material 3 | UI | Apache-2.0 | 없음 |
| Dagger Hilt | 의존성 주입 | Apache-2.0 | 없음 |
| Kotlin Coroutines / kotlinx.serialization | 비동기 및 JSON | Apache-2.0 | 없음 |
| AndroidX Room | 로컬 DB | Apache-2.0 | 없음 |
| SQLCipher for Android (`net.zetetic:sqlcipher-android`) | DB AES-256 암호화 | BSD-3-Clause | 없음 |
| AndroidX DataStore | 설정 저장 | Apache-2.0 | 없음 |
| LiteRT-LM (`com.google.ai.edge.litertlm:litertlm-android`) | 온디바이스 LLM 추론 | Apache-2.0 | 없음 |
| Timber | 로깅 (릴리스 무로그) | Apache-2.0 | 없음 |
| JUnit5 / MockK / Truth / Turbine / Robolectric | 테스트 전용 | EPL-2.0 / Apache-2.0 / MIT | 테스트 스코프 한정 |
