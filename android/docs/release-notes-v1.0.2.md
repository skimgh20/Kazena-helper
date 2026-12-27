# 카제나 헬퍼 모바일 v1.0.2 (Android)

2026-12-27 읽기 전용 점검의 안드로이드 중간 A1~A7과 낮음 항목 수정본.
빌드·단위 테스트·lint 통과, debug 서명 APK 생성 완료. 실기기 확인 항목은 아래 참조.

- 버전: `versionCode 3` · `versionName 1.0.2` · 패키지 `com.skimgh.kazenahelper`
- 서명: 기존 debug 키 유지. 릴리스 키로 바꾸면 삭제 후 재설치가 필요해 체크리스트가
  날아가므로, 공유·배포를 결정할 때 전환한다. release 빌드는 `debuggable=false`지만
  서명 설정이 없어 `assembleRelease`는 미서명 APK가 나온다.

## 고친 것

- **A1 판정 오염 방지**: 버블을 누르면 결과 배지·공략 카드·버블을 먼저 숨기고 캡처한다.
  오버레이 창 3종에 `FLAG_SECURE`도 걸어 남은 프레임에도 글자가 찍히지 않게 했다.
- **A2 프레임 신선도**: 큐의 오래된 프레임을 버리고, 숨긴 뒤 새로 도착한 프레임만 쓴다.
  숨기기 전 타임스탬프 프레임은 버리고 다음 프레임을 기다린다(2.5초 타임아웃).
- **A3 회전/해상도**: `onConfigurationChanged`와 캡처 직전에 디스플레이 크기를 다시 읽어
  ImageReader·VirtualDisplay를 리사이즈하고 버블을 화면 안으로 가둔다.
- **A4 원격 동기화**: 리다이렉트 매 홉 최종 주소 재검사(다른 호스트 거절),
  기준일 단조성(다운그레이드·먼 미래 거절, 먼 미래 캐시 무시·덮어쓰기 가능).
- **A5 메모리**: 캡처 비트맵 긴 변 2048px로 축소 후 OCR, `OutOfMemoryError`를 잡아
  크래시 대신 안내 문구를 띄운다(스크린샷 인식 경로 포함).
- **A6 종료 경합**: `shutdownNow` 뒤 `execute`의 `RejectedExecutionException` 처리,
  `startForeground` 전 `stopSelf` 경로에서 먼저 전경으로 올려 FGS 타임아웃 예외 방지.
- **A7 백업/디버그**: `allowBackup=false` + 백업·기기전송 제외 규칙 추가,
  release `debuggable=false` 명시.

## 낮음 항목

- 홈 문구 "인터넷 없이" 삭제(사실 표기) + 일정 탭 자동 동기화 켜기/끄기 토글.
  자동 동기화 실패 시 그날 완료로 표시하지 않아 다음 실행 때 재시도한다.
- LF 정규화를 동기화 경로에 적용(CRLF 커밋에도 동기화 유지), `android/.gitattributes`로
  assets JSON LF 고정. `sync_assets.py`는 검증 통과 후에만 복사한다.
- 캐시 파일 크기 상한(2MB) 검사, SharedPreferences 타입 어긋남 방어,
  검증기 개수(500)·길이 상한, 수동 입력이 onResume 재구성에도 유지,
  공략 카드 30초 자동 닫힘, `build.gradle` 테스트 절대경로 제거(프로젝트 상대경로).

## 안 고친 것 (이유)

- 디버그 서명 → 릴리스 키 전환: 삭제 후 재설치 필요(위 참조).
- `targetSdk 34` 유지, Gradle wrapper 해시 미추가: SDK 업그레이드·해시 값은
  빌드/실기기 확인 없이 바꾸면 깨질 수 있어 보류.
- ChaosGuide 특수 메모 카드명 하드코딩 유지: 데이터와 대조하는 테스트가 있고,
  자동 도출하면 확인된 공략 정확도가 떨어진다.
- 데이터 로드 메인 스레드 유지: 번들+캐시 합쳐 수십 KB이고 캐시에 2MB 상한을 걸었다.
  비동기 전환은 첫 화면 동기 표시·테스트 구조를 흔들어 이득보다 위험이 크다.
- ML Kit 인식 타임아웃(영역당 12초) 유지: 줄이면 느린 기기에서 오인식 실패가 늘 수 있다.

## 빌드·검증 (2026-12-27)

- `./gradlew --no-daemon testDebugUnitTest` → **111개 전부 통과**(실패 0 · 오류 0 · 건너뜀 0, `AuditFixesTest` 17 포함)
- `./gradlew --no-daemon lintDebug` → **0 errors, 4 warnings**(모두 `GradleDependency` 새 버전 안내)
- `./gradlew --no-daemon clean assembleDebug` → 성공
- APK: `kazena-helper-mobile-v1.0.2.apk` — **49,659,710 bytes**, SHA-256 `473f8f408bacb6b653e535e39b2e4cd6d426af926404b0c5ae347e80febb4241`
  - `versionCode 3` · `versionName 1.0.2` · `minSdk 26` · `targetSdk 34` · label `카제나 헬퍼 모바일`
  - v2 서명 검증 통과, 인증서 SHA-256 `c10db2e5dfdd1b43fce7249e69eee24c0af7c0a6a17ecbe72c1f5e0075e80a48` — v1.0.1과 동일(덮어쓰기 설치 가능)
  - 번들 `assets/game_data.json` 24,030 bytes · SHA-256 `e4e667c8137d74c70092be47d9c528fc3e76f5a771ba2cea68f65acf8a3ac62a` — PC 원본과 일치
  - `allowBackup=false`, `fullBackupContent`·`dataExtractionRules` 지정 확인
- 빌드 환경 첫 컴파일에서 드러난 오류 수정: `syncWith`에 `today` 기본 인자가 추가되면서 `syncWith { … }` 트레일링 람다가 `today`로 바인딩돼 컴파일 실패 → `syncWith(fetch = { … })`로 이름 인자 지정(`DataRepository.sync()`, `ChecklistRepositoryTest`). 동작 변화 없음. `OverlayService`의 중첩 `post` 라벨 모호 경고도 정리

## 실기기 확인 필요

- 배지 표시 중 재탭 시 자기 OCR이 실제로 사라졌는지, 정지 화면 캡처가
  숨김 합성 프레임으로 제때 도착하는지(타임아웃 안내가 자주 뜨지 않는지).
- 세로 시작 → 가로 게임 진입 시 캡처 크기·버블 위치.
- FLAG_SECURE 오버레이가 게임 화면 캡처에서 검은 상자로 남지 않는지(숨김 후 캡처라
  정상 프레임에는 없어야 한다).
- 오버레이 종료/재시작 반복 시 FGS 예외·크래시가 없는지.
