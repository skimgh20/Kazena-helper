"""인식 텍스트에서 전투원·카드 이름 매칭 + 선택지 순위 매기기.

원칙: 근거가 없으면 미확인이라고 표시한다. 점수는 확인된 데이터
(티어/리세 판정/세이브 데이터 추천/보유 맥락)에서만 나온다.
"""

import re

from . import data, logic

_PUNCT = re.compile(r"[\s·・:：/\\|()\[\]{}<>\"'`~!@#$%^&*+=,.;?_-]+")


def normalize(text):
    """공백·구두점을 지워 비교용 문자열로 만든다."""
    return _PUNCT.sub("", str(text or ""))


def edit_distance(a, b, limit=2):
    """레벤슈타인 거리. limit를 넘으면 limit+1을 돌려준다(조기 종료)."""
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        best = cur[0]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
            best = min(best, cur[-1])
        if best > limit:
            return limit + 1
        prev = cur
    return prev[-1]


def match_names(text, names):
    """텍스트에서 이름들을 찾는다.

    반환: [{"name": 이름, "matched": 실제 매칭된 글자, "exact": bool,
            "pos": 정규화 텍스트에서 위치}, ...] 위치순.
    - 정확히 들어 있으면 exact=True
    - 4글자 이상 이름은 1글자 오인식까지 허용(exact=False)
    - 2글자 이하 이름은 오인식 허용 안 함 (오탐 방지)
    같은 이름이 여러 번 나와도 한 번만 돌려준다.
    """
    haystack = normalize(text)
    if not haystack:
        return []
    raw = str(text or "")
    results = []
    seen = set()
    occupied = []  # 이미 매칭된 구간 (시작, 끝). 겹치는 매칭은 오탐으로 본다.

    def overlaps(start, end):
        return any(start < o_end and o_start < end for o_start, o_end in occupied)

    # 긴 이름 먼저 찾아야 '진혼의 탄환 : 종언' 같은 긴 이름이 짧은 이름에 안 먹힌다.
    # 예: '베로니카' 안의 '로니카'가 '아니카' 오인식으로 딸려 나오는 것을 막는다.
    ordered = sorted(names, key=len, reverse=True)
    # 정확 매칭을 전부 먼저 한다. 안 그러면 '흑운 오의 : 참' 퍼지가
    # '흑운 오의 : 잔' 정확 매칭 자리를 먼저 차지해 버린다.
    for pass_fuzzy in (False, True):
     for name in ordered:
         needle = normalize(name)
         if not needle or name in seen:
             continue
         if len(needle) <= 2:
             # '플레이' 속 '레이', '그린' 속 '린' 같은 부분 문자열 오탐 방지:
             # 앞뒤가 한글이 아닌 자리(단어 경계)에서만 인정한다.
             pos = -1
             for m in re.finditer(
                 r"(?<![가-힣])" + re.escape(needle) + r"(?![가-힣])", raw
             ):
                 # '구원\n의 빛'처럼 줄바꿈 뒤 조사가 이어지면 구의 일부다.
                 rest = raw[m.end():].lstrip()
                 if re.match(r"(의|을|를|이|가|은|는|에|와|과|도|만|로|으로)"
                             r"(?![가-힣])", rest):
                     continue
                 cand = len(normalize(raw[: m.start()]))
                 if not overlaps(cand, cand + len(needle)):
                     pos = cand
                     break
         else:
             pos = haystack.find(needle)
             while pos >= 0 and overlaps(pos, pos + len(needle)):
                 pos = haystack.find(needle, pos + 1)
         if pos >= 0:
             results.append({"name": name, "matched": needle, "exact": True, "pos": pos})
             occupied.append((pos, pos + len(needle)))
             seen.add(name)
             continue
         if pass_fuzzy and len(needle) >= 4:
             best = None
             for start in range(0, len(haystack) - len(needle) + 1):
                 if overlaps(start, start + len(needle)):
                     continue
                 window = haystack[start:start + len(needle)]
                 if edit_distance(window, needle, limit=1) <= 1:
                     best = (start, window)
                     break
             if best is not None:
                 results.append(
                     {"name": name, "matched": best[1], "exact": False, "pos": best[0]}
                 )
                 occupied.append((best[0], best[0] + len(needle)))
                 seen.add(name)
    results.sort(key=lambda r: (r["pos"], -len(r["name"])))
    return results


def _combatant_choice(match, owned, targets=()):
    name = match["name"]
    score = 0
    reasons = []
    tier = data.TIER.get(name)
    if tier:
        score += {"S+": 60, "S": 48, "A+": 36}.get(tier, 24)
        reasons.append(f"티어 {tier} (2026-12 갤러리 종합)")
    else:
        reasons.append("티어 미확인")
    verdict = logic.reroll_verdict(name)
    if verdict:
        score += {"정착": 15, "정착 가능": 8, "리세 고민": -10}[verdict[0]]
        reasons.append(f"리세 판정 {verdict[0]}")
    if name in owned:
        score += 5
        reasons.append("이미 보유 중")
    else:
        # 보유 목록에 이 전투원을 더하면 완성되는 조합이 있는지
        before = {c["name"] for c in logic.recommend(sorted(owned))["complete"]}
        after = {c["name"] for c in logic.recommend(sorted(owned | {name}))["complete"]}
        new_combos = sorted(after - before)
        if new_combos:
            score += 15
            shown = ", ".join(new_combos[:3])
            if len(new_combos) > 3:
                shown += f" 외 {len(new_combos) - 3}개"
            reasons.append("얻으면 조합 완성: " + shown)
    if not match["exact"]:
        reasons.append(f"오인식 추정 매칭 ('{match['matched']}')")
    if name in targets:
        reasons.append("체크리스트 즐겨찾기 전투원")
    return {
        "kind": "전투원",
        "name": name,
        "score": score,
        "reasons": reasons,
        "exact": match["exact"],
        "known": bool(tier or verdict),
    }


def _card_choice(match, card_info, targets=()):
    name = match["name"]
    info = card_info.get(name, {})
    score = 0
    reasons = []
    owner = info.get("owner")
    if owner:
        reasons.append(f"{owner} 카드")
    tag = info.get("tag")
    if tag == "복제 추천":
        score += 30
        reasons.append("세이브 데이터 복제 추천 카드")
    elif tag == "제거 추천":
        score -= 20
        reasons.append("세이브 데이터 제거 추천 카드")
    elif tag == "핵심":
        score += 20
        reasons.append("핵심 카드로 확인됨")
    elif tag:
        reasons.append(tag)
    if info.get("note"):
        reasons.append(info["note"])
    if not reasons:
        reasons.append("카드 추천 데이터 미확인")
    if not match["exact"]:
        reasons.append(f"오인식 추정 매칭 ('{match['matched']}')")
    if name in targets:
        reasons.append("체크리스트 목표 카드")
    return {
        "kind": "카드",
        "name": name,
        "score": score,
        "reasons": reasons,
        "exact": match["exact"],
        "known": bool(tag),
    }


CHOICE_SEPARATOR = "---선택지---"

# ---------- v0.5.5: 저주·상태이상 카드 페널티, 장비 보상 문구 보강 ----------
# 2026-12-30 카오스 '운명 선택' 실제 화면(탐구/도벽/공전)을 기존 규칙이 오판했다.
#  - '저주 카드 빈혈을 1장\n획득합니다.'는 줄바꿈 때문에 저주 페널티(−40)가 빠졌다.
#  - '상태이상 카드\n과부하를 1장 생성합니다.'는 페널티 규칙이 없어 오히려 생성 +8 이득으로 봤다.
#  - '무작위 희귀 장비를 2개\n획득합니다.'는 점수 규칙이 아예 없었고,
#    '기본 카드를 1장까지\n선택하여 제거합니다.'도 제거 +16을 못 받았다.
_CREATE_RULE_PATTERN = r"생성"
# 일반 장비 획득 문구: '장비 획득', '장비 [이름] 획득', '장비를 2개\n획득'처럼
# 조사·개수가 끼는 형태까지 받는다.
_GEAR_ACQUIRE_PATTERN = (
    r"희귀\s*[~\-–]\s*전설[^.\n]{0,10}장비|장비[를을]?\s*\d*\s*개?\s*획득|장비\s*\["
)
_STATUS_CARD_PATTERN = r"상태이상\s*카드[^.]{0,24}?(?:생성|획득|추가|받)"
_CURSE_CARD_PATTERN = (
    r"저주\s*카드[^.]{0,30}?(?:획득|추가|강제|생성|받)|저주\s*카드[^\n]{0,12}?\d+\s*장"
)
_STATUS_CARD_RE = re.compile(_STATUS_CARD_PATTERN)
_RARE_GEAR_RE = re.compile(r"(?<![-~–])희귀\s*장비")
_LEGENDARY_GEAR_RE = re.compile(r"(?<![-~–])전설\s*장비")
_RARE_GEAR_COUNT_RE = re.compile(r"희귀\s*장비[를을]?\s*(\d+)\s*개")
_RARE_GEAR_POINTS = 12
_RARE_GEAR_CAP = 3

# 운명·장비·이벤트처럼 이름 데이터가 없는 선택지는 효과 문구로 비교한다.
# 점수는 문구에 적힌 효과의 상대 비교용이며, 카드 자체 등급 데이터가 아니다.
_EFFECT_RULES = [
    # (정규식, 점수, 이유) — 점수가 None이면 숫자 캡처로 계산한다.
    (r"비용[이가은는]?\s*0|코스트\s*0|비용\s*0[이가]", 40, "비용 0 효과"),
    (r"비용[이가은는]?\s*(줄|감소|낮아)", 25, "비용 감소 효과"),
    (r"비용[이가은는]?\s*\d+\s*(증가|늘어|올라)|비용\s*증가|페널티", -35, "비용 증가 페널티"),
    (r"(운명|카드|갈래)\s*\d+\s*(개|장|갈래)?\s*중\s*1\s*(개|장|갈래)?\s*(선택|획득)?", 30, "여러 개 중 1개 고르는 선택권"),
    (r"희귀\s*운명", 25, "희귀 운명 획득"),
    (r"전설\s*(장비|카드|운명)", 25, "전설 등급 보상"),
    (_GEAR_ACQUIRE_PATTERN, 30, "장비 획득"),
    (r"신\s*번뜩임", 65, "신 번뜩임 부여 (희귀)"),
    (r"세이크리드\s*번뜩임", 55, "세이크리드 번뜩임 부여 (희귀)"),
    (r"(?<!신\s)(?<!세이크리드\s)번뜩임\s*(부여|획득)?", 25, "번뜩임 부여"),
    (r"스트레스\s*\d*\s*감소", 8, "스트레스 감소"),
    (r"열정\s*약점|약점\s*\d+", 6, "약점 부여"),
    (r"잔불", 4, "잔불 부여"),
    (r"강인도\s*피해", 3, "강인도 피해"),
    (r"취약\s*\d+", 6, "취약 부여"),
    (r"약화\s*\d+", 6, "약화 부여"),
    (r"회피\s*\d+", 6, "회피 이득"),
    (r"불굴\s*\d+", 10, "불굴 이득"),
    (r"개전", 30, "개전 (전투 시작부터 발동)"),
    (r"유일", 12, "유일 카드"),
    (r"소멸\s*2", 15, "소멸 2 (두 번 사용 가능)"),
    (r"소멸(?!\s*2)", -25, "소멸 (한 번 쓰고 사라짐)"),
    # 무작위 보상 자체(장비·운명 선택)는 페널티가 아니다. 버프가
    # 무작위 카드에 붙어 원하는 카드에 안 갈 때만 깎는다.
    (r"무작위[^.\n]{0,14}카드[^.\n]{0,24}(피해|증가|강화)", -20,
     "무작위 카드에 붙어 원하는 곳에 안 감"),
    (_CURSE_CARD_PATTERN, -40, "저주 카드 강제 획득"),
    (_STATUS_CARD_PATTERN, -25, "상태이상 카드 생성 페널티"),
    (r"카드\s*\d*\s*장\s*복제|선택\s*카드\s*복제", 10, "카드 복제 (덱이 불어남)"),
    (r"선택\s*카드\s*제거|카드\s*제거", 16, "카드 제거 (덱 압축)"),
    (_CREATE_RULE_PATTERN, 8, "카드 생성 효과"),
    (r"드로우|카드[를을]?\s*\d*\s*장\s*(뽑|드로우)", 20, "드로우 효과"),
    (r"(AP|행동력)[이가은는]?\s*\d*\s*(획득|회복|증가|얻)", 25, "행동력(AP) 이득"),
    (r"에고\s*포인트", 15, "에고 포인트 이득"),
    (r"이벤트\s*\[?.*\]?\s*발생", 5, "이벤트 발생 (결과 미확인)"),
]

# 숫자 크기가 곧 가치인 효과는 수치에 비례해 점수를 준다.
# (정규식, 1당 점수, 상한, 이유 틀) — '감소'가 뒤따르면 이득이 아니다.
_NUMERIC_RULES = [
    (r"사기\s*(\d+)(?!\s*감소)", 13, 4, "사기 {} 이득"),
    (r"결의\s*(\d+)(?!\s*감소)", 9, 4, "결의 {} 이득"),
    # v0.5.5: '카드를 1장까지\n선택하여 제거'처럼 조사·'까지'·'선택하여'가 끼는 형태도 잡는다.
    (r"카드[를을]?\s*(\d+)\s*장(?:까지)?\s*(?:선택하여\s*|선택\s*)?제거", 16, 3,
     "카드 {}장 제거 (덱 압축)"),
    (r"피해\s*감소\s*(\d+)", 4, 4, "피해 감소 {}"),
    (r"스트레스\s*(\d+)\s*증가", -6, 10, "스트레스 {} 증가"),
    # v0.5.3: 체력 감소는 실제 비용이다(예: `체력 10% 감소, 이벤트 발생` 선택지).
    (r"체력\s*(\d+)\s*%?\s*감소", -2, 10, "체력 {}% 감소 비용"),
]

# ---------- v0.5.2: 추가 타격·코스트 효율 규칙 ----------
# 2026-12-30 메이린 '승룡각' 번뜩임 3선택(실제 화면)을 기존 규칙이 오판했다.
#  - '연속: 타격 2회 추가'(1코)를 '피해 200%'(2코)보다 낮게 봐서, 피해 %만
#    큰 가운데를 권했다. '타격 N회 추가'는 타격 횟수 자체를 늘린다.
#  - 같은 피해라도 코스트가 높으면 AP 대비 효율이 떨어지므로 나눠 보정한다.
#    (2코 피해 200% ≈ 1코 피해 100%, 코스트만으로 앞서지 않게)
# '타격 N회 추가' / 'N회 추가 타격' 모두 잡고, OCR이 줄바꿈·콜론을 흘려도
# ('연속 타격\n2회 추가') 같은 규칙으로 읽는다.
_EXTRA_HIT_RE = re.compile(
    r"(?:타\s*격|타각)\s*(\d+)\s*회\s*추\s*가"
    r"|(\d+)\s*회\s*추\s*가\s*(?:타\s*격|타각)")
_EXTRA_HIT_CAP_RE = re.compile(r"최대\s*(\d+)\s*회")
_CHAIN_RE = re.compile(r"연\s*[속숙]")
_EXTRA_HIT_W = {
    "chain": 10.0,        # 연속: 타격 N회 추가 — 매번 붙는 추가 타격, 타격 (N+1)회
    "next": 6.0,          # 다음 발동하는 카드 타격 N회 추가 — 다음 카드 1장에만
    "next_basic": 5.0,    # 다음 기본 공격 카드 — 대상이 좁아 조금 낮게
    "next_passion": 7.0,  # 다음 열정 카드 — 범위가 넓어 조금 높게
    "scale": 54.0,        # ~수만큼 타격 1회 추가 — 조건 수만큼 늘어남 (최대 N회로 비례)
    "cond": 7.0,          # 상태·조건 충족 시 타격 N회 추가
    "chance": 3.0,        # 확률로 타격 N회 추가
}
_COST_AP_SLOPE = 0.35    # 코스트 1 초과분 1당 AP 효율 나눗셈 (+35%)


def _card_cost(text):
    """첫 줄의 카드 비용 표기('0'~'9', 'X'). 없으면 None.

    OCR이 '2 승룡각'처럼 비용과 이름을 한 줄로 읽어도 비용만 꺼낸다.
    '1턴간 ...'처럼 숫자 뒤에 글자가 바로 오면 비용으로 보지 않는다.
    """
    for raw in str(text or "").splitlines():
        line = raw.strip()
        if not line:
            continue
        m = re.match(r"^([0-9Xx])(?:\s|$)", line)
        return m.group(1) if m else None
    return None


def _extra_hit_bonus(text):
    """'타격 N회 추가' 효과의 점수와 이유. 없으면 (0.0, [])."""
    score = 0.0
    reasons = []
    flat = str(text or "").replace("\n", " ")
    for m in _EXTRA_HIT_RE.finditer(str(text or "")):
        n = int(m.group(1) or m.group(2))
        before = flat[max(0, m.start() - 44):m.start()]
        after = flat[m.end():m.end() + 18]
        cap_m = _EXTRA_HIT_CAP_RE.search(after)
        cap = int(cap_m.group(1)) if cap_m else None
        idx_next = before.rfind("다음")
        if idx_next >= 0 and len(before) - idx_next <= 40:
            span = before[idx_next:] + " " + after
            if "기본" in span:
                score += n * _EXTRA_HIT_W["next_basic"]
                reasons.append(f"다음 기본 공격 카드에 타격 {n}회 추가 (대상이 좁음)")
            elif "열정" in span:
                score += n * _EXTRA_HIT_W["next_passion"]
                reasons.append(f"다음 열정 카드에 타격 {n}회 추가")
            else:
                score += n * _EXTRA_HIT_W["next"]
                reasons.append(f"다음 카드에 타격 {n}회 추가")
            continue
        idx_scale = before.rfind("수만큼")
        if idx_scale >= 0 and len(before) - idx_scale <= 30:
            score += _EXTRA_HIT_W["scale"] * (min(cap, 5) / 5 if cap else 1.0)
            reasons.append(f"조건 수만큼 타격 {n}회 추가"
                           + (f" (최대 {cap}회)" if cap else ""))
            continue
        chains = list(_CHAIN_RE.finditer(before))
        if chains and len(before) - chains[-1].start() <= 12:
            score += n * _EXTRA_HIT_W["chain"]
            reasons.append(f"연속: 타격 {n}회 추가 (총 타격 {n + 1}회)")
            continue
        if "확률" in before[-20:]:
            score += n * _EXTRA_HIT_W["chance"]
            reasons.append(f"확률로 타격 {n}회 추가")
            continue
        score += n * _EXTRA_HIT_W["cond"]
        reasons.append(f"조건 충족 시 타격 {n}회 추가")
    return score, reasons


def split_choice_segments(text):
    """OCR 텍스트를 선택지 단위로 나눈다.

    3칸 분할 OCR은 CHOICE_SEPARATOR로 칸을 구분해 넘긴다. 구분자가 없으면
    빈 줄·' / ' 기준으로 나누고, 그래도 하나면 전체를 한 선택지로 본다.
    """
    raw = str(text or "")
    if CHOICE_SEPARATOR in raw:
        parts = raw.split(CHOICE_SEPARATOR)
    elif "\n\n" in raw:
        parts = raw.split("\n\n")
    elif " / " in raw:
        parts = raw.split(" / ")
    else:
        parts = [raw]
    return [p.strip() for p in parts if p and p.strip()]


# 카드 종류 표기. 이름이 아니라 분류라서 표시 이름으로 쓰면 안 된다.
_TYPE_WORDS = {
    "스킬", "공격", "강화", "기본공격", "기본 공격", "방어", "치유",
    "소멸", "개전", "보관", "주도", "파종", "요리", "카드", "운명",
    "장비", "이벤트", "번뜩임",
}
# 효과 설명 문장에 흔한 말. 이런 말이 든 줄은 이름이 아니라 설명이다.
_EFFECT_WORDS = (
    "획득", "증가", "감소", "피해", "치유량", "실드", "드로우", "비용",
    "발동", "대상에게", "아군", "자신의", "매 턴", "전투 시작", "선택 획득",
)


def _confident_name(segment):
    """OCR 첫 줄이 이름으로 확실할 때만 돌려준다. 아니면 None.

    종류 표기(스킬/공격/강화 등), 깨진 OCR 조각(라틴 문자·쉼표 섞임),
    효과 설명 문장은 이름으로 쓰지 않는다.
    """
    for line in str(segment).splitlines():
        name = line.strip(" []()·-」」'\"")
        if not name or re.fullmatch(r"[0-9Xx]+", name):
            continue
        # 첫 의미 있는 줄만 본다. 그 줄이 이름이 아니면 위치로 표시한다.
        if name in _TYPE_WORDS or normalize(name) in {
                normalize(w) for w in _TYPE_WORDS}:
            return None
        if any(w in name for w in _EFFECT_WORDS):
            return None
        # 한글·공백·콜론·중점·하이픈만 허용. 라틴/숫자/쉼표가 섞이면 깨진 조각.
        if not re.fullmatch(r"[가-힣][가-힣\s:·\-]*", name):
            return None
        if len(normalize(name)) < 3:
            return None
        return name[:24]
    return None


def _position_label(index, total, segment):
    if total == 3:
        pos = ("왼쪽", "가운데", "오른쪽")[index]
    elif total == 2:
        pos = ("왼쪽", "오른쪽")[index]
    else:
        pos = f"{index + 1}번째"
    # 카드 화면(코스트 숫자나 종류 표기가 있는 칸)은 '카드'로 부른다.
    text = str(segment or "")
    is_card = bool(re.search(
        r"^\s*[0-9Xx]\s*$|스킬|공격|강화|기본공격", text, re.M))
    return f"{pos} {'카드' if is_card else '선택지'}"


def _segment_name(segment, index, total=3):
    label = _position_label(index, total, segment)
    name = _confident_name(segment)
    if name:
        return f"{label} · {name}"
    return label


def _effect_choice(segment, index, total=3):
    """효과 문구 점수. 근거 키워드가 하나도 없으면 None."""
    text = str(segment or "")
    compact = normalize(text)
    score = 0
    reasons = []
    matched = False
    status_card = bool(_STATUS_CARD_RE.search(text))
    rare_gear = bool(_RARE_GEAR_RE.search(text))
    legendary_gear = bool(_LEGENDARY_GEAR_RE.search(text))
    for pattern, points, reason in _EFFECT_RULES:
        # 상태이상 카드 생성은 페널티 규칙이 따로 맡는다. 일반 '생성' +8을 겹쳐 주지 않는다.
        if status_card and pattern == _CREATE_RULE_PATTERN:
            continue
        # 희귀·전설 장비는 등급별 규칙이 맡는다. 일반 '장비 획득' +30을 겹쳐 주지 않는다.
        if (rare_gear or legendary_gear) and pattern == _GEAR_ACQUIRE_PATTERN:
            continue
        if re.search(pattern, text):
            score += points
            reasons.append(reason)
            matched = True
    # 희귀 장비 N개 획득 — 개수에 비례(상한 3개). '희귀-전설 장비' 범위 표기는 여기 해당 안 함.
    if rare_gear:
        m = _RARE_GEAR_COUNT_RE.search(text)
        count = min(int(m.group(1)), _RARE_GEAR_CAP) if m else 1
        score += _RARE_GEAR_POINTS * count
        reasons.append(f"희귀 장비 {count}개 획득")
        matched = True
    for pattern, per_point, cap, reason in _NUMERIC_RULES:
        m = re.search(pattern, text)
        if m:
            value = min(int(m.group(1)), cap)
            score += per_point * value
            reasons.append(reason.format(m.group(1)))
            matched = True
    # 확률: 추가 생성이 붙으면 이득이고, 주사위·성공/실패 조건은 실패하면 날아간다.
    if re.search(r"확률[^.\n]{0,16}(추가|생성)", text):
        score += 25
        reasons.append("확률 추가 생성")
        matched = True
    elif re.search(r"주사위|성공\s*시|실패\s*시", text):
        score -= 40
        reasons.append("주사위·조건부라 실패하면 날아감")
        matched = True
    elif "확률" in text:
        score -= 15
        reasons.append("확률에 맡기는 효과")
        matched = True
    # % 수치: 피해·치유·실드 증가는 수치에 비례한다. 60%를 넘으면
    # 기울기를 낮추되, 212%와 159%처럼 큰 수치끼리도 차이가 나게 한다.
    for m in re.finditer(r"(피해|치유|실드|보호막|회복)[^%\n]{0,20}?(\d+)\s*%", text):
        value = int(m.group(2))
        score += min(value, 60) * 0.6 + max(0, min(value, 300) - 60) * 0.15
        reasons.append(f"{m.group(1)} {value}% 효과")
        matched = True
    # % 없이 피해 수치만 있는 공격 카드(예: 피해 266%).
    if not any("피해" in r and "%" in r for r in reasons):
        m = re.search(r"피해\s*(\d+)\s*%", text)
        if m:
            value = int(m.group(1))
            score += min(value, 300) * 0.08
            reasons.append(f"피해 {value}% 카드")
            matched = True
    # 크레딧은 보조 재화라 낮게 본다. 조건부(모을 시)는 더 낮게.
    m = re.search(r"(\d+)\s*크레딧|크레딧\s*(\d+)", text)
    if m:
        value = int(m.group(1) or m.group(2))
        conditional = "모을" in text or "모으면" in text
        spent = bool(re.search(r"크레딧\s*\d+\s*(감소|소모|지불)", text))
        gain = min(value / 25, 8) * (0.3 if conditional else 1)
        score += -gain if spent else gain
        reasons.append(
            f"크레딧 {value} {'지불' if spent else '조건부 획득' if conditional else '획득'}")
        matched = True
    # 추가 타격: 타격 횟수가 곧 피해 배수라 크게 반영한다 (v0.5.2).
    extra_score, extra_reasons = _extra_hit_bonus(text)
    if extra_reasons:
        score += extra_score
        reasons.extend(extra_reasons)
        matched = True
    # 카드 비용 표기: 0코스트는 가볍게 +, 1코스트 초과분은 AP 효율만큼 나눠 보정.
    # (2코 피해 200%가 1코 피해 100%와 비슷한 효율이 되게 — 코스트만으로 앞서지 않게)
    cost = _card_cost(text)
    if cost == "0":
        score += 18
        reasons.append("0코스트 카드")
        matched = True
    elif cost and cost.isdigit() and int(cost) >= 2 and matched:
        factor = 1 + _COST_AP_SLOPE * (int(cost) - 1)
        score = score / factor
        reasons.append(f"{cost}코스트 카드 — AP 효율 보정 (÷{factor:g})")
    if not matched:
        return None
    return {
        "kind": "효과 비교",
        "name": _segment_name(segment, index, total),
        "score": round(score, 1),
        "reasons": reasons + ["효과 문구 기준 비교 (등급 데이터 미확인)"],
        "exact": True,
        "known": True,
    }


def score_effect_text(text):
    """효과 문구 하나의 기본 점수와 이유. 근거 키워드가 없으면 None.

    번뜩임 보정 문구·장비 효과의 기본 점수를 낼 때도 같은 규칙을 쓴다.
    """
    choice = _effect_choice(text, 0, 1)
    if choice is None:
        return None
    return {"score": choice["score"], "reasons": list(choice["reasons"])}


def _rank_effect_choices(text, party=()):
    segments = split_choice_segments(text)
    choices = []
    for i, segment in enumerate(segments):
        choice = _effect_choice(segment, i, len(segments))
        if choice is not None:
            if party:
                # v0.5.0: 내 파티 역할 보정(딜러=피해·치명·타수·비용·AP,
                # 서포터=드로우·AP·힐·실드·사기·스트레스). 기본 점수보다 작게
                # 더해 동점일 때 갈라지도록만 한다.
                from . import roles
                bonus, party_reasons = roles.party_role_bonus(segment, party)
                if bonus:
                    choice["score"] = round(choice["score"] + bonus, 1)
                    choice["reasons"] = choice["reasons"] + party_reasons
            choices.append(choice)
    if not choices:
        return None
    choices.sort(key=lambda c: -c["score"])
    top = choices[0]
    if top["score"] <= 0:
        return {
            "choices": choices,
            "pick": None,
            "note": "효과 문구로 비교했지만 전부 페널티·조건부라 1순위를 권할 수 없어 (미확인).",
        }
    tied = [c for c in choices if c["score"] == top["score"]]
    if len(tied) > 1:
        names = ", ".join(c["name"] for c in tied)
        return {
            "choices": choices,
            "pick": None,
            "note": f"{names} 효과 점수가 같아 하나로 못 정했어. 파티·AP 상황을 보고 골라줘.",
        }
    return {
        "choices": choices,
        "pick": top,
        "note": "이름 데이터가 없는 선택지라 효과 문구로 비교했어. 등급 데이터는 미확인이라 절대값이 아니야.",
    }


def rank_choices(text, owned=(), card_info=None, targets=(), party=()):
    """인식 텍스트 속 선택지들을 비교해 순위를 매긴다.

    targets: 체크리스트에 담아 둔 전투원·카드 이름(있으면 이유에 표시만 한다).
    party: 내 파티 전투원(효과 문구 비교에 역할 보정으로만 반영, v0.5.0).
    반환 dict:
      choices: 점수순 선택지 목록 (kind/name/score/reasons/known)
      pick: 1순위 선택지 또는 None (근거가 없으면 None = 미확인)
      note: 판정 설명
    """
    owned = set(owned)
    targets = set(targets or ())
    card_info = card_info or {}
    combatant_matches = match_names(text, data.ALL_COMBATANTS)
    # 구 표기 별칭(예: 숨 고르기)도 정식 이름으로 판정한다.
    from . import cards as _cards

    alias_of = {a: c for a, c in _cards.CARD_ALIASES.items() if c in card_info}
    card_matches = match_names(text, list(card_info.keys()) + list(alias_of.keys()))
    for m in card_matches:
        if m["name"] in alias_of:
            m["name"] = alias_of[m["name"]]
    # 카드 이름과 전투원 이름이 같은 구간에서 겹치면 긴 쪽만 남긴다(중복 선택지 방지).
    def _span(m):
        return (m["pos"], m["pos"] + len(normalize(m["name"])))
    kept_cards = []
    for cm in card_matches:
        cs, ce = _span(cm)
        if any(cs < _span(m)[1] and _span(m)[0] < ce for m in combatant_matches):
            continue
        kept_cards.append(cm)
    card_matches = kept_cards
    seen_cards = set()
    deduped = []
    for cm in card_matches:
        if cm["name"] in seen_cards:
            continue
        seen_cards.add(cm["name"])
        deduped.append(cm)
    card_matches = deduped
    choices = [_combatant_choice(m, owned, targets) for m in combatant_matches]
    choices += [_card_choice(m, card_info, targets) for m in card_matches]
    choices.sort(key=lambda c: (-c["score"], c["name"]))

    if not choices or not any(c["known"] for c in choices):
        # 이름 데이터가 없는 운명·장비·이벤트 선택지는 효과 문구로 비교한다.
        # 번뜩임처럼 같은 카드 이름만 있고 추천 근거가 없을 때도 마찬가지다.
        if len(split_choice_segments(text)) >= 2 or not choices:
            effect_result = _rank_effect_choices(text, party=party)
            if effect_result is not None and effect_result["pick"] is not None:
                return effect_result
            if not choices and effect_result is not None:
                return effect_result
    if not choices:
        return {
            "choices": [],
            "pick": None,
            "note": "알려진 전투원·카드 이름을 찾지 못했어. 인식 원문을 확인해줘 (미확인).",
        }
    top = choices[0]
    if not top["known"] or top["score"] <= 0:
        if top["known"] and top["score"] < 0:
            tied = [c for c in choices if c["score"] == top["score"]]
            names = ", ".join(c["name"] for c in tied)
            if top["kind"] == "카드":
                note = (
                    f"찾은 선택지 중 근거가 있는 건 {names}인데 "
                    "세이브 데이터 제거 추천이라 고르라고 권할 수 없어. "
                    "다른 선택지가 있으면 그쪽을 봐줘."
                )
            else:
                note = (
                    f"{names} 전부 리세 고민 판정이라 정착을 권할 수 없어. "
                    "특별 구조 요청이면 서버 초기화 후 다시 뽑는 쪽을 봐줘."
                )
        else:
            note = "찾은 이름은 있지만 추천 근거 데이터가 없어서 1순위를 정할 수 없어 (미확인)."
        negative = [c for c in choices if c["known"] and c["score"] < 0]
        unknown = [c for c in choices if not c["known"]]
        if negative and unknown and not (top["known"] and top["score"] < 0):
            # 음수 점수의 알려진 항목과 미확인 항목이 섞였을 때 경고를 짧게 남긴다.
            parts = []
            bad_combatants = [c["name"] for c in negative if c["kind"] == "전투원"]
            bad_cards = [c["name"] for c in negative if c["kind"] == "카드"]
            if bad_combatants:
                parts.append("전투원 " + ", ".join(bad_combatants) + " → 리세 고민 판정")
            if bad_cards:
                parts.append("카드 " + ", ".join(bad_cards) + " → 세이브 데이터 제거 추천")
            note += " 참고: " + " / ".join(parts) + "이야."
        return {"choices": choices, "pick": None, "note": note}
    tied = [c for c in choices if c["score"] == top["score"]]
    if len(tied) > 1:
        names = ", ".join(c["name"] for c in tied)
        hints = []
        for c in tied:
            if c["kind"] == "전투원" and c["name"] in data.JOB_OF:
                job = data.JOB_OF[c["name"]]
                hints.append(f"{c['name']}={data.JOB_ROLE[job]}")
        hint_text = (" 차선 기준: " + ", ".join(hints) +
                     " — 지금 파티에 부족한 역할을 골라줘.") if hints else ""
        return {
            "choices": choices,
            "pick": None,
            "note": f"{names} 점수가 같아 하나로 못 정했어. 파티·AP 상황을 보고 골라줘.{hint_text}",
        }
    return {
        "choices": choices,
        "pick": top,
        "note": "BEST는 파티와 AP에 따라 달라져. 절대값이 아니야.",
    }
