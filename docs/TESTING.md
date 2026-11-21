# PhoneAutoPilot 테스트 가이드 (`docs/TESTING.md`)

## 1. 전체 검증 명령

```powershell
# 1) 네트워크 권한 0건 검사 + ktlint/detekt/Android Lint
.\gradlew.bat check

# 2) 전체 JVM 단위 테스트 (시간 파서 400+, NLU 골든 300+, 인젝션 100+, 정책, 상태머신, 카카오 파서)
.\gradlew.bat testDebugUnitTest

# 3) 디버그 & 릴리스 APK 빌드
.\gradlew.bat assembleDebug assembleRelease

# 4) 실기기 계측 테스트 (S24 Ultra 연결 시)
.\gradlew.bat connectedDebugAndroidTest
```

## 2. 카카오 E2E 안전 수칙
- 기본 E2E 대상은 **"나와의 채팅"**입니다.
- 테스트 메시지에는 반드시 `[APTEST]` 접두어와 타임스탬프를 붙입니다.
- 친구/단톡 테스트는 `local.properties`에 명시한 `kakao.test.friend`, `kakao.test.room` 대상에만 실행합니다.
