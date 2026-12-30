# 카제나 헬퍼 모바일 (Android) v1.1.2

카오스 제로 나이트메어 판단 보조 앱. **100% 읽기 전용** — 화면을 읽고 판단만 보여준다.
게임 조작·터치 주입·접근성 서비스·메모리 읽기·입력 자동화는 하지 않는다.

PC(`카제나 헬퍼 v0.5.3`)와 **같은 `game_data.json` 한 파일**을 쓰고, 같은 매칭·순위·D-Day 규칙을 쓴다.

| 항목 | 값 |
| --- | --- |
| 앱 이름 | `카제나 헬퍼 모바일` |
| 패키지명 | `com.skimgh.kazenahelper` |
| 버전 | `1.1.2` (`versionCode 9`) |
| 최소 / 대상 | Android 8.0 (API 26) / Android 14 (API 34) |
| 언어 | Kotlin 1.9.24 · AGP 8.5.2 · Gradle 8.7 · JDK 17 |
| OCR | Google ML Kit 한국어 번들 모델(`com.google.mlkit:text-recognition-korean:16.0.1`) — 온디바이스·오프라인 |
| 서명 | debug 키(CN=Android Debug, 인증서 SHA-256 `c10db2e5…0a48`) — 개인 설치용. 릴리스 키로 바꾸면 삭제 후 재설치가 필요해(체크리스트 소실) 공유·배포 결정 때 전환 |
| APK | `kazena-helper-mobile-v1.1.2.apk` — **49,870,974 bytes** (debug 서명), SHA-256 `c05d89c359912b4c1455ea572cfa7e3ecf665db0e4ccdd18b9bc067225aa9160` · v1.1.1은 49,838,202 bytes, SHA-256 `b19bfd7bec0dd2661650c8ac53d83636a5c32b212c45ecf7872c82fd40feec00` |

## v1.1.2 — 카드 제거·복제 화면 자동 인식 + DB에 없는 이벤트 안전 처리 (2026-12-30)

PC `v0.5.3`과 같은 규칙(`RemovalCopy.kt`·`Advisor.kt`·`ChaosGuide.kt`).

- **카드 제거 화면 자동 인식**: 헤더 `제거할 카드`·`삭제할 카드`(강한 헤더), `카드 제거`·`정화를 요구`·`1장 제거`(약한 표현).
  화면에서 읽은 카드를 `울브즈 베인`(저주·몬스터) → 내 파티 스타터(`화룡호신`·`속사탄`·`물의 화살`·`물의 보호막` 등)
  → 그 밖의 `제거 추천` → 여유 시(`화룡경천`) 순으로 순위 매기고, 핵심 카드(`일격`·`공방일체`·`승룡각`·
  `화룡의 보석`·`향족의 정신`·`숨돌리기`·`코왈스키 경`·`간식 시간`·복제 추천 카드)는 `유지! 제거 금지`로 경고한다.
- **카드 복제 화면 자동 인식**: `복제할 카드` 헤더. 같은 이름의 카드도 효과 문구로 변형을 구분한다 —
  메이린 `공방일체`는 `핸드로 이동`(번뜩임 2·II)이 `드로우 2`(기본형)보다 위. 내 파티 복제 우선
  (메이린 `공방일체 II` → `승룡각` → `화룡의 보석` → `향족의 정신`, 베로니카 `숨돌리기` → `코왈스키 경`,
  레이 `간식 시간`, 미카 `물의 근원`)을 최우선으로 하고, 제거 추천 카드는 복제 비추천으로 깎는다.
- **폴백**: 화면에서 카드 이름을 못 읽으면(헤더만 잡힘) 체크 탭 파티 기준 제거·복제 우선순위 목록을
  오버레이에 바로 보여준다. 파티가 없으면 역할별 기본(딜러/서포터/탱커).
- **메이린 제거 메모**: `화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지`.
- **DB에 없는 이벤트 오매칭 수정**: 실제 화면 `성서의 감시자`가 DB의 `금서의 감시자`로 퍼지 오매칭되던 문제를 고쳤다.
  이벤트 이름 퍼지 매칭은 8자 이상·유사도 0.9 이상일 때만 받고, 화면이 `이벤트 [다른 이름]`을 가리키면 퍼지 매칭을
  버린다. 매칭되는 이벤트가 없으면 `이벤트 DB에 없는 이벤트`라고 분명히 말하고 화면 선택지 문구만으로 비교한다
  (`체력 10% 감소` 비용 규칙 추가 → `선택 카드 1장 번뜩임`이 1순위).
- 단위 테스트 14개(`RemovalCopyTest`) 추가 — **176개 전부 통과**, `lintDebug` 0 errors. versionCode 9, versionName 1.1.2,
  같은 debug 서명(`c10db2e5…0a48` · 기존 앱 위 덮어쓰기 가능).

## v1.1.1 — 번뜩임 효과 점수 수정: 추가 타격·코스트 효율 (2026-12-30)

- 메이린 `승룡각` 번뜩임 3선택(실제 화면)에서 `피해 200%`(2코)를 `연속: 타격 2회 추가`(1코)보다 높게 봐
  가운데를 권하던 오판을 고쳤다(PC v0.5.2와 같은 규칙, `Matching.kt`).
- `타격 N회 추가` / `N회 추가 타격`을 타격 횟수 증가로 점수에 넣는다.
  `연속:`은 총 타격 (N+1)회로 크게(10점/타), `다음 발동하는 ... 카드`는 작게(기본 공격 5·열정 7·공통 6점/타),
  `~수만큼 타격 1회 추가`는 확장형(54점, 최대 N회는 비례), 조건부 7점/타, 확률 3점/타.
- 코스트 효율(AP) 보정: 1코스트 초과 카드는 `÷(1 + 0.35 × (코스트-1))` (2코 ÷1.35, 3코 ÷1.7 …).
  이제 `2코 피해 200%`(42.2)는 `1코 피해 100%`(42.0)와 비슷한 효율로 묶인다. 0코스트 +18은 그대로.
- OCR이 콜론·줄바꿈·띄어쓰기를 흘려도(`연속 타격\n2회 추가`, `1*장의` 누락) 같은 규칙으로 읽는다.
- 결과: 실제 화면(왼쪽 승룡각 IV / 가운데 III / 오른쪽 I) `52.0 / 47.4 / 66.0` → **오른쪽 승룡각 I 1순위**,
  `승룡각 V`가 섞이면 **76.7**로 V가 1순위(승룡각 I 66.0).
- 이유 표시에 `연속: 타격 2회 추가 (총 타격 3회)`, `2코스트 카드 — AP 효율 보정 (÷1.35)`가 찍힌다.
- 단위 테스트 16개(`ExtraHitsCostTest`) 추가 — 162개 전부 통과, lint 0 errors / 4 warnings.

## v1.1.0 — 이벤트·장비·번뜩임 즉답 (2026-12-29)

- **검색 탭 추가**: 이벤트(75개·10개 지역)·장비(512종)·번뜩임(41명 고유 카드 211장·번뜩임 820종)을
  이름·효과 문구 일부로 1초 만에 찾고, 내 파티 3명 기준 추천과 획득처를 보여준다. `이벤트 목록` 버튼으로 전체 목록도 본다.
- **오버레이 즉답**: 버블을 누르면 화면을 읽어 아래를 우선순위로 띄운다.
  1. 번뜩임 3선택: OCR 3칸을 CZN 길잡이 실제 효과 문구와 퍼지 매칭해 보정한 뒤 기존 점수 + 내 파티 역할 보정으로 1순위·이유·보정 문구 표시
  2. 카오스 '?' 이벤트: 이벤트 이름/선택지/보상 장비가 잡히면 단계별 `선택지 → 보상 장비(등급) → 파티원 추천!`
  3. 장비 '누구 주지': `guide.gear` 추천 장비면 `★ 추천 1순위 [추천 장비]`, 아니면 역할·효과 키워드로 맞는 파티원
- **캐릭·카드 탭**: 전투원 상세에 고유 카드·번뜩임 1~5 실제 효과, 추천 장비(무기/방어구/장신구), 추천 파트너 추가
- **수동 판정·스크린샷 인식**도 같은 `Advisor`를 써서 이벤트·번뜩임·장비를 먼저 판정한다
- 하단 탭 5개: `홈·오버레이` · `검색` · `캐릭·카드` · `체크` · `일정·쿠폰` (유니코드 이모지 없음)
- 새 코드: `Advisor.kt`(이벤트·장비·번뜩임 조언), `Roles.kt`(역할 가중치·효과 키워드) — PC `advisor.py`·`roles.py` 이식

## 기능

### 0. 검색 (v1.1.0)
- 검색어를 적고 `검색` → 이벤트·장비·고유 카드/번뜩임을 한 번에 찾는다. 결과는 내 파티(체크 탭 즐겨찾기 3명) 기준 추천 포함
- `이벤트 목록` → 75개 이벤트를 지역별로 나열

### 1. 홈 · 오버레이
- **3초 사용법 카드**(v1.0.1): 앱을 처음 열어도 무엇을 하는 앱인지 바로 보이도록 `게임 중 버블 톡 / 캐릭·카드 탭 / 체크·일정 탭` 세 줄로 설명
- **내 파티 제거·선택 한눈에 카드**(v1.0.1): 체크 탭의 즐겨찾기 파티를 기준으로 전투원별 `제거 추천`·`선택·복제 우선`을 한눈에. 파티가 없으면 역할별(딜러/서포터/탱커) 기본 가이드
  - `ChaosGuide.kt`가 `game_data.json`의 `save_data`(시작 카드 제거 / 복제 N회 / 그 밖의 제거), `copy_cards`·`remove_cards`, `job_role`에서 뽑는다. 메이린·베로니카·레이·미카는 카드 목록과 대조해 확인한 특수 메모를 우선한다.
- **카오스 길 선택(동선 가이드) 카드**(v1.0.1): 기본 순서 `물음표(사건) → 상점(노랑) → 엘리트(보라) → 일반 전투(빨강)`, 1층(외곽)·2층(중심부) 요령, 핵심 팁(1명 집중 육성·회복으로 스트레스 낮추기·붕괴 시 `기억 소거` 대신 `심리 상담`)
- **플로팅 버블**: `오버레이 시작` → 화면 캡처 동의 후 화면 가장자리에 작은 버블이 뜬다.
  - 드래그: 이동(놓으면 좌우 가장자리로 붙음)
  - 한 번 누르기: 결과 배지·공략 카드·버블을 먼저 숨기고(자기 자신을 OCR하지 않게, 창에
    `FLAG_SECURE`도 적용), 큐의 오래된 프레임을 버린 뒤 **숨긴 뒤 새로 도착한 프레임만**
    캡처 → 왼쪽/가운데/오른쪽 **3칸 분할 OCR** → 선택지 이름을 못 찾으면
    **전체 화면 OCR 자동 재시도** → 순위 판정. 회전·해상도 변경 시 캡처 크기와 버블 범위를
    현재 디스플레이 기준으로 다시 맞춘다
  - 길게 누르기(또는 결과 배지의 `공략` 버튼, v1.0.1): 게임 위에 **내 파티 공략 카드**를 띄운다 — 즐겨찾기 파티의 전투원별 `제거`·`선택` 한 줄과 `동선 한 줄`(`1층 엘리트·상점 제거 → 2층 물음표 → 붕괴 시 심리 상담`), `닫기`로 바로 닫히고 30초 뒤 자동으로 사라짐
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
  (v1.0.1: `내 파티를 골라 두면 인식 결과에 표시돼` / `목표 카드를 골라 두면 인식 결과에 표시돼`로 쉬운 말로 다듬음)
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
  4. 기준일 단조성 검사: 번들·기존 캐시보다 오래된 다운그레이드와 먼 미래 기준일은 거절
     (먼 미래 캐시는 무시하고 정상 데이터로 덮어쓸 수 있다)
  5. 통과한 데이터만 `filesDir/kazena-helper-game-data.json` 에 **원자적 저장**(tmp → rename)
  6. 실패·오프라인·검증 실패는 조용히 번들 데이터로 폴백(시작을 막지 않음)
- 리다이렉트는 자동 추적을 끄고 매 홉마다 최종 주소를 재검사한다. 다른 호스트로 튀면 실패 처리.
  SHA-256은 같은 출처 매니페스트와의 손상 검사일 뿐 진위 보증이 아니며, 신뢰 경계는
  https + `raw.githubusercontent.com/skimgh20/Kazena-helper/` 경로 제한이다.
- 받은 데이터는 LF로 정규화한 뒤 크기·SHA-256을 비교한다(CRLF 커밋에도 동기화 유지).
- 앱 시작 시 하루 1회 백그라운드 자동 확인(일정 탭에서 끌 수 있음, 실패하면 그날 완료로
  표시하지 않아 다음 실행 때 재시도) + 일정 탭 수동 `데이터 동기화`
- 백업 제외: `allowBackup=false` + 백업/기기전송 규칙으로 전부 제외. release 빌드는
  `debuggable=false`(단, 서명 설정이 없어 `assembleRelease`는 미서명 APK)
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
- 캡처는 오버레이를 숨긴 뒤 새 프레임이 도착해야 한다. 정지 화면에서 새 프레임이 안 오면 "화면을 살짝 움직인 뒤 다시 눌러줘" 안내를 띄운다(실기기 확인 필요).
- 배지·오버레이·ML Kit 모델이 들어가 APK가 약 49.6MB다(한국어 OCR 번들 모델·네이티브 파이프라인 포함, 오프라인용).
- 원격 동기화로 받은 데이터는 다음 `build`가 아니라 앱 안 캐시에만 반영된다(앱 재시작 후에도 유지).
- 최초 버전(v1.0.0)에는 PC의 "보유 목록(owned)"은 없다. 체크리스트 즐겨찾기는 표시용이며 점수에는 영향이 없다.

## 하단 탭바 (v1.0.1 수정)
- 4칸 모두 `layout_weight=1`·`layout_width=0dp`인 같은 폭 탭 컨테이너
- 표시선(20×3dp)과 라벨은 **같은 탭 컨테이너의 가운데 정렬**로만 배치(따로 계산한 오프셋 없음)
- 라벨은 한 줄(`singleLine`) + 자동 크기 조절(9~12sp)이라 320·360·412dp 폭에서도 줄바꿈·말줄임 없음
- 탭당 최소 높이 48dp(터치 영역), 좌우 8dp 여백, 라벨 `홈·오버레이 / 캐릭·카드 / 체크 / 일정·쿠폰`
- `WindowCompat.setDecorFitsSystemWindows(window, false)` + `WindowInsetsCompat`으로 상태 바·디스플레이 컷아웃·내비게이션 바·IME 인셋을 루트 패딩에 반영 → 3버튼 내비게이션 위에 탭바가 항상 올라앉음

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
│  │  ├─ ChaosGuide.kt      ← 카오스 제거·선택 공략(특수 4명 + save_data 파싱 + 역할 폴백)
│  │  ├─ SlotOcr.kt         ← 3칸 분할 기하·전체 화면 폴백·Analyzer
│  │  ├─ MlKitOcr.kt        ← ML Kit 한국어 번들 OCR(온디바이스)
│  │  ├─ OverlayService.kt  ← mediaProjection 전경 서비스·버블·결과 배지
│  │  ├─ MainActivity.kt    ← 4탭 다크 테마 UI(이모지 없음)
│  │  └─ Ui.kt              ← 색·카드·배지·칩(FlowLayout) 도우미
│  ├─ res/values (colors·themes·strings) · drawable(벡터 아이콘) · mipmap-anydpi(adaptive icon)
│  └─ AndroidManifest.xml
├─ app/src/test/java/com/skimgh/kazenahelper/ ← Robolectric/JUnit 단위 테스트 111개
├─ tools/sync_assets.py                        ← PC 데이터 → Android assets 동기화·매니페스트 검증
└─ docs/release-notes-v1.0.0.md · release-notes-v1.0.1.md · release-notes-v1.0.2.md
```

## 빌드 · 테스트

```bash
export JAVA_HOME=<JDK 17 경로>
export ANDROID_HOME=<Android SDK 경로>
# android/local.properties: sdk.dir=<Android SDK 경로>

cd android
./gradlew --no-daemon testDebugUnitTest assembleDebug
# 결과 APK: app/build/outputs/apk/debug/app-debug.apk
```

### 테스트 111개 (v1.0.2 기준)

| 테스트 | 개수 | 내용 |
| --- | --- | --- |
| `GameDataTest` | 23 | 번들 JSON ↔ 매니페스트(크기·SHA-256), 스키마 검사 통과·불량 데이터 거절, 오를레아 고유 카드, 누락 카드·복제/제거 태그, 활성 8명, 혼합 경고, 조사 경계, 짧은 이름 오탐 방지, 별칭, 오인식 허용, 체크리스트 표시가 점수를 바꾸지 않음, 개인정보 금지 문자열 없음 |
| `LogicScheduleTest` | 25 | 조합 상태(완성/한 명 부족/멀음·대안), 추천(역할·육성 순서), 리세 판정, D-Day(D-4/D-3/오늘 마감/마감·urgent), ROAD2027MAP 기한, 픽업·이벤트 상태, 배지 문구·스타일, 기간 표기, 3칸 분할 기하 4종, 분할→전체 폴백 3종, `Analyzer` 오케스트레이션, 이유 한 줄 |
| `ChecklistRepositoryTest` | 15 | 체크리스트 정리(중복·모르는 이름·빈 값 제거), SharedPreferences 저장·토글·해제, 깨진 저장값 무시, 번들 로드, 조작된 캐시 무시, 원격 동기화 SHA-256 검증·캐시 저장, 잘못된 해시/크기/스키마/JSON/매니페스트 거절, 오프라인 폴백, 더 새로운 검증 캐시 사용, 허용 호스트 제한, LF 줄바꿈 해시 정규화 |
| `MainActivityTest` | 16 | 매니페스트 권한·`mediaProjection` 전경 서비스·접근성/마이크 권한 없음, 중립 문자열, 홈 탭 오버레이·권한 체크리스트, 권한 없을 때 설정 안내, 수동 판정, 캐릭·카드 검색·펼침·직업 필터·특별 구조 요청 풀, 체크 탭 프리셋·칩·목표 카드·조합 현황·전체 해제, 일정 탭 쿠폰·D-Day 배지·코드 복사·동기화 버튼, 탭 전환 데이터, **3초 사용법·내 파티 공략·카오스 동선 가이드 카드**, 체크 탭 쉬운 말 부제, 개인정보 문자열 없음 |
| `ChaosGuideTest` | 11 | 카오스 동선 상수, 파티 없음→역할별 기본(딜러/서포터/탱커), 특수 메모 4명(메이린·베로니카·레이·미카) 정확값, 특수 메모 카드 이름을 `game_data.json` 카드 목록과 대조, `save_data` 제거·복제 파싱(하이데마리·힐데·테네브리아), 에테아 "모두 제거" 파싱, 휴고 역할 폴백+확인된 카드, 카드 데이터 없는 루카스·니아 역할 폴백, 42명 전원 메모 비어 있지 않음, 즐겨찾기 순서 유지 |
| `AuditFixesTest` | 17 | 리다이렉트 호스트 재검사, 기준일 단조성(다운그레이드·먼 미래 거절·미래 캐시 무시/덮어쓰기), CRLF 동기화, 캐시 크기 상한, 검증기 개수·길이 상한, OCR 축소 치수, 프레임 신선도, 방향 보정·버블 범위, prefs 타입 방어, 백업 제외, 홈 문구 정직성, 수동 입력 보존, 자동 동기화 토글 |
| `TabBarLayoutTest` | 4 | 320·360·412dp에서 4탭 동일 폭(차이 ≤1px), 표시선·라벨·탭 칸 중심 차이 ≤1px, 좌우 여백 ≥8dp, 탭 48dp 터치, 한 줄·말줄임 0·글자 넘침 0, 라벨/탭 겹침 0, 활성 탭 하나만 민트 표시선, 탭 라벨·v1.0.2 배지, 시스템 바·IME 인셋으로 탭바가 내비게이션 바 위에 위치, 홈/체크 가이드 카드 360dp 넘침 0·이모지 0 |

## 검증 결과 (2026-12-27, v1.0.2)

- `./gradlew --no-daemon lintDebug` → **BUILD SUCCESSFUL**, **0 errors, 4 warnings**(모두 새 라이브러리 버전 안내 `GradleDependency` — 오프라인 캐시 유지로 그대로 둠)
- `./gradlew --no-daemon testDebugUnitTest` → **BUILD SUCCESSFUL**, 단위 테스트 **111개 전부 통과**(실패 0 · 오류 0 · 건너뜀 0)
  - `AuditFixesTest` 17 · `ChaosGuideTest` 11 · `ChecklistRepositoryTest` 15 · `GameDataTest` 23 · `LogicScheduleTest` 25 · `MainActivityTest` 16 · `TabBarLayoutTest` 4
- `./gradlew --no-daemon clean assembleDebug` → **BUILD SUCCESSFUL**
- 빌드 환경 첫 컴파일에서 `syncWith { … }` 트레일링 람다가 새 두 번째 인자(`today: LocalDate`)로 바인딩돼 컴파일 오류가 나 `syncWith(fetch = { … })` 이름 인자로 고쳤다(`DataRepository.sync()`, `ChecklistRepositoryTest`). 동작 변화 없음. `OverlayService`의 중첩 `post` 라벨 모호 경고도 정리
- `aapt dump badging`: `package: name='com.skimgh.kazenahelper' versionCode='3' versionName='1.0.2'`, `sdkVersion:'26'`, `targetSdkVersion:'34'`, `application-label:'카제나 헬퍼 모바일'`
  - 권한: `INTERNET` · `ACCESS_NETWORK_STATE` · `SYSTEM_ALERT_WINDOW` · `FOREGROUND_SERVICE` · `FOREGROUND_SERVICE_MEDIA_PROJECTION` · `POST_NOTIFICATIONS` (+ androidx 내부 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`)
- `aapt dump xmltree`: `allowBackup=false` · `fullBackupContent`·`dataExtractionRules` 지정 · `OverlayService` `exported=false` · `foregroundServiceType=0x20`(mediaProjection)
- `apksigner verify --print-certs`: v2 서명 검증 통과, CN=Android Debug, 인증서 SHA-256 `c10db2e5dfdd1b43fce7249e69eee24c0af7c0a6a17ecbe72c1f5e0075e80a48` — v1.0.1·v1.0.0 APK와 동일(기존 앱 위에 덮어쓰기 설치 가능)
- APK 안 `assets/game_data.json` 24,030 bytes · SHA-256 `e4e667c8137d74c70092be47d9c528fc3e76f5a771ba2cea68f65acf8a3ac62a` — PC 원본·매니페스트와 일치
- APK 안 ML Kit 한국어 번들 모델 확인: `assets/mlkit-google-ocr-models/gocr/gocr_models/line_recognition_legacy_mobile/Kore_ctc/…`, `lib/*/libmlkit_google_ocr_pipeline.so` (arm64-v8a · armeabi-v7a · x86 · x86_64)
- APK 크기 49,659,710 bytes · SHA-256 `473f8f408bacb6b653e535e39b2e4cd6d426af926404b0c5ae347e80febb4241`
- APK 안 문자열(assets·res·dex)에 개인정보 금지 문자열(실명·연락처·AI 이름 등) 0건
- PC 회귀 확인: `python3 scripts/validate_data.py` 검증 통과, `python3 -m unittest discover -s tests` **185개 OK**(건너뜀 1 — 디스플레이 없는 환경의 UI 테스트)

### 이전 기록 (v1.0.1, 2026-12-27)

- `testDebugUnitTest` 94개 전부 통과 · `lintDebug` 0 errors, 4 warnings · APK 49,658,497 bytes · SHA-256 `274d60e4d74675788acd8b643e4db75d5e45479b673586abaae8cd4b1a7fb662`
