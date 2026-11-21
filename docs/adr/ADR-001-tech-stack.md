# ADR-001: 기술 스택 및 빌드 툴체인 고정

- **상태**: 확정
- **날짜**: 2026-11-21

## 배경
Galaxy S24 Ultra 이상(Android 14+, ARM64)을 대상으로 100% 온디바이스·완전 무료·인터넷 권한 0건의 한국어 AI 어시스턴트를 구축한다.

## 결정
- `minSdk = 34` (Android 14), `compileSdk = 36`, `targetSdk = 36`
- JDK 21 (Microsoft OpenJDK 21 Windows ARM64 툴체인), Gradle 8.14.3, AGP 8.13.0, Kotlin 2.2.10, KSP 2.2.10-2.0.2
- Jetpack Compose BOM `2026.03.01` (`compileSdk 36` 호환 안정 라인) + Material 3 + Navigation Compose
- Hilt `2.57.2` + `androidx.hilt` (KSP)
- Room `2.8.5` + `net.zetetic:sqlcipher-android:4.20.0` (`SupportOpenHelperFactory` 기반)
- `kotlinx.serialization-json`, `kotlinx.coroutines`, `DataStore`, `WorkManager`
- 정적 분석: ktlint, detekt, Android Lint (`warningsAsErrors = true`), `verifyNoNetworkPermission` 커스텀 Gradle 검증
- `gradle/libs.versions.toml`에 전 의존성 버전을 고정하여 재현 가능한 빌드를 보장한다.

## 결과
- `SupportSQLite` API를 유지하는 Room 2.8.5와 SQLCipher 4.20.0 조합으로 검증된 AES-256 DB 암호화를 즉시 적용할 수 있다.
- 모든 모듈이 Kotlin 2.2 K2 컴파일러와 KSP 기반으로 통합된다.
