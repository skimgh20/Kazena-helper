"""v0.5.3: 카오스 `카드 제거` · `카드 복제` 화면 자동 인식 + 추천 (PC).

안드로이드 `RemovalCopy.kt` 와 같은 규칙이다.

- 화면 감지
  - 제거: `제거할 카드` / `삭제할 카드` (강한 헤더), `카드 제거` / `정화를 요구` / `1장 제거` (약한 표현)
  - 복제: `복제할 카드` (강한 헤더), `1장 복제` / `복제할 카드를` (약한 표현)
  - 약한 표현은 이벤트·장비 화면(예: 사건 선택지 `선택 카드 1장 제거`)에도 나오므로
    이벤트·장비·번뜩임이 잡히지 않았을 때만 제거·복제 화면으로 본다.
- 카드 추출: 카드 제목 줄(비용 숫자·`[복제됨]` 같은 태그가 붙어도) 기준으로
  카드 블록을 나눠 같은 이름이 두 번(공방일체 II·I) 나와도 각각 구분한다.
- 제거 추천: 저주·몬스터(`울브즈 베인`) → 내 파티 스타터(`화룡호신`·`속사탄`·`물의 화살`…) →
  그 밖의 제거 추천 → 여유 시(`화룡경천`). 핵심 카드(`일격`·`공방일체`·`숭룡각` 등)는 `유지!` 경고.
- 복제 추천: 내 파티 복제 우선(메이린 `공방일체 II` > `승룡각` …)을 최우선으로 하되
  같은 이름이라도 효과 문구로 변형을 구분한다 — `공방일체`는 `핸드로 이동`(II)이
  `드로우 2`(I)보다 위.
- 화면에서 카드 이름을 못 읽으면 파티 기준 우선순위 목록으로 폴백한다.
"""

import re

from . import cards, chaos_guide, data, matching


# ------------------------------------------------------------------ 화면 감지

_REMOVAL_STRONG_RE = re.compile(r"제거할\s*카드|삭제할\s*카드")
_REMOVAL_WEAK_RE = re.compile(r"카드\s*제거|정화를\s*요구|1장\s*제거")
_COPY_STRONG_RE = re.compile(r"복제할\s*카드")
_COPY_WEAK_RE = re.compile(r"1장\s*복제|복제할\s*카드를")
_EPIPHANY_RE = re.compile(r"번뜩임\s*효과를\s*결정")


def screen_detection(text):
    """화면 종류 문자열 또는 None.

    반환: "copy" | "removal" | "copy_weak" | "removal_weak" | None
    - "copy" · "removal" 은 헤더가 분명한 화면(다른 판정보다 우선).
    - "copy_weak" · "removal_weak" 는 사건 선택지에도 나오는 표현이라
      이벤트·장비·번뜩임이 없을 때만 쓴다.
    """
    t = str(text or "")
    if _EPIPHANY_RE.search(t) and not _REMOVAL_STRONG_RE.search(t) and not _COPY_STRONG_RE.search(t):
        return None
    if _COPY_STRONG_RE.search(t):
        return "copy"
    if _REMOVAL_STRONG_RE.search(t):
        return "removal"
    if _COPY_WEAK_RE.search(t):
        return "copy_weak"
    if _REMOVAL_WEAK_RE.search(t):
        return "removal_weak"
    return None


def is_copy_screen(text):
    return screen_detection(text) in ("copy", "copy_weak")


def is_removal_screen(text):
    return screen_detection(text) in ("removal", "removal_weak")


def is_strong_screen(text):
    return screen_detection(text) in ("copy", "removal")


# ------------------------------------------------------------------ 카드 이름·블록

_TAG_WORDS = (
    "복제됨", "고유", "기본", "개전", "소멸", "보존", "유일", "주도",
    "파종", "요리", "번뜩임",
)

_candidate_cache = None


def _candidate_names():
    """(정식 이름, 정규화 이름) 목록 — 긴 이름 먼저."""
    global _candidate_cache
    if _candidate_cache is not None:
        return _candidate_cache
    out = []
    seen = set()
    for name in list(cards.CARD_INFO.keys()) + list(chaos_guide.EXTRA_CARD_NAMES):
        nn = matching.normalize(name)
        if nn and (name, nn) not in seen:
            out.append((name, nn))
            seen.add((name, nn))
    for alias, canon in cards.CARD_ALIASES.items():
        nn = matching.normalize(alias)
        if nn and canon in cards.CARD_INFO:
            out.append((canon, nn))
    out.sort(key=lambda pair: -len(pair[1]))
    _candidate_cache = out
    return out


def _title_name(line):
    """한 줄이 카드 제목 줄이면 정식 카드 이름, 아니면 None."""
    norm_line = matching.normalize(line)
    if not norm_line:
        return None
    cands = [norm_line]
    if len(norm_line) > 1 and norm_line[0] in "0123456789Xx":
        cands.append(norm_line[1:])  # "0공방일체" → "공방일체"
    for name, nn in _candidate_names():
        if not nn:
            continue
        for cand in cands:
            if cand == nn:
                return name
            if len(cand) > len(nn) and cand.startswith(nn) and cand[len(nn):] in _TAG_WORDS:
                return name
            if len(cand) > len(nn) and cand.endswith(nn) and cand[: len(cand) - len(nn)] in _TAG_WORDS:
                return name
    # 1글자 오인식 허용 (정규화 4글자 이상)
    for name, nn in _candidate_names():
        if len(nn) < 4:
            continue
        for cand in cands:
            if abs(len(cand) - len(nn)) <= 1 and matching.edit_distance(cand, nn, 1) <= 1:
                return name
    return None


def extract_card_blocks(text):
    """OCR 텍스트 → [{"name", "text", "line"}]. 카드 제목 줄마다 새 블록."""
    lines = str(text or "").splitlines()
    blocks = []
    current = None
    for idx, raw in enumerate(lines):
        line = raw.strip()
        if line == matching.CHOICE_SEPARATOR:
            current = None
            continue
        if not line:
            continue
        name = _title_name(line)
        if name is not None:
            current = {"name": name, "lines": [line], "line": idx}
            blocks.append(current)
        elif current is not None:
            current["lines"].append(line)
    out = [{"name": b["name"], "text": "\n".join(b["lines"]), "line": b["line"]}
           for b in blocks]
    if not out and str(text or "").strip():
        # 줄 제목 매칭 실패 → 전체 텍스트에서 이름만이라도 찾는다(효과 문구는 전체 텍스트).
        names = [n for n, _ in _candidate_names()]
        for m in matching.match_names(str(text), names):
            out.append({"name": m["name"], "text": str(text), "line": -1})
    return out


def _owner_of(name):
    if name in chaos_guide.EXTRA_STARTER:
        return chaos_guide.EXTRA_STARTER[name]
    info = cards.CARD_INFO.get(name)
    return info.get("owner") if isinstance(info, dict) else None


def _clean_party(party):
    out = []
    for p in party or []:
        if isinstance(p, str) and p in data.JOB_OF and p not in out:
            out.append(p)
        if len(out) == 3:
            break
    return out


# ------------------------------------------------------------------ 카드 변형(번뜩임)

_guide_cache = None


def _guide_index():
    """카드 제목 → (전투원, guide_cards 카드 dict)."""
    global _guide_cache
    if _guide_cache is not None:
        return _guide_cache
    index = {}
    for owner, box in data.GUIDE_CARDS.items():
        items = box.get("cards") if isinstance(box, dict) else box
        for c in items or []:
            title = c.get("name")
            if isinstance(title, str) and title and title not in index:
                index[title] = (owner, c)
    _guide_cache = index
    return index


def _bigrams(text):
    if not text:
        return set()
    if len(text) < 2:
        return {text}
    return {text[i:i + 2] for i in range(len(text) - 1)}


def _similarity(a_norm, b_norm):
    if not a_norm or not b_norm:
        return 0.0
    ab, bb = _bigrams(a_norm), _bigrams(b_norm)
    if not ab or not bb:
        return 0.0
    inter = len(ab & bb)
    return round(0.65 * (inter / len(bb)) + 0.35 * (inter / len(ab)), 3)


def _variants(card):
    out = [{
        "n": 0, "cost": card.get("cost", ""), "type": card.get("type", ""),
        "tags": list(card.get("tags") or []), "effect": card.get("effect", ""),
    }]
    for ep in card.get("epiphanies") or []:
        out.append({
            "n": ep.get("n", 0), "cost": ep.get("cost", ""), "type": ep.get("type", ""),
            "tags": list(ep.get("tags") or []), "effect": ep.get("effect", ""),
        })
    return out


def _variant_label(variant):
    if variant is None:
        return None
    if variant["n"] <= 0:
        return "기본형"
    return f"번뜩임 {variant['n']} ({chaos_guide.roman(variant['n'])})"


def _guess_variant(block_text, card):
    """블록 문구와 가장 비슷한 번뜩임 변형. 반환: (variant|None, similarity)."""
    text_norm = matching.normalize(block_text)
    if not text_norm:
        return None, 0.0
    best, best_sim = None, 0.0
    for v in _variants(card):
        eff_norm = matching.normalize(v["effect"])
        if not eff_norm:
            continue
        sim = _similarity(text_norm, eff_norm)
        if sim > best_sim:
            best, best_sim = v, sim
    if best is None or best_sim < 0.42:
        return None, best_sim
    return best, best_sim


def _variant_text(name, variant):
    parts = [variant.get("cost", ""), name, variant.get("type", "")]
    if variant.get("tags"):
        parts.append(" / ".join(variant["tags"]))
    parts.append(variant.get("effect", ""))
    return "\n".join(p for p in parts if p)


_TYPE_WORDS = ("스킬", "공격", "강화", "방어", "치유")
_combatant_norm_cache = None


def _combatant_norms():
    global _combatant_norm_cache
    if _combatant_norm_cache is None:
        _combatant_norm_cache = {matching.normalize(n) for n in data.ALL_COMBATANTS}
    return _combatant_norm_cache


def _block_effect_lines(block):
    """제목 줄·비용 숫자·종류 표기·[태그]·전투원 이름 줄을 뺀 효과 문구 줄들."""
    out = []
    for raw in str(block.get("text") or "").splitlines():
        line = raw.strip()
        if not line:
            continue
        if re.fullmatch(r"[0-9Xx]+", line):  # 비용 숫자 줄(0 · 2 · X)
            continue
        norm = matching.normalize(line)
        if not norm:
            continue
        if _title_name(line) is not None:
            continue
        if norm in _TYPE_WORDS or norm in _combatant_norms():
            continue
        if re.fullmatch(r"\[[^\]]*\]", line) and len(norm) <= 8:
            continue  # [복제됨] · [개전 / 소멸] · [보존] 같은 태그
        out.append(line)
    return out


# ------------------------------------------------------------------ 제거 추천

REMOVE_COMMON_ORDER = (
    "1순위: 잘못 집은 저주·몬스터 카드 (울브즈 베인)",
    "2순위: 역할 없는 기본 카드 (화룡호신·속사탄·물의 화살 등)",
    "3순위: 안 쓰는 고유 카드 (포인트 여유 시, 예: 화룡경천)",
    "※ 강화·소멸 카드는 한 번 쓰면 덱에서 빠져서 굳이 안 지워도 돼.",
)


def _classify_removal(name, owner):
    """카드 하나 → (protected, score, tier, reasons)."""
    info = cards.CARD_INFO.get(name)
    if name in cards.COPY_CARDS:
        return True, -60.0, "유지", ["세이브 데이터 복제 추천 카드 — 제거 금지"]
    if owner and name in chaos_guide.KEEP_CARDS.get(owner, []):
        return True, -60.0, "유지", [f"{owner} 핵심 카드 — 유지! (제거 금지)"]

    if name in chaos_guide.BLOAT_CARDS:
        return False, 100.0, "1순위", ["저주·몬스터·덱 막는 카드 — 무조건 1순위 제거"]

    if owner and owner in chaos_guide.REMOVE_PRIORITY:
        for card_name, tier in chaos_guide.REMOVE_PRIORITY[owner]:
            if card_name != name:
                continue
            if tier == 1:
                return False, 90.0, "1순위", [f"{owner} 시작/기본 카드 — 1순위 제거"]
            if tier == 2:
                return False, 72.0, "2순위", [f"{owner} 그 밖의 제거 추천"]
            return False, 45.0, "3순위", [f"{owner} 포인트 여유 시 제거 (3순위)"]

    if isinstance(info, dict) and info.get("tag") == "제거 추천":
        if owner:
            return False, 84.0, "2순위", [f"세이브 데이터 제거 추천 · {owner} 카드"]
        return False, 70.0, "2순위", ["세이브 데이터 제거 추천 카드"]

    if name in chaos_guide.EXTRA_STARTER:
        owner2 = chaos_guide.EXTRA_STARTER[name]
        return False, 90.0, "1순위", [f"{owner2} 기본 방어 — 1순위 제거"]

    return False, 10.0, "낮음", ["제거 추천 데이터 없음 — 다른 카드 먼저"]


def _party_remove_lines(party):
    """파티 기준 제거 우선순위 줄 (폴백·참고용)."""
    guide = chaos_guide.for_favorites(party)
    lines = []
    if not guide["party_based"]:
        lines.append(chaos_guide.EMPTY_PARTY_HINT)
    for note in guide["notes"][:chaos_guide.MAX_OVERLAY_MEMBERS]:
        if guide["party_based"]:
            lines.append(f"· {note['name']} ({note['role']}): {note['remove']}")
            keep = chaos_guide.KEEP_CARDS.get(note["name"])
            if keep:
                lines.append("   유지! " + " · ".join(keep))
        else:
            lines.append(f"· {note['name']}: {note['remove']}")
    return lines


def removal_advice(text, party=()):
    """`카드 제거` 화면이면 추천 dict, 아니면 None."""
    kind = screen_detection(text)
    if kind not in ("removal", "removal_weak"):
        return None
    party = _clean_party(party)
    blocks = extract_card_blocks(text)
    seen = set()
    items = []
    for b in blocks:
        if b["name"] in seen:
            continue
        seen.add(b["name"])
        items.append(b)

    candidates = []
    for order, b in enumerate(items):
        name = b["name"]
        owner = _owner_of(name)
        protected, score, tier, reasons = _classify_removal(name, owner)
        if owner and owner in party:
            reasons = list(reasons) + [f"내 파티 {owner} 카드"]
        candidates.append({
            "name": name, "owner": owner, "variant": None,
            "effect": " / ".join(_block_effect_lines(b))[:80],
            "score": round(score, 1), "tier": tier, "protected": protected,
            "reasons": reasons, "order": order,
            "label": name,
        })
    candidates.sort(key=lambda c: (-c["score"], c["order"]))
    removable = [c for c in candidates if not c["protected"] and c["score"] >= 45]
    protected_list = [c for c in candidates if c["protected"]]
    pick = removable[0] if removable else None
    fallback = pick is None

    if pick is not None:
        headline = f"제거 1순위 · {pick['name']}"
        summary = " · ".join(pick["reasons"][:2])
        if protected_list:
            summary += " / 유지(제거 금지): " + "·".join(c["name"] for c in protected_list[:4])
    elif party:
        headline = "카드 제거 — 내 파티 제거 우선순위"
        first = chaos_guide.for_member(party[0])
        summary = ("화면에서 지울 카드 이름을 못 읽어서 파티 기준으로 보여줘. "
                   f"{party[0]}: {first['remove']}")
    else:
        headline = "카드 제거 — 역할별 제거 우선순위"
        summary = "화면에서 지울 카드 이름을 못 읽었어. 체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어."

    lines = []
    if candidates:
        lines.append("[카드 제거] 화면에서 읽은 카드")
        for i, c in enumerate(candidates):
            if c["protected"]:
                lines.append(f"{i + 1}. {c['name']} — 유지! 제거 금지 ({c['reasons'][0]})")
            else:
                mark = "★ 1순위 " if pick is c else f"{i + 1}. "
                lines.append(f"{mark}{c['name']} ({c['tier']}) — {c['reasons'][0]}")
        lines.append("")
    else:
        lines.append("[카드 제거] 화면에서 카드 이름을 못 읽었어 — 파티 기준 우선순위로 안내해.")
        lines.append("")
    if protected_list:
        lines.append("유지! 제거 금지: " + " · ".join(c["name"] for c in protected_list))
        lines.append("")
    lines.append("[내 파티 제거 우선순위]" if party else "[역할별 제거 우선순위]")
    lines.extend(_party_remove_lines(party))
    lines.append("")
    lines.append("[제거 공통 순서]")
    lines.extend(REMOVE_COMMON_ORDER)

    return {
        "kind": "removal", "party": party, "candidates": candidates, "pick": pick,
        "protected": protected_list, "fallback": fallback,
        "headline": headline, "summary": summary, "lines": lines,
    }


# ------------------------------------------------------------------ 복제 추천

_COPY_FALLBACK_LABELS = {
    "메이린": "공방일체 II(핸드로 이동) → 승룡각 → 화룡의 보석 → 향족의 정신",
    "베로니카": "숨돌리기 → 코왈스키 경",
    "레이": "간식 시간",
    "미카": "물의 근원",
}


def _copy_priority_line(member):
    if member in _COPY_FALLBACK_LABELS:
        return _COPY_FALLBACK_LABELS[member]
    note = chaos_guide.for_member(member)
    return note["pick"]


def _copy_party_lines(party):
    lines = []
    members = list(party) if party else ["메이린", "베로니카", "레이", "미카"]
    if not party:
        lines.append("체크 탭에서 파티를 고르면 내 파티 기준으로 바뀌어. 대표 복제 우선:")
    for member in members[:chaos_guide.MAX_OVERLAY_MEMBERS]:
        lines.append(f"· {member}: {_copy_priority_line(member)}")
    lines.append("▲ 메이린 공방일체는 꼭 '핸드로 이동'(II) 쪽을 골라 — '드로우 2'(I)보다 훨씬 좋아.")
    return lines


def _classify_copy(name, owner, block_text, variant, party):
    """복제 후보 점수·이유. 반환: (score, tier, reasons)."""
    score = 0.0
    reasons = []
    block_norm = matching.normalize(block_text)

    # 1) 카드 정체성(복제 우선순위)
    if owner == "메이린" and name == "공방일체":
        score += 95.0
        reasons.append("메이린 1순위 복제 카드")
    elif owner in chaos_guide.COPY_PRIORITY and name in chaos_guide.COPY_PRIORITY[owner]:
        idx = chaos_guide.COPY_PRIORITY[owner].index(name)
        weights = chaos_guide.COPY_PRIORITY_WEIGHTS
        score += float(weights[min(idx, len(weights) - 1)])
        reasons.append(f"{owner} 복제 우선 {idx + 1}순위 카드")
    elif name in cards.COPY_CARDS:
        score += 55.0
        reasons.append("세이브 데이터 복제 추천 카드")
    else:
        reasons.append("복제 우선 목록에는 없는 카드")

    if owner and owner in party:
        reasons.append(f"내 파티 {owner} 카드")

    # 2) 변형·효과 문구 구분 (공방일체 II '핸드로 이동' > I '드로우 2')
    if owner == "메이린" and name == "공방일체":
        if "핸드로이동" in block_norm or (variant is not None and variant.get("n") == 2):
            score += 15.0
            reasons.append("번뜩임 2(II) '핸드로 이동' — 덱·무덤의 기본 카드를 꺼내 재사용 (드로우 2보다 우선)")
        elif "드로우" in block_norm or (variant is not None and variant.get("n") in (0, 1)):
            score -= 30.0
            reasons.append("기본형 '드로우 2' — II(핸드로 이동)보다 약해")
    elif variant is not None and variant.get("n", 0) > 0:
        scored = matching.score_effect_text(_variant_text(name, variant))
        if scored:
            score += round(min(max(scored["score"], 0.0) * 0.1, 10.0), 1)
        reasons.append(f"번뜩임 {variant['n']} ({chaos_guide.roman(variant['n'])}) 효과")
    elif variant is not None:
        reasons.append("기본형")

    if name in cards.REMOVE_CARDS:
        score -= 40.0
        reasons.append("세이브 데이터 제거 추천 카드 — 복제 비추천")

    if score >= 80:
        tier = "1순위"
    elif score >= 55:
        tier = "2순위"
    elif score > 0:
        tier = "3순위"
    else:
        tier = "낮음"
    return round(score, 1), tier, reasons


def copy_advice(text, party=()):
    """`카드 복제` 화면이면 추천 dict, 아니면 None."""
    kind = screen_detection(text)
    if kind not in ("copy", "copy_weak"):
        return None
    party = _clean_party(party)
    blocks = extract_card_blocks(text)
    index = _guide_index()

    candidates = []
    seen_keys = set()
    for order, b in enumerate(blocks):
        name = b["name"]
        owner = _owner_of(name)
        guide = index.get(name)
        variant, sim = (None, 0.0)
        if guide is not None:
            variant, sim = _guess_variant(b["text"], guide[1])
        key = (name, variant["n"] if variant is not None else None)
        if key in seen_keys:
            continue
        seen_keys.add(key)
        score, tier, reasons = _classify_copy(name, owner, b["text"], variant, party)
        label = name
        if variant is not None:
            if variant["n"] > 0:
                label = f"{name} {chaos_guide.roman(variant['n'])}"
            else:
                label = f"{name} · 기본형"
        effect_lines = _block_effect_lines(b)
        effect_short = " / ".join(effect_lines)[:90]
        if variant is not None and variant.get("effect"):
            effect_short = variant["effect"].replace("\n", " / ")[:90]
        candidates.append({
            "name": name, "owner": owner,
            "variant": _variant_label(variant),
            "variant_n": variant["n"] if variant is not None else None,
            "similarity": sim,
            "effect": effect_short,
            "score": score, "tier": tier, "protected": False,
            "reasons": reasons, "order": order, "label": label,
        })

    candidates.sort(key=lambda c: (-c["score"], c["order"]))
    positive = [c for c in candidates if c["score"] > 0]
    pick = positive[0] if positive else None
    fallback = pick is None

    if pick is not None:
        who = f"{pick['owner']} " if pick["owner"] else ""
        headline = f"복제 1순위 · {who}{pick['label']}"
        summary = " · ".join(pick["reasons"][:2])
        tied = [c for c in positive if c["score"] == pick["score"]]
        if len(tied) > 1:
            summary += " / 동점: " + " · ".join(c["label"] for c in tied[1:3])
    elif party:
        headline = "카드 복제 — 내 파티 복제 우선순위"
        summary = "화면에서 복제할 카드 이름을 못 읽어서 파티 기준 복제 우선순위를 보여줘."
    else:
        headline = "카드 복제 — 대표 복제 우선순위"
        summary = "화면에서 복제할 카드 이름을 못 읽었어. 체크 탭 파티를 고르면 내 파티 기준으로 바뀌어."

    lines = []
    if candidates:
        lines.append("[카드 복제] 화면에서 읽은 카드 (효과 문구로 변형 구분)")
        for i, c in enumerate(candidates):
            mark = "★ 1순위 " if pick is c else f"{i + 1}. "
            lines.append(f"{mark}{c['label']} (점수 {c['score']}) — {c['reasons'][0]}")
            for extra in c["reasons"][1:3]:
                lines.append(f"     · {extra}")
            if c["effect"]:
                lines.append(f"     효과: {c['effect']}")
        lines.append("")
    else:
        lines.append("[카드 복제] 화면에서 카드 이름을 못 읽었어 — 파티 기준 우선순위로 안내해.")
        lines.append("")
    lines.append("[내 파티 복제 우선순위]" if party else "[대표 복제 우선순위]")
    lines.extend(_copy_party_lines(party))

    return {
        "kind": "copy", "party": party, "candidates": candidates, "pick": pick,
        "protected": [], "fallback": fallback,
        "headline": headline, "summary": summary, "lines": lines,
    }
