# 오토파일럿 ("쿼츠") 사용자 가이드 (`docs/USER_GUIDE.md`)

## 1. 설치 및 초기 설정
1. APK 설치: `adb install -r app-release.apk` (또는 파일 관리자에서 APK 직접 설치)
2. **제한된 설정 허용 (Android 14+ 사이드로드 앱 필수)**:
   - 설정 → 애플리케이션 → **오토파일럿** → 우측 상단 `⋮` → **제한된 설정 허용** (인증 후 활성화)
   - 참고: `adb install`로 설치한 경우에도 접근성/알림 접근 시 제한이 걸리면 동일 경로로 허용합니다.
3. 온보딩 마법사 순서:
   - 개인정보 보호 원칙 확인
   - 온디바이스 Gemma 4 모델 파일(`.litertlm`) 가져오기 (`Android/data/com.phoneautopilot/files/models/` 또는 파일 선택기)
   - 필수 권한 허용: 캘린더, 알림, 정확한 알람, 마이크, 알림 접근(Notification Access), 접근성 서비스
   - 삼성 배터리 최적화 제외: 설정 → 애플리케이션 → 오토파일럿 → 배터리 → **제한 없음**
   - 기본 캘린더 선택
   - 카카오톡 자동화 위험 고지 확인 및 동의
   - 측면 버튼 설정: 삼성 설정 → 유용한 기능 → 측면 버튼 → 길게 누르기 → **디지털 어시스턴트 앱** → 오토파일럿 선택

## 2. 온디바이스 모델 가져오기 (무료 / 오프라인)
- Hugging Face `litert-community`에서 `gemma-4-E4B-it.litertlm`(기본) 또는 `gemma-4-E2B-it.litertlm`(경량) 파일을 PC나 폰에 내려받습니다.
- PC 연결 시:
  ```powershell
  adb shell mkdir -p /sdcard/Android/data/com.phoneautopilot/files/models
  adb push gemma-4-E4B-it-int4.litertlm /sdcard/Android/data/com.phoneautopilot/files/models/
  ```
- 또는 앱 → 설정 → 모델 관리 → **모델 파일 가져오기**에서 다운로드 폴더의 `.litertlm` 파일을 선택합니다.

## 3. 문제 해결
- **카카오톡이 업데이트된 후 전송이 안 될 때**: 설정 → 진단 → **카카오 헬스체크 실행**을 눌러 상태를 확인하세요. 셀렉터가 변경되면 자동으로 안전한 **넘기기(Handoff) 모드**(입력창에 문구 입력 후 사용자가 전송 버튼 터치)로 전환됩니다.
- **카톡 알림 요약이 "메시지가 도착했습니다"로만 나올 때**: 카카오톡 설정 → 알림 → **알림 내용 표시**를 `이름 + 메시지`로 켜 주세요.
- **호출어 "쿼츠" 사용**: 설정 → 음성에서 켤 수 있습니다. 배터리를 아끼려면 기본(끔) 상태로 두고 **측면 버튼 길게 누르기**나 **빠른 설정 타일**로 부르는 것을 권장합니다.
