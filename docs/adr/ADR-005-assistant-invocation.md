# ADR-005: 디지털 어시스턴트 호출 및 삼성 측면 버튼 연동

- **상태**: 확정
- **날짜**: 2026-11-21

## 배경
Galaxy S24 Ultra에서 어느 화면에 있든 빠르게 오토파일럿("쿼츠")을 호출할 수 있어야 한다.

## 결정
- 1순위: Android 기본 디지털 어시스턴트 앱 지원(`android.intent.action.ASSIST`, `VoiceInteractionService`, `VoiceInteractionSessionService`)으로 삼성 One UI 측면 버튼 길게 누르기 연동.
- 2순위: 빠른 설정 타일(`TileService`), 홈 화면 Glance 위젯, 앱 내 마이크/채팅 입력을 상시 병행 제공.
- One UI 버전이나 기기 설정에 따라 측면 버튼 할당이 제한될 경우 온보딩에서 빠른 설정 타일·홈 위젯·원핸드 오퍼레이션 대안을 안내한다.
