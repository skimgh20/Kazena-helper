# 카제나 헬퍼 모바일 (Android) v1.0.0

카오스 제로 나이트메어 판단 보조 앱. **100% 읽기 전용** — 화면을 읽고 판단만 보여준다.
게임 조작·터치 주입·접근성 서비스·메모리 읽기·입력 자동화는 하지 않는다.

PC(`카제나 헬퍼 v0.4.0`)와 **같은 `game_data.json` 한 파일**을 쓰고, 같은 매칭·순위·D-Day 규칙을 쓴다.

| 항목 | 값 |
| --- | --- |
| 앱 이름 | `카제나 헬퍼 모바일` |
| 패키지명 | `com.skimgh.kazenahelper` |
| 버전 | `1.0.0` (`versionCode 1`) |
| 최소 / 대상 | Android 8.0 (API 26) / Android 14 (API 34) |
| 언어 | Kotlin 1.9.24 · AGP 8.5.2 · Gradle 8.7 · JDK 17 |
| OCR | Google ML Kit 한국어 번들 모델(`com.google.mlkit:text-recognition-korean:16.0.1`) — 온디바이스·오프라인 |
| 서명 | debug 키(CN=Android Debug, 인증서 SHA-256 `c10db2e5…0a48`) — 개인 설치용 |
| APK | `/workspace/downloads/kazena-helper-mobile-v1.0.0.apk` — **49,761,679 bytes** (debug 서명), SHA-256 `f57ede7b5b77eaf93474b76172e326e389c911d0d290203c28317b5fcf6a87b2` |

## 기능

### 1. 홈 · 오버레이
- **플로팅 버블**: `오버레이 시작` → 화면 캡처 동의 후 화면 가장자리에 작은 버블이 뜬다.
  - 드래그: 이동(놓으면 좌우 가장자리로 붙음)
  - 한 번 누르기: 현재 화면을 **그 순간에만** 캡처 → 왼쪽/가운데/오른쪽 **3칸 분할 OCR** →
    선택지 이름을 못 찾으면 **전체 화면 OCR 자동 재시도** → 순위 판정
  - 결과 배지(화면 위, 반투명): `1순위 추천` + 이름 + **이유 한 줄** + 차선 후보(최대 3개) + 주의 문구.
    `닫기` 또는 배지 터치로 닫고, 15초 뒤 자동으로 사라진다.
    이름을 하나도 못 찾으면 `판정 보류`와 함께 인식 원문 일부를 보여준다.
- **권한 상태 체크리스트**: 다른 앱 위에 표시 / 화면 캡처 / 알림
- **수동 판정**: 선택지 이름을 직접 적거나(`판정`), 스크린샷을 골라(`스크린샷 선택`, `ACTION_GET_CONTENT`)
  오버레이 없이도 같은 OCR·판정 파이프라인을 쓸 수 있다.

### 2. 캐릭 · 카드
- 전투원 목록 검색(이름·카드 이름), **직업 / 등급(티어·5★·4★) / 원소** 필터
- 이름을 누르면 펼침: 티어·리세 판정, 메모, 확인된 카드(복제 추천 / 제거 추천 / 핵심 배지),
  운영 메모, 세이브 데이터 추천, 번뜩임 가이드, 출처·갱신일
- 카드 데이터가 없는 전투원은 `카드 미확인`으로 표시하고 추측으로 채우지 않는다
- **특별 구조 요청 풀(초보자 5성 10명)** 판정·이유와 진행 규칙, 미출시 목록

### 3. 체크
- **파티 프리셋** `메이린·베로니카·레이`, `베릴·블레이즈벨·미카`, 전체 해제
- **즐겨찾기 전투원** 칩, **목표 카드** 검색·칩 선택 — `SharedPreferences`에 유지
- 인식 결과 이유에 `체크리스트 즐겨찾기 전투원` / `체크리스트 목표 카드` 표시가 붙는다.
  **표시만 붙고 점수는 바뀌지 않는다**(PC와 같은 규칙).
- **조합 현황(즐겨찾기 기준)**: 완성 / 한 명 부족 / 멀음, 부족한 역할, 육성 우선순위

### 4. 일정 · 쿠폰
- **실시간 D-Day 배지**: `D-4`, `D-3`, `오늘 마감`, `마감`, `D-17 시작`, `진행 중` (KST 기준, 3일 이하 빨간 강조)
- 쿠폰 코드(ROAD2027MAP) 탭·버튼으로 **복사**
- 시즌6 픽업 일정, 이벤트(보상·방법·비고·선택)
- **데이터 동기화** 버튼 + 현재 데이터 기준일·출처(번들/원격 캐시) 표시

## 공용 데이터 (PC와 단일 소스)

- 원본: 이 저장소의 `kazena_helper/data/game_data.json` (+ `sync_manifest.json`)
- 앱 번들(오프라인 폴백): `app/src/main/assets/game_data.json` — PC 파일과 바이트 동일
  (24,030 bytes, SHA-256 `e4e667c8137d74c70092be47d9c528fc3e76f5a771ba2cea68f65acf8a3ac62a`)
- 원격 동기화 주소:
  `https://raw.githubusercontent.com/skimgh20/Kazena-helper/main/kazena_helper/data/sync_manifest.json`
  → `…/game_data.json`
- 동기화 절차(PC `remote_data.py` 와 같은 규칙):
  1. `sync_manifest.json` 검사(schema_version 1 · file · sha256 형식 · size ≤ 2MB)
  2. `game_data.json` 내려받기 → **크기 일치** + **SHA-256 일치** 확인
  3. 스키마 검사(`DataValidator` — PC `validation.py` 규칙 이식)
  4. 통과한 데이터만 `filesDir/kazena-helper-game-data.json` 에 **원자적 저장**(tmp → rename)
  5. 실패·오프라인·검증 실패는 조용히 번들 데이터로 폴백(시작을 막지 않음)
- 앱 시작 시 하루 1회 백그라운드 자동 확인 + 일정 탭 수동 `데이터 동기화`
- PC와 번들 데이터를 고친 뒤에는 `python android/tools/sync_assets.py` 한 번으로 assets를 맞춘다.

## 권한

| 권한 | 쓰임 |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | `raw.githubusercontent.com` 의 공용 데이터 동기화(https) |
| `SYSTEM_ALERT_WINDOW` | 플로팅 버블·결과 배지(다른 앱 위에 표시) |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | 화면 캡처 전경 서비스(Android 14+) |
| `POST_NOTIFICATIONS` | 오버레이 유지 알림(Android 13+) |

접근성 서비스, 마이크, 위치, 연락처, 저장소 권한은 요청하지 않는다.

## 설치 후 사용 순서 (갤럭시 S26 · Android 15/16 기준)

1. APK를 폰에서 열어 설치. "출처를 알 수 없는 앱 설치" 안내가 뜨면 지금 쓰는 브라우저/파일 앱을 허용.
2. 앱 실행 → 홈 탭의 `권한 상태`에서 **다른 앱 위에 표시** 옆 `설정`을 눌러 허용
   (`설정 → 앱 → 특수 액세스 → 다른 앱 위에 표시 → 카제나 헬퍼 모바일`).
3. `오버레이 시작` → 알림 권한(Android 13+) → 시스템 화면 캡처 동의 창에서 **지금부터 화면에 표시되는
   모든 항목 캡처** 허용. 이 동의는 앱을 다시 시작할 때마다 한 번씩 묻는다(Android 정책).
4. 게임을 켜면 화면 가장자리에 버블이 떠 있다. 선택지 화면에서 버블을 한 번 누르면 결과 배지가 뜬다.
5. 오버레이를 끄려면 앱의 `오버레이 끄기` 또는 알림의 `끄기`를 누른다.

> One UI에서 오버레이가 오래 유지되지 않으면 `설정 → 배터리 → 백그라운드 사용 제한`에서
> 카제나 헬퍼 모바일을 **절전 앱 제외(제한 없음)**로 둔다.

## 알려진 한계 (솔직히)

- ML Kit 한글 OCR 정확도는 실제 게임 화면 캡처 없이는 검수할 수 없다(구조·규칙은 PC와 동일하게 이식).
  오인식이 나면 홈 탭의 `스크린샷 선택`으로 같은 이미지를 다시 돌려보거나 `수동 판정`을 쓰면 된다.
- 3칸 분할은 화면을 세로 3조각(왼쪽/가운데/오른쪽)으로 나누는 PC 방식 그대로이며,
  못 찾으면 전체 화면으로 자동 재시도한다. 선택지가 세로 목록으로만 나오는 화면은 전체 화면 인식이 받는다.
- 정지된 화면이라 캡처 큐에 프레임이 없으면 "화면을 살짝 움직인 뒤 다시 눌러줘" 안내를 띄운다.
- 배지·오버레이·ML Kit 모델이 들어가 APK가 약 49.6MB다(한국어 OCR 번들 모델·네이티브 파이프라인 포함, 오프라인용).
- 원격 동기화로 받은 데이터는 다음 `build`가 아니라 앱 안 캐시에만 반영된다(앱 재시작 후에도 유지).
- 최초 버전(v1.0.0)에는 PC의 "보유 목록(owned)"은 없다. 체크리스트 즐겨찾기는 표시용이며 점수에는 영향이 없다.

## 구조

```
android/
├─ app/src/main/
│  ├─ assets/game_data.json · sync_manifest.json   ← PC 공용 데이터 사본(오프라인 폴백)
│  ├─ java/com/skimgh/kazenahelper/
│  │  ├─ GameData.kt        ← JSON 파서(PC data.py·cards.py 이식)
│  │  ├─ DataValidator.kt   ← 스키마 검사(PC validation.py 이식)
│  │  ├─ DataRepository.kt  ← 번들/캐시 선택 · 원격 동기화(크기·SHA-256·원자적 저장)
│  │  ├─ Matching.kt        ← 이름 매칭(조사 경계·오인식 허용)·순위·경고 문구(PC matching.py 이식)
│  │  ├─ Logic.kt           ← 조합 상태·추천·리세 판정(PC logic.py 이식)
│  │  ├─ Schedule.kt        ← KST D-Day 계산(PC schedule.py 이식)
│  │  ├─ Checklist.kt       ← 체크리스트 정리·SharedPreferences 저장
│  │  ├─ SlotOcr.kt         ← 3칸 분할 기하·전체 화면 폴백·Analyzer
│  │  ├─ MlKitOcr.kt        ← ML Kit 한국어 번들 OCR(온디바이스)
│  │  ├─ OverlayService.kt  ← mediaProjection 전경 서비스·버블·결과 배지
│  │  ├─ MainActivity.kt    ← 4탭 다크 테마 UI(이모지 없음)
│  │  └─ Ui.kt              ← 색·카드·배지·칩(FlowLayout) 도우미
│  ├─ res/values (colors·themes·strings) · drawable(벡터 아이콘) · mipmap-anydpi-v26(adaptive icon)
│  └─ AndroidManifest.xml
├─ app/src/test/java/com/skimgh/kazenahelper/ ← Robolectric/JUnit 단위 테스트 76개
├─ tools/sync_assets.py                        ← PC 데이터 → Android assets 동기화·매니페스트 검증
└─ docs/release-notes-v1.0.0.md
```

## 빌드 · 테스트

```bash
export JAVA_HOME=/workspace/toolchain/jdk-17.0.21.1+2   # JDK 17
export GRADLE_USER_HOME=/workspace/toolchain/gradle-home
export ANDROID_HOME=/workspace/toolchain/android-sdk
# android/local.properties: sdk.dir=/workspace/toolchain/android-sdk

cd android
./gradlew --no-daemon testDebugUnitTest assembleDebug
# 결과 APK: app/build/outputs/apk/debug/app-debug.apk
```

### 테스트 76개

| 테스트 | 개수 | 내용 |
| --- | --- | --- |
| `GameDataTest` | 23 | 번들 JSON ↔ 매니페스트(크기·SHA-256), 스키마 검사 통과·불량 데이터 거절, **F-1 오를레아 고유 카드**, **R-3 누락 카드·복제/제거 태그**, **R-4 활성 8명(카드·원소·등급·직업)**, **L-2 혼합 경고**, **N-5 2글자 이름 조사 경계**, 짧은 이름 오탐 방지, 별칭(숨 고르기→숨돌리기), 동점 역할 힌트, 긴 카드 이름 우선, 오인식 허용, 체크리스트 표시가 점수를 바꾸지 않음, 보유 점수 반영, 개인정보 금지 문자열 없음 |
| `LogicScheduleTest` | 25 | 조합 상태(완성/한 명 부족/멀음·대안), 추천(역할·육성 순서), 리세 판정, **D-Day**(D-4/D-3/오늘 마감/마감·urgent), ROAD2027MAP 기한, 픽업·이벤트 상태(예정/진행 중/진행 중(종료일 없음)/오늘 마감), 배지 문구·스타일, 기간 표기, 3칸 분할 기하 4종, 분할→전체 폴백 3종, `Analyzer` 오케스트레이션, 이유 한 줄 |
| `ChecklistRepositoryTest` | 15 | 체크리스트 정리(중복·모르는 이름·빈 값 제거), SharedPreferences 저장·토글·해제, 깨진 저장값 무시, 번들 로드, 조작된 캐시 무시, **원격 동기화 SHA-256 검증·캐시 저장**, 잘못된 해시/크기/스키마/JSON/매니페스트 거절, 오프라인 폴백, 더 새로운 검증 캐시 사용, 허용 호스트 제한, LF 줄바꿈 해시 정규화 |
| `MainActivityTest` | 13 | 매니페스트 권한·`mediaProjection` 전경 서비스·접근성/마이크 권한 없음, 중립 문자열, 홈 탭 오버레이·권한 체크리스트, 권한 없을 때 설정 안내, 수동 판정(1순위·순위·빈 입력 오류·체크리스트 표시), 캐릭·카드 검색·펼침·직업 필터·특별 구조 요청 풀, 체크 탭 프리셋·칩·목표 카드·조합 현황·전체 해제, 일정 탭 쿠폰·D-Day 배지·코드 복사·동기화 버튼, 탭 전환 데이터, 개인정보 문자열 없음 |

## 검증 결과 (2026-12-27, v1.0.0)

- `./gradlew --no-daemon testDebugUnitTest` → **BUILD SUCCESSFUL**, 단위 테스트 **76개 전부 통과**(실패 0 · 오류 0 · 건너뜀 0)
- `./gradlew --no-daemon assembleDebug` → **BUILD SUCCESSFUL**
- `aapt dump badging`: `package: name='com.skimgh.kazenahelper' versionCode='1' versionName='1.0.0'`, `sdkVersion:'26'`, `targetSdkVersion:'34'`, `application-label:'카제나 헬퍼 모바일'`
  - 권한: `INTERNET` · `ACCESS_NETWORK_STATE` · `SYSTEM_ALERT_WINDOW` · `FOREGROUND_SERVICE` · `FOREGROUND_SERVICE_MEDIA_PROJECTION` · `POST_NOTIFICATIONS` (+ androidx 내부 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`)
- `aapt dump xmltree`: `OverlayService` `exported=false` · `foregroundServiceType=0x20`(mediaProjection)
- `apksigner verify --print-certs`: v2 서명 검증 통과, CN=Android Debug, 인증서 SHA-256 `c10db2e5dfdd1b43fce7249e69eee24c0af7c0a6a17ecbe72c1f5e0075e80a48`
- APK 안 `assets/game_data.json` 24,030 bytes · SHA-256 `e4e667c8137d74c70092be47d9c528fc3e76f5a771ba2cea68f65acf8a3ac62a` — PC 원본·매니페스트와 일치
- APK 안 ML Kit 한국어 번들 모델 확인: `assets/mlkit-google-ocr-models/gocr/gocr_models/line_recognition_legacy_mobile/Kore_ctc/…`, `lib/*/libmlkit_google_ocr_pipeline.so` (arm64-v8a · armeabi-v7a · x86 · x86_64)
- APK 크기 49,761,679 bytes · SHA-256 `f57ede7b5b77eaf93474b76172e326e389c911d0d290203c28317b5fcf6a87b2`
- APK 안 문자열(assets·res·dex)에 개인정보 금지 문자열(실명·연락처·AI 이름 등) 0건
- PC 회귀 확인: `python3 scripts/validate_data.py` 검증 통과, `python3 -m unittest discover -s tests` **152개 OK**(건너뜀 1 — 디스플레이 없는 환경의 UI 테스트)
