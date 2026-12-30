"""카오스 제거·선택 빠른 공략 (PC) — 안드로이드 `ChaosGuide.kt` 와 같은 규칙.

출처는 앱과 PC가 같이 쓰는 `game_data.json`이다.
- `cards.combatant_cards[이름].save_data` 의 "시작 카드 제거 / 복제 N회 / 그 밖의 제거"
- `cards.copy_cards` · `cards.remove_cards` 태그
- `job_role` (딜러 / 서포터 / 탱커)
위 데이터에 구체적인 카드가 없으면 역할별 기본 가이드로 채운다(지어내지 않는다).
메이린·베로니카·레이·미카 네 명만은 실제 카드 목록(`combatant_cards[이름].cards`)과
대조해 확인한 특수 메모를 우선한다.

제거·복제 화면 조언(`removal_copy.py`)도 이 파일의 규칙(제거 우선순위·유지 카드·복제 우선)을
같이 쓴다.
"""

import re

from . import cards, data

ROUTE_LINE = "1층 엘리트·상점 제거 → 2층 물음표 → 붕괴 시 심리 상담"
ROUTE_ORDER = "물음표(사건) → 상점(노랑) → 엘리트(보라) → 일반 전투(빨강)"
EMPTY_PARTY_HINT = "즐겨찾기 파티가 아직 없어. 체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어."
MAX_OVERLAY_MEMBERS = 4

# 특수 메모: 카드 이름은 전부 combatant_cards[이름].cards 안에서 확인한 것만 쓴다.
# (2026-12-30: 메이린의 기본 방어 스타터가 실제 게임에서 `화룡호신`으로 확인돼 메모를 고쳤다.
#  화룡호신은 game_data 카드 목록에 없어서 EXTRA_STARTER 로 보충한다.)
SPECIAL = {
    "메이린": (
        "화룡호신(기본 방어) 1순위 제거 · 화룡경천(여유 시) · 일격 2장 유지",
        "공방일체 II·승룡각 V·화룡의 보석·향족의 정신 우선",
    ),
    "베로니카": (
        "기본 공격(속사탄)·금선화의 환상·결심의 펜던트·폭격 준비 제거",
        "숨돌리기·발사 준비·코왈스키 경 우선 (복제: 숨돌리기)",
    ),
    "레이": (
        "기본 방어·불필요 카드 제거 · 공격 카드 1장은 유지 (2돌 회복 트리거)",
        "공명하는 어둠·암흑 응집 우선 (공격 카드 1장 유지)",
    ),
    "미카": (
        "기본 공격(물의 화살)·물의 보호막·파도의 가호·소용돌이 제거",
        "물의 근원 우선 (복제 2회)",
    ),
}

# ---------- 제거·복제 화면 조언이 함께 쓰는 규칙 ----------

# 1순위로 지워야 하는 저주·몬스터·덱 막는 카드 (2026-12-30 카오스 제거 우선 확인)
BLOAT_CARDS = ("울브즈 베인",)

# game_data 카드 목록에 없는 스타터/기본 방어 — 소유 전투원만 확인된 것
EXTRA_STARTER = {"화룡호신": "메이린"}

# 내 파티 제거 우선순위: 전투원 -> [(카드, 단계)]
#   1 = 1순위 제거(기본 방어/기본 공격 스타터), 2 = 그 밖의 제거, 3 = 포인트 여유 시
REMOVE_PRIORITY = {
    "메이린": [("화룡호신", 1), ("화룡경천", 3)],
    "베로니카": [
        ("속사탄", 1), ("금선화의 환상", 1),
        ("결심의 펜던트", 2), ("폭격 준비", 2),
    ],
    "레이": [],
    "미카": [
        ("물의 화살", 1), ("물의 보호막", 1),
        ("파도의 가호", 2), ("소용돌이", 2),
    ],
}

# 절대 유지(제거 금지) — 핵심 키트
KEEP_CARDS = {
    "메이린": ["일격", "공방일체", "승룡각", "화룡의 보석", "향족의 정신"],
    "베로니카": ["숨돌리기", "코왈스키 경", "발사 준비"],
    "레이": ["간식 시간", "공명하는 어둠", "암흑 응집", "어둠의 참격"],
    "미카": ["물의 근원", "범람", "작전 분석"],
}

# 내 파티 복제 우선순위: 전투원 -> [카드, ...] (앞이 우선)
COPY_PRIORITY = {
    "메이린": ["공방일체", "승룡각", "화룡의 보석", "향족의 정신"],
    "베로니카": ["숨돌리기", "코왈스키 경"],
    "레이": ["간식 시간"],
    "미카": ["물의 근원"],
}
COPY_PRIORITY_WEIGHTS = (90, 76, 66, 60)

# 화면에서 카드 이름으로 인식해야 하는 추가 이름(카드 목록에 없는 것들)
EXTRA_CARD_NAMES = ("울브즈 베인", "화룡호신")


def _clean_list(raw):
    return re.sub(r"\s+", " ", raw.replace(" ×", "×")).strip().strip(". /")


_SAVE_RE = re.compile(
    r"시작 카드 제거:\s*(.+?)\s*/\s*복제\s*(\d+)회:\s*(.+?)"
    r"(?:\s*/\s*그 밖의 제거:\s*(.+))?$"
)
_CARD_COUNT_RE = re.compile(r"([가-힣A-Za-z]+(?: [가-힣A-Za-z]+)?)\s*\d+장")
_ROMAN = {1: "I", 2: "II", 3: "III", 4: "IV", 5: "V"}


def roman(n):
    """번뜩임 번호 1~5 → 로마숫자(I~V). 게임 표기(공방일체 II 등)와 맞춘다."""
    return _ROMAN.get(int(n), str(n))


def parse_save_data(save_data):
    """save_data 문구 → (제거 문장 또는 None, 복제 문장 또는 None)."""
    sd = (save_data or "").strip() if isinstance(save_data, str) else ""
    if not sd:
        return None, None
    m = _SAVE_RE.search(sd)
    if m:
        start_remove = _clean_list(m.group(1))
        count = m.group(2)
        copies = _clean_list(m.group(3))
        other = _clean_list(m.group(4)) if m.group(4) and m.group(4).strip() else None
        joined = " · ".join(x for x in (start_remove or None, other) if x)
        if not joined:
            remove = None
        elif joined.endswith("제거"):
            remove = joined
        else:
            remove = joined + " 제거"
        pick = f"{copies} 복제 우선 (복제 {count}회)" if copies else None
        return remove, pick
    if "모두 제거" in sd:
        segment = sd.split(" · ")[0].rsplit(". ", 1)[-1].strip()
        names = [x.group(1).strip() for x in _CARD_COUNT_RE.finditer(segment)]
        if names:
            return "·".join(names) + " 제거", None
    return None, None


def role_of(name):
    job = data.JOB_OF.get(name)
    if job is None:
        info = cards.COMBATANT_CARDS.get(name)
        if isinstance(info, dict):
            job = info.get("job")
    if job is None:
        return "역할 미확인"
    return data.JOB_ROLE.get(job) or job


def role_fallback(role):
    if "서포터" in role or "힐" in role:
        return "기본 공격 카드 제거 우선", "고유 지원 카드·복제 추천 우선"
    if "탱커" in role:
        return "기본 공격·불필요 카드 제거 우선 (방어는 유지)", "방어·실드 카드 우선"
    if "딜러" in role:
        return "기본 방어·실드 카드 제거 우선", "고유 공격 카드·복제 추천 우선"
    return "안 쓰는 기본 카드부터 제거", "고유 카드 먼저 강화"


def for_member(name):
    """전투원 한 명의 MemberNote(dict)."""
    role = role_of(name)
    if name in SPECIAL:
        remove, pick = SPECIAL[name]
        return {"name": name, "role": role, "remove": remove, "pick": pick,
                "source": "special"}
    info = cards.COMBATANT_CARDS.get(name) or {}
    owner_cards = list(info.get("cards") or [])
    parsed_remove, parsed_pick = parse_save_data(info.get("save_data"))
    copy_hits = [c for c in owner_cards if c in cards.COPY_CARDS]
    remove_hits = [c for c in owner_cards if c in cards.REMOVE_CARDS]
    role_remove, role_pick = role_fallback(role)
    if parsed_remove:
        remove = parsed_remove
    elif remove_hits:
        remove = "·".join(remove_hits) + " 제거"
    else:
        remove = role_remove
    if parsed_pick:
        pick = parsed_pick
    elif copy_hits:
        pick = "·".join(copy_hits) + " 복제 우선"
    elif owner_cards:
        pick = "고유 카드 먼저 — " + "·".join(owner_cards[:2])
    else:
        pick = role_pick
    from_data = bool(parsed_remove or parsed_pick or remove_hits or copy_hits)
    return {"name": name, "role": role, "remove": remove, "pick": pick,
            "source": "data" if from_data else "role"}


def role_general():
    out = []
    for role in ("딜러", "서포터", "탱커"):
        remove, pick = role_fallback(role)
        out.append({"name": role, "role": role, "remove": remove, "pick": pick,
                    "source": "role"})
    return out


def party_of_favorites(favorites):
    """즐겨찾기 목록에서 데이터에 있는 전투원 순서를 유지한 채 돌려준다."""
    out = []
    for name in favorites or []:
        if isinstance(name, str) and (name in data.ALL_COMBATANTS
                                      or name in cards.COMBATANT_CARDS):
            if name not in out:
                out.append(name)
    return out


def for_favorites(favorites):
    """즐겨찾기 파티가 비어 있으면 역할별 기본 가이드를 돌려준다."""
    members = party_of_favorites(favorites)
    if not members:
        return {"party_based": False, "notes": role_general(), "route": ROUTE_LINE}
    return {"party_based": True,
            "notes": [for_member(name) for name in members],
            "route": ROUTE_LINE}
