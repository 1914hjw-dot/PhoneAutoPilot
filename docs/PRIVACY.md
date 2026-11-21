# 개인정보 처리 및 보안 구조 (`docs/PRIVACY.md`)

## 1. 핵심 원칙
- **물리적 오프라인 보장**: 앱 매니페스트에서 `android.permission.INTERNET` 및 `ACCESS_NETWORK_STATE`를 `tools:node="remove"`로 제거하고, 매 빌드마다 `verifyNoNetworkPermission` Gradle 태스크로 검증합니다.
- **백업 및 추출 차단**: `android:allowBackup="false"`, `android:fullBackupContent="false"`, `dataExtractionRules`로 클라우드·ADB 백업을 차단합니다.
- **프로세스 격리**: 온디바이스 LLM 추론은 별도 프로세스(`com.phoneautopilot:llm`)에서 실행하여 크래시와 메모리를 격리합니다.

## 2. 데이터별 저장·암호화·보존 기간

| 데이터 | 저장 위치 | 암호화 | 기본 보존 기간 |
|---|---|---|---|
| 대화 기록 (`ConversationTurn`) | Room DB | SQLCipher (AES-256) | **24시간** (설정: 끔 / 24시간 / 7일 / 30일) |
| 카톡 알림 캐시 (`KakaoMessage`) | Room DB | SQLCipher (AES-256) | **24시간** (읽음 처리 시 즉시 삭제 옵션) |
| 감사 로그 (`AuditEntry`) | Room DB | SQLCipher (AES-256) | **30일** |
| 장기 기억 (`MemoryFact`) | Room DB | SQLCipher (AES-256) | 사용자 삭제 시까지 |
| 할 일 (`TaskItem`) | Room DB | SQLCipher (AES-256) | 영구 (사용자 데이터) |
| `RemoteInput` 답장 액션 | 메모리만 | – | 알림 삭제 시 즉시 무효화 |
| 음성 오디오 버퍼 | 메모리만 | – | 인식 완료 직후 즉시 폐기 |
| 접근성 UI 노드 트리 | 메모리만 | – | 자동화 세션 종료 즉시 폐기 |

## 3. 키 관리
- 최초 실행 시 32바이트 난수 DB 패스프레이즈를 생성합니다.
- 패스프레이즈는 `AndroidKeyStore` 내부의 AES-256-GCM 마스터 키(StrongBox 지원 시 우선 사용)로 암호화하여 저장합니다.

## 4. 사용자 통제 기능
- **즉시 중단(Kill Switch)**: 자동화 중 오버레이를 탭하면 200ms 이내 중단 및 입력창 정리.
- **모든 데이터 삭제**: DB 파일, Keystore 키, DataStore 설정, 임시 캐시를 일괄 파기합니다.
- **화면 보안**: 민감 화면(대화, 감사 로그)에 `FLAG_SECURE` 적용 토글을 제공합니다.
