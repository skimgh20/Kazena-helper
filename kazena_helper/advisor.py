"""v0.5.0: 화면을 읽었을 때 '지금 뭘 골라야 하지' 3가지 질문에 즉답한다.

1. 번뜩임 3선택 — OCR로 읽은 조각난 문구를 CZN 길잡이(loadczn.pages.dev)의
   실제 고유 카드·번뜩임 1~5 효과 문구와 퍼지 매칭해 보정하고,
   기존 효과 점수 규칙 + 내 파티 역할 보정으로 왼쪽/가운데/오른쪽 1순위를 낸다.
2. 카오스 '?' 이벤트 — 이벤트 이름/선택지/보상 장비가 잡히면 단계별 선택지 →
   보상 장비(등급·부위·효과) → 내 파티 3명 중 누구에게 추천 장비인지 연결한다.
3. 장비 누구 줄지 — 장비 이름/효과가 잡히면 내 파티 3명 각각의 추천 여부를
   guide.gear(길잡이 추천 장비)·역할·효과 키워드로 판정해 1순위와 한 줄 이유를 낸다.

원칙: 사이트에 없는 'BEST 순위'는 지어내지 않는다. 직접 추천 목록에 있으면
그 근거를, 없으면 효과 키워드 기반 추정임을 분명히 표시한다.
"""

import re

from . import cards, data, matching, removal_copy, roles

GUIDE_EQUIPMENT = data.GUIDE_EQUIPMENT
GUIDE_EVENTS = data.GUIDE_EVENTS
GUIDE_CARDS = data.GUIDE_CARDS
GUIDE_GEAR_ALIASES = data.GUIDE_GEAR_ALIASES
GUIDE_PARTNERS = data.GUIDE_PARTNERS

RARITY_SCORE = {"신화": 30, "전설": 20, "희귀": 10, "일반": 0}
RARITY_ORDER = {"신화": 0, "전설": 1, "희귀": 2, "일반": 3}


# ------------------------------------------------------------------ 공통 도우미

def party_of(checklist):
    """체크리스트의 즐겨찾기 전투원(내 파티) 앞 3명."""
    if not isinstance(checklist, dict):
        return []
    favs = checklist.get("favorite_combatants")
    if not isinstance(favs, (list, tuple)):
        return []
    out = []
    for n in favs:
        if isinstance(n, str) and n in data.JOB_OF and n not in out:
            out.append(n)
        if len(out) == 3:
            break
    return out


def resolve_gear_name(name):
    """guide.gear에 적힌 장비 이름을 guide_equipment 키로 맞춘다.

    길잡이 사이트가 '타이탄 강화복'처럼 줄여 적은 2종만 별칭으로 잇는다.
    """
    if not isinstance(name, str):
        return None
    name = name.strip()
    if name in GUIDE_EQUIPMENT:
        return name
    alias = GUIDE_GEAR_ALIASES.get(name)
    if alias in GUIDE_EQUIPMENT:
        return alias
    return None


def _guide_of(name):
    info = cards.COMBATANT_CARDS.get(name)
    if not isinstance(info, dict):
        return {}
    guide = info.get("guide")
    return guide if isinstance(guide, dict) else {}


def guide_partners_of(name):
    guide = _guide_of(name)
    out = []
    for p in guide.get("partners") or []:
        if not isinstance(p, str):
            continue
        meta = GUIDE_PARTNERS.get(p) or GUIDE_PARTNERS.get(data.GUIDE_PARTNER_ALIASES.get(p, "")) or {}
        out.append({
            "name": p,
            "cls": meta.get("cls", ""),
            "rarity": meta.get("rarity"),
        })
    return out


# ------------------------------------------------------------------ 장비 데이터 인덱스

_GEAR_NAMES = list(GUIDE_EQUIPMENT.keys())
_GEAR_NORM_INDEX = {}


def _gear_users_map():
    """장비 이름 → 그 장비를 guide.gear에 추천받은 전투원 [(이름, 부위)]."""
    users = {}
    for name, info in cards.COMBATANT_CARDS.items():
        guide = info.get("guide") if isinstance(info, dict) else None
        if not isinstance(guide, dict):
            continue
        gear = guide.get("gear")
        if not isinstance(gear, dict):
            continue
        for slot, names in gear.items():
            if not isinstance(names, list):
                continue
            for raw in names:
                resolved = resolve_gear_name(raw)
                if not resolved:
                    continue
                lst = users.setdefault(resolved, [])
                if not any(n == name for n, _s in lst):
                    lst.append((name, slot))
    return users


GEAR_USERS = _gear_users_map()


def _build_norm_index():
    for gname in _GEAR_NAMES:
        key = matching.normalize(gname)
        _GEAR_NORM_INDEX.setdefault(key, []).append(gname)


_build_norm_index()


def find_gear_names(text, fuzzy=True):
    """텍스트에서 장비 이름을 찾는다(긴 이름 우선). 반환: [장비명...]"""
    if not text:
        return []
    found = []
    hay = matching.normalize(text)
    # 1) 정확/퍼지 이름 매칭
    for m in matching.match_names(text, _GEAR_NAMES):
        if m["name"] not in found:
            found.append((m["pos"], m["name"]))
    # 2) 공백·기호를 뺀 문자열 안에 이름이 그대로 들어 있는 경우(줄바꿈 깨짐 보완)
    for key, names in _GEAR_NORM_INDEX.items():
        if len(key) < 3:
            continue
        pos = hay.find(key)
        if pos >= 0:
            for n in names:
                if n not in [x[1] for x in found]:
                    found.append((pos, n))
    found.sort(key=lambda x: (x[0], -len(x[1])))
    out = []
    for _pos, name in found:
        if name not in out:
            out.append(name)
    if not out and fuzzy:
        # 3) 이름은 못 읽었고 효과 문구만 읽힌 경우: 효과 문구 유사도로 찾는다.
        q = matching.normalize(text)
        if len(q) >= 6:
            best, score = None, 0.0
            for gname, info in GUIDE_EQUIPMENT.items():
                sim = _text_similarity(q, matching.normalize(info.get("effect", "")))
                if sim > score:
                    best, score = gname, sim
            if best and score >= 0.55:
                out.append(best)
    return out


def _bigrams(text):
    s = matching.normalize(text)
    if len(s) < 2:
        return {s} if s else set()
    return {s[i:i + 2] for i in range(len(s) - 1)}


def _text_similarity(a_norm, b_norm):
    """OCR 조각과 실제 문구의 유사도(0~1). a=읽힌 글자, b=실제 문구."""
    if not a_norm or not b_norm:
        return 0.0
    ab, bb = _bigrams(a_norm), _bigrams(b_norm)
    if not ab or not bb:
        return 0.0
    inter = len(ab & bb)
    recall = inter / len(bb)      # 실제 문구를 얼마나 담았는지
    precision = inter / len(ab)   # 읽힌 글자 중 실제 문구인 비율
    return round(0.65 * recall + 0.35 * precision, 3)


# ------------------------------------------------------------------ 장비 → 누구에게

def _gear_view(name):
    info = GUIDE_EQUIPMENT.get(name) or {}
    return {
        "name": name,
        "slot": info.get("slot", ""),
        "rarity": info.get("rarity", ""),
        "effect": info.get("effect", ""),
        "how": info.get("how", ""),
    }


def gear_advice(gear_name, party=()):
    """장비 하나에 대해 내 파티 3명 중 누구에게 줄지 판정한다."""
    resolved = resolve_gear_name(gear_name)
    if not resolved:
        return {
            "found": None,
            "gear": None,
            "party": list(party),
            "ranking": [],
            "pick": None,
            "headline": f"'{gear_name}' 장비를 데이터에서 못 찾았어 (이름 확인 필요)",
            "summary": "장비 512종 DB에 없는 이름이야. OCR이 깨졌으면 다시 읽거나 검색 탭에서 이름으로 찾아줘.",
            "lines": [],
        }
    gear = _gear_view(resolved)
    cats = roles.category_scores(gear["effect"])
    users = GEAR_USERS.get(resolved, [])
    user_names = [n for n, _s in users]
    ranking = []
    for member in party:
        direct = member in user_names
        fit, fit_reasons = roles.fit_reasons(member, cats)
        specificity = max(0, 30 - len(users)) if direct else 0
        score = (100 + specificity + fit) if direct else fit
        reasons = []
        if direct:
            slot = next((s for n, s in users if n == member), gear["slot"])
            reasons.append(f"CZN 길잡이 추천 장비 ({slot}) — 길잡이 추천 {len(users)}명 중 내 파티")
            if fit_reasons:
                reasons.extend(fit_reasons)
        else:
            reasons.extend(fit_reasons or ["역할·효과 키워드 뚜렷한 일치 없음"])
            if users:
                reasons.append(f"길잡이 추천은 다른 캐릭터 {len(users)}명에게 있음")
        ranking.append({
            "name": member,
            "role": roles.role_text(member),
            "guide_recommended": direct,
            "score": round(score, 1),
            "fit": fit,
            "reasons": reasons,
            "partners": guide_partners_of(member),
        })
    ranking.sort(key=lambda r: (-r["score"], party.index(r["name"]) if r["name"] in party else 99))
    pick = None
    direct_hits = [r for r in ranking if r["guide_recommended"]]
    if direct_hits:
        pick = direct_hits[0]
    elif ranking and ranking[0]["fit"] > 0 and len(ranking) >= 1:
        # 직접 추천 목록에는 없지만 키워드가 맞는 경우
        if len(ranking) == 1 or ranking[0]["fit"] > ranking[1]["fit"]:
            pick = ranking[0]
    lines = [f"[{resolved}] {gear['rarity']} · {gear['slot']}"]
    lines.append("효과: " + gear["effect"].replace("\n", " / "))
    if gear["how"]:
        lines.append("획득처: " + gear["how"])
    if users:
        shown = ", ".join(user_names[:8])
        more = f" 외 {len(user_names) - 8}명" if len(user_names) > 8 else ""
        lines.append(f"길잡이 추천 캐릭터({len(users)}명): {shown}{more}")
    if party:
        lines.append("")
        lines.append("[내 파티 누구에게?] " + " · ".join(party))
        for i, r in enumerate(ranking, 1):
            star = "★ 추천 1순위 " if pick and r["name"] == pick["name"] else f"{i}. "
            badge = " [추천 장비]" if r["guide_recommended"] else ""
            lines.append(f"{star}{r['name']} ({roles.role_label(r['name'])}){badge}")
            for reason in r["reasons"]:
                lines.append("   - " + reason)
            if r["partners"]:
                partners = ", ".join(p["name"] for p in r["partners"][:3])
                lines.append(f"   - 추천 파트너: {partners}")
    else:
        lines.append("")
        lines.append("체크 탭에서 내 파티(즐겨찾기 전투원)를 골라 두면 누구에게 줄지 바로 판정해줘.")
    if pick:
        direct = pick["guide_recommended"]
        why = pick["reasons"][0] if pick["reasons"] else ""
        if direct:
            headline = f"{resolved} ({gear['rarity']} {gear['slot']}) → {pick['name']} 추천!"
        else:
            headline = f"{resolved} ({gear['rarity']} {gear['slot']}) → {pick['name']} (효과 키워드 기준)"
        summary = why + (" · 길잡이 추천 목록에 있어" if direct else " · 길잡이 추천 목록엔 없는 추정")
    elif ranking and ranking[0]["fit"] > 0 and party:
        best_fit = ranking[0]["fit"]
        tied_names = [r["name"] for r in ranking if r["fit"] == best_fit]
        headline = (f"{resolved} ({gear['rarity']} {gear['slot']}) → "
                    + " · ".join(tied_names) + " (효과 키워드 기준 동률)")
        summary = (f"역할·효과 키워드상 {' · '.join(tied_names)}에게 맞지만 우열은 없어. "
                   "빈 슬롯·부족한 역할을 보고 골라줘.")
    else:
        headline = f"{resolved} ({gear['rarity']} {gear['slot']}) → 누구에게 줄지 판정 보류"
        summary = ("파티를 먼저 골라줘 (체크 탭)." if not party
                   else "내 파티 역할·효과 키워드로 뚜렷한 우위가 없어 (미확인). 길잡이 추천: "
                        + (", ".join(user_names[:5]) or "없음"))
    return {
        "found": resolved,
        "gear": gear,
        "party": list(party),
        "ranking": ranking,
        "pick": pick,
        "guide_users": user_names,
        "headline": headline,
        "summary": summary,
        "lines": lines,
    }


# ------------------------------------------------------------------ 이벤트 DB

def _event_id(ev):
    return f"{ev.get('area', '')}|{ev.get('name', '')}"


def _short_choice(choice):
    """선택지 문구에서 첫 [ ... ] 괄호 내용만 짧게 뽑는다."""
    m = re.search(r"\[([^\]]+)\]", choice or "")
    if m:
        return "[" + m.group(1).strip() + "]"
    return (choice or "선택").strip()[:20] or "선택"


def _choice_brackets(choice):
    return [m.strip() for m in re.findall(r"\[([^\]]+)\]", choice or "") if m.strip()]


def _option_advice(step, party):
    adv = gear_advice(step["item"], party)
    gear = adv["gear"] or {}
    pick = adv["pick"]
    direct = bool(pick and pick["guide_recommended"])
    fit = pick["fit"] if pick else 0.0
    effect_score = 0.0
    try:
        scored = matching.score_effect_text(gear.get("effect", ""))
        if scored:
            effect_score = scored["score"]
    except Exception:
        effect_score = 0.0
    score = (60 + 20 * min(len(adv["guide_users"]), 3)) if direct else 0
    score += max(0.0, fit) * 0.6 + RARITY_SCORE.get(step["rarity"], 0) + effect_score * 0.25
    if pick:
        who = pick["name"]
        if direct:
            note = f"{who} 추천!"
        elif fit > 0:
            note = f"{who}에게 맞는 효과 (키워드 기준)"
        else:
            note = "파티 추천 근거 없음"
    elif not party:
        note = "파티를 먼저 골라줘"
    elif adv["ranking"] and adv["ranking"][0]["fit"] > 0:
        best_fit = adv["ranking"][0]["fit"]
        tied_names = [r["name"] for r in adv["ranking"] if r["fit"] == best_fit]
        who = " · ".join(tied_names)
        fit = best_fit
        note = f"{who}에게 맞는 효과 (키워드 기준 동률)"
    else:
        note = "추천 근거 없음"
    return {
        "stage": step.get("stage", ""),
        "choice": step.get("choice", ""),
        "short_choice": _short_choice(step.get("choice", "")),
        "item": step["item"],
        "rarity": step.get("rarity", ""),
        "slot": step.get("slot", ""),
        "effect": step.get("effect", ""),
        "gear_advice": adv,
        "party_note": note,
        "direct": direct,
        "fit": fit,
        "score": round(score, 1),
    }


def _stage_number(stage):
    m = re.match(r"(\d+)", stage or "")
    return int(m.group(1)) if m else 999


def event_advice(event, party=()):
    """이벤트 하나의 단계별 선택지·보상 장비·파티 추천을 정리한다."""
    by_stage = {}
    order = []
    for step in event.get("steps", []):
        key = step.get("stage", "") or "?"
        if key not in by_stage:
            by_stage[key] = []
            order.append(key)
        by_stage[key].append(_option_advice(step, party))
    order.sort(key=lambda s: (999 if s == "?" else _stage_number(s), s))

    stages = []
    head_parts = []
    for key in order:
        options = by_stage[key]
        options.sort(key=lambda o: (-o["score"], o["choice"]))
        top = options[0]
        tied = len(options) > 1 and options[1]["score"] == top["score"]
        pick = None if tied or top["score"] <= 0 else top
        stage_label = f"{key}단계" if key != "?" else "단계 정보 없음"
        stages.append({
            "stage": key,
            "label": stage_label,
            "options": options,
            "pick": pick,
        })
        for opt in options:
            if opt.get("direct") and opt.get("party_note"):
                head_parts.append(
                    f"{stage_label} {opt['short_choice']} → {opt['item']}({opt['rarity']}) → {opt['party_note']}"
                )
        if pick is not None and not pick.get("direct") and pick.get("party_note"):
            head_parts.append(
                f"{stage_label} {pick['short_choice']} → {pick['item']}({pick['rarity']}) → {pick['party_note']}"
            )

    title = f"{event.get('name', '')} ({event.get('area', '')})"
    if head_parts:
        headline = f"{event.get('name', '')} {head_parts[0]}"
        if len(head_parts) > 1:
            headline += f" 외 {len(head_parts) - 1}개 보상"
    else:
        headline = f"{title} — 이벤트 보상 " + str(sum(len(s["options"]) for s in stages)) + "개"

    lines = [
        f"[{event.get('name', '')}] {event.get('area', '')} · CZN 길잡이 이벤트 보상 DB",
    ]
    if event.get("name") == "이벤트 정보 없음":
        lines.append("이 이벤트는 획득 방법·선택지 정보가 아직 사이트에 없어.")
    for st in stages:
        lines.append("")
        lines.append(f"· {st['label']}")
        for opt in st["options"]:
            pick_mark = "★ " if st["pick"] is opt else "  "
            lines.append(
                f"{pick_mark}{opt['short_choice']} → {opt['item']} ({opt['rarity']} {opt['slot']}) → {opt['party_note']}"
            )
            lines.append(f"     선택지: {opt['choice'] or '선택지 정보 없음'}")
            lines.append(f"     효과: {opt['effect'].replace(chr(10), ' / ')}")
            if opt["gear_advice"].get("guide_users"):
                us = opt["gear_advice"]["guide_users"]
                more = f" 외 {len(us) - 5}명" if len(us) > 5 else ""
                lines.append(f"     길잡이 추천 캐릭터: {', '.join(us[:5])}{more}")
        if st["pick"] is None and len(st["options"]) > 1:
            top_score = st["options"][0]["score"]
            tied_opts = [o for o in st["options"] if o["score"] == top_score]
            if len(tied_opts) > 1 and top_score > 0:
                names = " / ".join(o["short_choice"] for o in tied_opts)
                lines.append(f"  → {names} 점수가 같아 동률이야. 위 추천 보상 중 빈 슬롯·부족한 역할을 보고 골라줘.")
            else:
                lines.append("  → 1순위 판정 보류 (효과 점수가 전부 낮음)")
    return {
        "id": _event_id(event),
        "name": event.get("name", ""),
        "area": event.get("area", ""),
        "stages": stages,
        "headline": headline,
        "lines": lines,
        "party": list(party),
    }


def _event_names():
    return [ev.get("name", "") for ev in GUIDE_EVENTS if ev.get("name")]


def find_events(text):
    """텍스트에서 이벤트를 찾는다.

    우선순위: 이벤트 이름 → 보상 장비 이름 → 선택지 [괄호] 문구.
    반환: [(이벤트, 찾은 이유)] — 중복 없이.
    """
    text = str(text or "")
    if not text.strip():
        return []
    hits = []
    seen = set()

    def add(ev, how):
        eid = _event_id(ev)
        if eid in seen:
            return
        seen.add(eid)
        hits.append((ev, how))

    # 1) 이벤트 이름 (정확 매칭 우선, 오인식 보정은 매우 제한적으로만)
    # v0.5.3: 이벤트 이름은 대부분 8자 이하라 1글자만 달라도 다른 이벤트로 오인된다
    # (실제 화면 `성서의 감시자` → DB `금서의 감시자` 오매칭). 그래서 오인식 매칭은
    # 8자 이상 이름에서 1글자 차이·유사도 0.9 이상일 때만 받고, 화면이
    # `이벤트 [다른 이름]`으로 DB에 없는 다른 이벤트를 가리키면 퍼지 매칭을 버린다.
    names = _event_names()
    event_refs = {matching.normalize(x) for x in _EVENT_REF_RE.findall(text)}
    for m in matching.match_names(text, names):
        nn = matching.normalize(m["name"])
        if not m["exact"]:
            window = m.get("matched") or ""
            dist = matching.edit_distance(window, nn, limit=2)
            if len(nn) < 8 or dist > 1 or (1 - dist / len(nn)) < 0.9:
                continue
            if event_refs and nn not in event_refs:
                continue
        for ev in GUIDE_EVENTS:
            if ev.get("name") == m["name"]:
                add(ev, f"이벤트 이름 '{m['name']}'")
    # 2) 보상 장비 이름
    for gear in find_gear_names(text, fuzzy=False):
        for ev in GUIDE_EVENTS:
            if any(step.get("item") == gear for step in ev.get("steps", [])):
                add(ev, f"보상 장비 '{gear}'")
    # 3) 선택지 괄호 문구(4글자 이상) 또는 선택지 문장의 앞부분
    norm_text = matching.normalize(text)
    for ev in GUIDE_EVENTS:
        for step in ev.get("steps", []):
            phrases = _choice_brackets(step.get("choice", ""))
            hit = False
            for ph in phrases:
                key = matching.normalize(ph)
                if len(key) >= 4 and key in norm_text:
                    hit = True
                    break
            if hit:
                add(ev, f"선택지 '{_short_choice(step.get('choice', ''))}'")
                break
    # 4) 지역 이름만 잡힌 경우: 그 지역 이벤트 목록
    if not hits:
        for ev in GUIDE_EVENTS:
            area = ev.get("area", "")
            if area and matching.normalize(area) in norm_text:
                add(ev, f"지역 '{area}'")
    return hits


def event_advice_from_text(text, party=()):
    hits = find_events(text)
    if not hits:
        return None
    # 이벤트 이름으로 잡힌 것을 먼저, 그다음 위치 순
    advices = [event_advice(ev, party) for ev, _how in hits]
    reasons = [how for _ev, how in hits]
    if len(advices) == 1:
        adv = dict(advices[0])
        adv["matched_by"] = reasons[0]
        return adv
    # 여러 이벤트: 이벤트 이름으로 잡힌 것만 남기거나 모두 나열
    name_hits = [(ev, how) for ev, how in hits if how.startswith("이벤트 이름")]
    if name_hits:
        advices = [event_advice(ev, party) for ev, _how in name_hits]
    lines = []
    for i, adv in enumerate(advices):
        if i:
            lines.append("")
            lines.append("―" * 18)
        lines.extend(adv["lines"])
    return {
        "id": advices[0]["id"],
        "name": advices[0]["name"],
        "area": advices[0]["area"],
        "stages": advices[0]["stages"],
        "headline": advices[0]["headline"] + (f" 외 {len(advices) - 1}개 이벤트" if len(advices) > 1 else ""),
        "lines": lines,
        "events": advices,
        "party": list(party),
        "matched_by": reasons[0],
    }


# ------------------------------------------------------------------ 이벤트 DB에 없는 이벤트 (v0.5.3)

_EVENT_REF_RE = re.compile(r"이벤트\s*\[([^\]]+)\]")

# 이벤트 선택지 화면임을 알려 주는 문구. DB에 없는 이벤트도 화면 문구만으로 비교한다.
_EVENT_SCREEN_RE = re.compile(
    r"이벤트\s*\[|이벤트\s*발생|선택\s*카드\s*1장\s*(?:번뜩임|복제|제거)|"
    r"무작위\s*전투원\s*1회\s*번뜩임|장비\s*\[[^\]]+\]\s*획득|체력\s*\d+\s*%\s*감소"
)
_CHOICE_TITLE_EFFECT_WORDS = (
    "획득", "증가", "감소", "피해", "치유", "실드", "드로우", "비용", "발동",
    "대상", "아군", "자신의", "선택", "무작위", "장비", "이벤트", "체력",
    "번뜩임", "카드", "스트레스", "크레딧", "소멸", "부여", "회복", "생성", "발생",
)


def _is_effect_line(line):
    return matching.score_effect_text(line) is not None


def _is_choice_title(line):
    """이벤트 선택지 제목 줄인가 — 짧은 한글 구, 효과·비용 문구가 아닌 줄."""
    stripped = str(line or "").strip()
    norm = matching.normalize(stripped)
    if len(norm) < 2 or len(norm) > 12:
        return False
    if not re.fullmatch(r"[가-힣][가-힣\s]+", stripped):
        return False
    if stripped.endswith(".") or stripped.endswith("。"):
        return False
    if any(w in stripped for w in _CHOICE_TITLE_EFFECT_WORDS):
        return False
    if _is_effect_line(stripped):
        return False
    return True


def _choice_blocks(text):
    """이벤트 화면의 선택지 블록 [{title, effect_lines}] — 줄 순서 기준."""
    lines = [ln.strip() for ln in str(text or "").splitlines()]
    cleaned = [ln for ln in lines if ln and ln != matching.CHOICE_SEPARATOR]
    blocks = []
    current = None
    for i, line in enumerate(cleaned):
        if _is_choice_title(line):
            nxt = cleaned[i + 1] if i + 1 < len(cleaned) else ""
            if nxt and _is_effect_line(nxt):
                current = {"title": line, "effect_lines": []}
                blocks.append(current)
                continue
        if current is not None:
            current["effect_lines"].append(line)
    return [b for b in blocks if b["effect_lines"]]


def looks_like_event_screen(text):
    """이벤트 선택지 화면처럼 보이는가(DB 매칭 여부와 무관)."""
    return bool(_EVENT_SCREEN_RE.search(str(text or "")))


def unknown_event_advice(text, party=()):
    """이벤트 DB에 없는 이벤트 화면이면 화면 선택지 문구만으로 비교한 조언.

    반환: dict 또는 None. 이벤트 보상·이름은 지어내지 않고, 화면에 적힌 선택지
    문구(효과·비용)만 점수로 비교한다.
    """
    text = str(text or "")
    if not _EVENT_SCREEN_RE.search(text):
        return None
    blocks = _choice_blocks(text)
    if len(blocks) < 2:
        return None
    party = [p for p in (party or []) if isinstance(p, str) and p in data.JOB_OF][:3]
    options = []
    total = len(blocks)
    for i, b in enumerate(blocks):
        effect_text = "\n".join(b["effect_lines"])
        body = b["title"] + "\n" + effect_text
        scored = matching.score_effect_text(body)
        base = scored["score"] if scored else 0.0
        reasons = list(scored["reasons"]) if scored else []
        bonus, party_reasons = roles.party_role_bonus(body, party)
        pos = matching._position_label(i, total, body)
        options.append({
            "index": i,
            "title": b["title"],
            "position": pos,
            "name": f"{pos} · {b['title']}",
            "short_choice": f"{pos.split()[0]} {b['title']}",
            "effect": effect_text.replace("\n", " / "),
            "score": round(base + bonus, 1),
            "base_score": round(base, 1),
            "party_bonus": bonus,
            "reasons": reasons + party_reasons,
            "chosen": False,
        })
    ranked = sorted(options, key=lambda o: (-o["score"], o["index"]))
    top = ranked[0]
    tied = len(ranked) > 1 and ranked[1]["score"] == top["score"]
    pick = None if tied or top["score"] <= 0 else top
    if pick is not None:
        pick["chosen"] = True
    lines = [
        "[이벤트 DB에 없는 이벤트] 이 화면은 CZN 길잡이 이벤트 DB에 없어. "
        "이벤트 보상·이름은 지어내지 않고, 화면에 적힌 선택지 문구만으로 비교했어.",
        "",
    ]
    for rank_i, c in enumerate(ranked):
        mark = "★ 1순위 " if pick is c else f"{rank_i + 1}. "
        lines.append(f"{mark}{c['name']} (점수 {c['score']})")
        lines.append(f"     선택지 문구: {c['effect']}")
        for r in c["reasons"]:
            lines.append(f"     - {r}")
    lines.append("")
    lines.append("※ 등급·이벤트 데이터가 없는 화면이라 효과 문구 기준 비교야. 절대값이 아니야.")
    if pick is not None:
        headline = f"이벤트 DB에 없는 이벤트 · {pick['short_choice']} 추천"
        summary = " · ".join(pick["reasons"][:2]) if pick["reasons"] else "효과 문구 기준 비교"
    elif tied:
        names = ", ".join(c["name"] for c in ranked if c["score"] == top["score"])
        headline = "이벤트 DB에 없는 이벤트 — 1순위 동률"
        summary = f"{names} 점수가 같아 파티·체력 상황을 보고 골라줘."
    else:
        headline = "이벤트 DB에 없는 이벤트 — 1순위 판정 보류 (미확인)"
        summary = "선택지 문구 점수가 전부 낮거나 비용이라 권할 수 없어."
    return {
        "name": "",
        "known": False,
        "options": ranked,
        "pick": pick,
        "headline": headline,
        "summary": summary,
        "lines": lines,
        "party": party,
        "matched_by": "DB에 없는 이벤트",
    }


# ------------------------------------------------------------------ 번뜩임 매칭

def _guide_card_index():
    """{카드 제목: {"owner": 전투원, "card": 카드 dict}}"""
    index = {}
    for owner, info in GUIDE_CARDS.items():
        for card in info.get("cards", []):
            title = card.get("name")
            if isinstance(title, str) and title:
                index[title] = {"owner": owner, "card": card}
    return index


GUIDE_CARD_INDEX = _guide_card_index()
# 기존 표기(공백·콜론 차이)에서 길잡이 카드 제목으로 가는 별칭
_TITLE_COMPAT = {}
for _title in list(GUIDE_CARD_INDEX):
    _TITLE_COMPAT[matching.normalize(_title)] = _title
for _alias, _canon in cards.CARD_ALIASES.items():
    if _canon in GUIDE_CARD_INDEX:
        _TITLE_COMPAT.setdefault(matching.normalize(_alias), _canon)
    if _alias in GUIDE_CARD_INDEX:
        _TITLE_COMPAT.setdefault(matching.normalize(_canon), _alias)


def _all_card_titles():
    titles = list(GUIDE_CARD_INDEX)
    for old in cards.CARD_INFO:
        if old not in GUIDE_CARD_INDEX:
            titles.append(old)
    for alias in cards.CARD_ALIASES:
        if alias not in titles:
            titles.append(alias)
    return titles


ALL_CARD_TITLES = _all_card_titles()


def canonical_card_title(name):
    if name in GUIDE_CARD_INDEX:
        return name
    return _TITLE_COMPAT.get(matching.normalize(name), name)


def _card_variants(guide_title):
    entry = GUIDE_CARD_INDEX.get(guide_title)
    if not entry:
        return []
    card = entry["card"]
    out = [{
        "n": 0,
        "label": "기본형",
        "cost": card.get("cost", ""),
        "type": card.get("type", ""),
        "tags": card.get("tags") or [],
        "effect": card.get("effect", ""),
    }]
    for ep in card.get("epiphanies") or []:
        out.append({
            "n": ep.get("n", 0),
            "label": f"번뜩임 {ep.get('n')}",
            "cost": ep.get("cost", ""),
            "type": ep.get("type", ""),
            "tags": ep.get("tags") or [],
            "effect": ep.get("effect", ""),
        })
    return out


def _canonical_segment(variant):
    name = variant.get("name", "")
    tags = " / ".join(variant.get("tags") or [])
    parts = [str(variant.get("cost", "")), name, str(variant.get("type", ""))]
    if tags:
        parts.append(tags)
    parts.append(str(variant.get("effect", "")))
    return "\n".join(p for p in parts if p != "")


def _line_skeleton(line):
    """숫자만 가린 줄 골격. '치유 212%' 와 '치유 200%' 를 같은 줄로 본다."""
    return re.sub(r"\d+", "#", matching.normalize(line))


def _merge_canonical(variant, segment):
    """실제 번뜩임 문구로 보정하되, OCR이 읽은 비용/추가 문구는 남긴다.

    OCR이 보여 준 비용(0 등)이나 길잡이 문구에 없는 추가 효과 줄을 버리면
    화면에 실제로 적힌 정보를 잃는다. 문구가 깨진 줄은 보정 문구로 대신한다.
    반환: (채점용 텍스트, 실제 문구에 없어 덧붙인 OCR 줄 목록)
    """
    canonical = _canonical_segment(variant)
    lines = [ln.strip() for ln in str(segment or "").splitlines() if ln.strip()]
    ocr_cost = None
    for ln in lines:
        if re.fullmatch(r"[0-9Xx]+", ln):
            ocr_cost = ln
            break
    if ocr_cost is not None:
        rest = canonical.split("\n", 1)
        canonical = ocr_cost + ("\n" + rest[1] if len(rest) > 1 else "")
    canon_norm = matching.normalize(canonical)
    canon_bigrams = _bigrams(canonical)
    canon_skeletons = {_line_skeleton(ln) for ln in canonical.split("\n")}
    extras = []
    for ln in lines:
        ln_norm = matching.normalize(ln)
        if len(ln_norm) < 3:
            continue
        if ln_norm in canon_norm:
            continue
        if _line_skeleton(ln) in canon_skeletons:
            continue  # 숫자만 다른 같은 효과 줄 → 보정 문구의 숫자를 따른다
        lb = _bigrams(ln)
        if lb and len(lb & canon_bigrams) / len(lb) >= 0.55:
            continue  # 실제 문구에 이미 들어 있는 줄(일부만 깨진 줄 포함)
        extras.append(ln)
    if extras:
        canonical = canonical + "\n" + "\n".join(extras)
    return canonical, extras


def _variant_text(variant):
    tags = " ".join(variant.get("tags") or [])
    return f"{variant.get('type', '')} {tags} {variant.get('effect', '')}"


def match_epiphany_variant(segment, card_title=None):
    """선택지 한 칸(OCR)에 가장 맞는 고유 카드 번뜩임 변형을 찾는다.

    반환: dict(guide_title, owner, variant, similarity, source) 또는 None
    """
    seg_norm = matching.normalize(segment)
    if not seg_norm:
        return None
    candidates = []
    if card_title and card_title in GUIDE_CARD_INDEX:
        candidates.append(card_title)
    else:
        # 1) 카드 제목 직접 매칭 (퍼지 포함)
        for m in matching.match_names(segment, ALL_CARD_TITLES):
            t = canonical_card_title(m["name"])
            if t in GUIDE_CARD_INDEX and t not in candidates:
                candidates.append(t)
        # 2) 제목이 안 잡혔으면 전체 카드 효과 문구와 비교해 가장 비슷한 카드 찾기
        if not candidates:
            best_title, best_sim = None, 0.0
            for title in GUIDE_CARD_INDEX:
                for v in _card_variants(title):
                    sim = _text_similarity(seg_norm, matching.normalize(_variant_text(v)))
                    if sim > best_sim:
                        best_title, best_sim = title, sim
            if best_title and best_sim >= 0.62:
                candidates.append(best_title)
    best = None
    for title in candidates:
        entry = GUIDE_CARD_INDEX[title]
        for v in _card_variants(title):
            sim = _text_similarity(seg_norm, matching.normalize(_variant_text(v)))
            # 카드 제목이 같이 잡혀 있으면 제목 일치 보정
            if matching.normalize(title) in seg_norm:
                sim = min(1.0, sim + 0.08)
            if best is None or sim > best["similarity"]:
                cand = dict(v)
                cand["name"] = title
                best = {
                    "guide_title": title,
                    "owner": entry["owner"],
                    "variant": cand,
                    "similarity": sim,
                }
    if best is None or best["similarity"] < 0.42:
        return None
    best["matched_by_name"] = matching.normalize(best["guide_title"]) in seg_norm
    return best


def _epiphany_choice(segment, index, total, party):
    """선택지 한 칸 → 점수·이유·보정 결과."""
    match = match_epiphany_variant(segment)
    corrected = None
    card_title = None
    owner = None
    variant_label = None
    sim = 0.0
    if match:
        card_title = match["guide_title"]
        owner = match["owner"]
        variant_label = match["variant"]["label"]
        sim = match["similarity"]
        variant = match["variant"]
        if sim >= 0.5:
            text_for_score, extras = _merge_canonical(variant, segment)
            corrected = str(variant.get("effect", ""))
            if extras:
                corrected += "\n" + "\n".join(extras)
    if not corrected:
        text_for_score = segment
    scored = matching.score_effect_text(text_for_score)
    base_score = scored["score"] if scored else 0.0
    base_reasons = list(scored["reasons"]) if scored else []
    bonus, party_reasons = roles.party_role_bonus(text_for_score, party)
    pos = matching._position_label(index, total, segment)
    if card_title:
        name = f"{pos} · {card_title}"
        if variant_label and sim >= 0.5:
            name += f" ({variant_label})"
    else:
        name = matching._segment_name(segment, index, total)
    reasons = base_reasons + party_reasons
    if match:
        if sim >= 0.5:
            reasons.insert(0, f"실제 문구 매칭 {int(round(sim * 100))}% ({owner}·{card_title} {variant_label})")
        else:
            reasons.insert(0, f"비슷한 카드 추정 {int(round(sim * 100))}% ({card_title} {variant_label}) — 문구 보정 보류")
    if corrected:
        reasons.append("OCR 문구를 실제 효과 문구로 보정")
    return {
        "index": index,
        "position": pos,
        "kind": "번뜩임",
        "name": name,
        "card": card_title,
        "owner": owner,
        "variant": variant_label,
        "similarity": sim,
        "corrected": corrected is not None,
        "corrected_effect": corrected or "",
        "ocr_effect": segment,
        "score": round(base_score + bonus, 1),
        "base_score": round(base_score, 1),
        "party_bonus": bonus,
        "reasons": reasons,
        "exact": sim >= 0.5,
        "known": bool(match),
    }


def epiphany_advice(text, party=()):
    """3칸(또는 2칸) 번뜩임 선택지를 매칭·채점해 1순위를 낸다.

    반환: dict(choices, pick, headline, summary, lines) 또는 None
    """
    segments = matching.split_choice_segments(text)
    if len(segments) < 2:
        return None
    choices = []
    for i, seg in enumerate(segments):
        ch = _epiphany_choice(seg, i, len(segments), party)
        if ch["known"]:
            choices.append(ch)
    # 카드 이름이 하나라도 잡히고, 2칸 이상이 실제 카드 문구와 비슷해야 번뜩임 화면으로 본다.
    strong = [c for c in choices if c["similarity"] >= 0.5]
    if len(strong) < 2:
        return None
    # 매칭 실패한 칸도 있으면 원문 기준 점수로 함께 비교한다.
    if len(choices) < len(segments):
        for i, seg in enumerate(segments):
            if any(c["index"] == i for c in choices):
                continue
            choices.append(_epiphany_choice(seg, i, len(segments), party))
    choices.sort(key=lambda c: c["index"])
    ranked = sorted(choices, key=lambda c: (-c["score"], c["index"]))
    top = ranked[0]
    tied = len(ranked) > 1 and ranked[1]["score"] == top["score"]
    pick = None if tied or top["score"] <= 0 else top
    lines = ["[번뜩임 3선택] CZN 길잡이 실제 효과 문구와 비교해 보정했어."]
    if party:
        lines[0] += f" 내 파티: {' · '.join(party)}"
    lines.append("")
    for c in ranked:
        mark = "★ 1순위 " if pick is c else "- "
        lines.append(f"{mark}{c['name']} (점수 {c['score']}"
                     + (f", 기본 {c['base_score']} + 파티 {c['party_bonus']}" if party else "") + ")")
        for r in c["reasons"]:
            lines.append(f"    · {r}")
        if c["corrected"]:
            lines.append("    실제 효과: " + c["corrected_effect"].replace("\n", " / "))
    lines.append("")
    if pick:
        headline = f"1순위 · {pick['name']}"
        summary = pick["reasons"][0] if pick["reasons"] else ""
        if len(pick["reasons"]) > 1:
            summary += " · " + pick["reasons"][1]
    elif tied:
        names = ", ".join(c["name"] for c in ranked if c["score"] == top["score"])
        headline = "1순위 동률 — " + names
        summary = "점수가 같아 파티·빈 슬롯과 AP를 보고 골라줘."
    else:
        headline = "1순위 판정 불가 (미확인)"
        summary = "효과 문구로 비교했지만 전부 페널티·조건부라 권할 수 없어."
    # 카드 이름/번뜩임 번호가 모두 확인되면 사이트에 BEST 순위는 없다는 점을 밝힌다.
    lines.append("※ 길잡이 사이트에 번뜩임 BEST 순위는 없어. 실제 효과 문구 + 기본 점수 규칙 + 내 파티 역할 보정으로 계산한 추천이야.")
    return {
        "choices": choices,
        "ranked": ranked,
        "pick": pick,
        "headline": headline,
        "summary": summary,
        "lines": lines,
        "party": list(party),
    }


# ------------------------------------------------------------------ 통합 조언

def is_removal_screen(text):
    """OCR 텍스트가 `카드 제거` 화면인지 (v0.5.3)."""
    return removal_copy.is_removal_screen(text)


def is_copy_screen(text):
    """OCR 텍스트가 `카드 복제` 화면인지 (v0.5.3)."""
    return removal_copy.is_copy_screen(text)


def removal_advice(text, party=()):
    """`카드 제거` 화면 추천 (없으면 None)."""
    return removal_copy.removal_advice(text, party)


def copy_advice(text, party=()):
    """`카드 복제` 화면 추천 (없으면 None)."""
    return removal_copy.copy_advice(text, party)


def advise(text, party=(), owned=(), card_info=None, targets=()):
    """OCR/수동 입력 텍스트 하나로 이벤트·번뜩임·장비·제거·복제·기존 순위 판정을 모두 낸다."""
    party = [p for p in (party or []) if isinstance(p, str) and p in data.JOB_OF][:3]
    text = str(text or "")
    rank = matching.rank_choices(
        text, owned=owned, card_info=card_info, targets=targets, party=party)

    # v0.5.3: 카드 제거·복제 화면 자동 인식.
    #  - 헤더가 분명한 화면(`제거할 카드` / `복제할 카드`)은 번뜩임·이벤트·장비보다 우선한다.
    #    (카드 그리드 화면은 ` / ` 같은 글자 때문에 번뜩임 3선택으로 오인되기 쉽다.)
    #  - 사건 선택지에도 나오는 약한 표현(`1장 제거`·`정화를 요구`·`1장 복제`)은
    #    번뜩임·이벤트·장비가 하나도 없을 때만 제거·복제 화면으로 본다.
    screen = removal_copy.screen_detection(text)
    strong_screen = screen in ("copy", "removal")
    epiphany = None if strong_screen else epiphany_advice(text, party)
    event = event_advice_from_text(text, party)

    gear_names = find_gear_names(text)
    gear = None
    if gear_names:
        # 여러 장비 이름이 잡히면 가장 긴(구체적인) 이름 하나를 대표로 쓴다.
        gear = gear_advice(max(gear_names, key=len), party)
        if len(gear_names) > 1:
            gear["others"] = [g for g in gear_names if g != gear["found"]]

    removal = None
    copy = None
    unknown_event = None
    # 이벤트 이름 퍼지 매칭을 막았으므로, DB에 없는 이벤트 화면은 선택지 문구로 비교한다.
    if epiphany is None and event is None and screen not in ("copy", "removal"):
        unknown_event = unknown_event_advice(text, party)
    if epiphany is None:
        event_or_gear = event is not None or gear is not None or unknown_event is not None
        if screen == "copy" or (screen == "copy_weak" and not event_or_gear):
            copy = removal_copy.copy_advice(text, party)
        if screen == "removal" or (screen == "removal_weak" and not event_or_gear):
            removal = removal_copy.removal_advice(text, party)

    lines = []
    headline = ""
    summary = ""

    # 우선순위: 복제·제거 화면 → 번뜩임 → 이벤트 → 장비 → 기존 순위
    # 단, 이벤트 이름·선택지 없이 보상 '장비 이름'만 잡힌 경우엔 장비(누구 줄지)가 우선이다.
    event_primary = event is not None and not (
        gear is not None and str(event.get("matched_by", "")).startswith("보상 장비"))
    if copy is not None:
        primary = "copy"
        headline = copy["headline"]
        summary = copy["summary"]
    elif removal is not None:
        primary = "removal"
        headline = removal["headline"]
        summary = removal["summary"]
    elif epiphany:
        primary = "epiphany"
        headline = epiphany["headline"]
        summary = epiphany["summary"]
    elif event_primary:
        primary = "event"
        headline = event["headline"]
        first_stage = event["stages"][0] if event.get("stages") else None
        if first_stage and first_stage.get("options"):
            top = first_stage["pick"] or first_stage["options"][0]
            summary = f"{top['short_choice']} → {top['item']}({top['rarity']}) → {top['party_note']}"
        else:
            summary = "이벤트 보상 정보"
    elif gear:
        primary = "gear"
        headline = gear["headline"]
        summary = gear["summary"]
    elif event:
        primary = "event"
        headline = event["headline"]
        summary = "이벤트 보상 정보"
    elif unknown_event is not None:
        primary = "event_unknown"
        headline = unknown_event["headline"]
        summary = unknown_event["summary"]
    elif rank.get("pick"):
        primary = "rank"
        pick = rank["pick"]
        headline = f"1순위: {pick['name']} ({pick['kind']})"
        reasons = pick.get("reasons") or []
        summary = reasons[0] if reasons else rank.get("note", "")
    else:
        primary = "none"
        headline = "1순위 판정 불가 (미확인)"
        summary = rank.get("note", "")

    if primary == "copy":
        lines.extend(copy["lines"])
    elif primary == "removal":
        lines.extend(removal["lines"])
    elif primary == "epiphany":
        lines.extend(epiphany["lines"])
    elif primary == "event":
        lines.extend(event["lines"])
    elif primary == "gear":
        lines.extend(gear["lines"])
    elif primary == "event_unknown":
        lines.extend(unknown_event["lines"])
    if primary in ("copy", "removal", "epiphany", "event", "gear", "event_unknown"):
        lines.append("")

    if copy and primary != "copy":
        lines.extend(copy["lines"])
        lines.append("")
    if removal and primary != "removal":
        lines.extend(removal["lines"])
        lines.append("")
    if epiphany and primary != "epiphany":
        lines.extend(epiphany["lines"])
        lines.append("")
    if event and primary != "event":
        lines.extend(event["lines"])
        lines.append("")
    if gear and primary != "gear":
        lines.extend(gear["lines"])
        lines.append("")
    if unknown_event is not None and primary != "event_unknown":
        lines.extend(unknown_event["lines"])
        lines.append("")

    # 기존 선택지 순위(전투원·카드·효과 비교). 보정된 번뜩임/이벤트/장비가
    # 우선이면 중복·혼란을 막기 위해 그 아래에 참고로만 붙인다.
    if primary in ("rank", "none"):
        lines.append("[선택지 순위]")
        lines.append(rank.get("note", ""))
        for i, choice in enumerate(rank.get("choices", []), 1):
            mark = "★ " if rank.get("pick") is choice else f"{i}. "
            lines.append(f"{mark}{choice['name']} ({choice['kind']}, 점수 {choice['score']})")
            for reason in choice.get("reasons", []):
                lines.append(f"   - {reason}")
    elif rank.get("choices") and primary != "event_unknown":
        lines.append("[선택지 문구 기본 비교 (참고)]")
        for i, choice in enumerate(rank.get("choices", []), 1):
            lines.append(f"{i}. {choice['name']} ({choice['kind']}, 점수 {choice['score']})")

    return {
        "primary": primary,
        "headline": headline,
        "summary": summary,
        "lines": lines,
        "rank": rank,
        "epiphany": epiphany,
        "event": event,
        "gear": gear,
        "removal": removal,
        "copy": copy,
        "event_unknown": unknown_event,
        "screen": screen,
        "party": party,
    }


# ------------------------------------------------------------------ 빠른 검색

def search_events(query, party=(), limit=8):
    q = str(query or "").strip()
    qn = matching.normalize(q)
    if not qn:
        return []  # 빈 검색은 호출 쪽에서 전체 목록을 보여 준다.
    name_hits, other_hits = [], []
    for ev in GUIDE_EVENTS:
        if qn in matching.normalize(ev.get("name", "")):
            name_hits.append(ev)
            continue
        area_hit = qn in matching.normalize(ev.get("area", ""))
        step_hit = False
        for st in ev.get("steps", []):
            if (qn in matching.normalize(st.get("choice", ""))
                    or qn in matching.normalize(st.get("item", ""))
                    or qn in matching.normalize(st.get("effect", ""))):
                step_hit = True
                break
        if area_hit or step_hit:
            other_hits.append(ev)
    # fuzzy on event names (오타)
    if not name_hits:
        for m in matching.match_names(q, _event_names()):
            for ev in GUIDE_EVENTS:
                if ev.get("name") == m["name"] and ev not in name_hits:
                    name_hits.append(ev)
    ordered = name_hits + [e for e in other_hits if e not in name_hits]
    return [event_advice(ev, party) for ev in ordered[:limit]]


def search_gears(query, party=(), limit=8):
    q = str(query or "").strip()
    qn = matching.normalize(q)
    if not qn:
        return []
    exact, partial, effect_hits = [], [], []
    for gname, info in GUIDE_EQUIPMENT.items():
        gn = matching.normalize(gname)
        if gn == qn:
            exact.append(gname)
        elif qn in gn:
            partial.append(gname)
        elif qn in matching.normalize(info.get("effect", "")):
            effect_hits.append(gname)
    if not exact and not partial:
        for m in matching.match_names(q, _GEAR_NAMES):
            if m["name"] not in partial:
                partial.append(m["name"])
    ordered = exact + sorted(partial, key=len) + effect_hits
    out = []
    for gname in ordered[:limit]:
        out.append(gear_advice(gname, party))
    return out


def search_epiphanies(query, party=(), limit=6):
    """카드 이름·효과 문구로 고유 카드와 번뜩임 1~5를 찾는다."""
    q = str(query or "").strip()
    qn = matching.normalize(q)
    if not qn:
        return []
    title_hits = [t for t in GUIDE_CARD_INDEX if qn in matching.normalize(t)]
    if not title_hits:
        for m in matching.match_names(q, ALL_CARD_TITLES):
            t = canonical_card_title(m["name"])
            if t in GUIDE_CARD_INDEX and t not in title_hits:
                title_hits.append(t)
    effect_hits = []
    if len(title_hits) < limit:
        for title, entry in GUIDE_CARD_INDEX.items():
            if title in title_hits:
                continue
            for v in _card_variants(title):
                if qn and qn in matching.normalize(v.get("effect", "")):
                    effect_hits.append(title)
                    break
    out = []
    for title in (title_hits + effect_hits)[:limit]:
        entry = GUIDE_CARD_INDEX[title]
        card = entry["card"]
        lines = [f"[{title}] {entry['owner']} · {card.get('type', '')} · {card.get('cost', '')}코스트"
                 + (" · 신화 전용" if card.get("mythic") else "")]
        lines.append("기본형: " + card.get("effect", "").replace("\n", " / "))
        for ep in card.get("epiphanies") or []:
            scored = matching.score_effect_text(_canonical_segment({
                "name": title, **ep,
            }))
            score_txt = f" (기본 점수 {scored['score']})" if scored else ""
            bonus, party_reasons = roles.party_role_bonus(_canonical_segment({"name": title, **ep}), party)
            if bonus:
                score_txt += f" · 파티 보정 +{bonus}"
            lines.append(
                f"번뜩임 {ep.get('n')} ({ep.get('cost', '')}코스트, {ep.get('type', '')}"
                + (f", {' / '.join(ep.get('tags') or [])}" if ep.get("tags") else "")
                + "): " + ep.get("effect", "").replace("\n", " / ") + score_txt
            )
            for r in party_reasons[:1]:
                lines.append("    · " + r)
        out.append({
            "name": title,
            "owner": entry["owner"],
            "lines": lines,
        })
    return out


def search_all(query, party=(), limit=6):
    """빠른 검색 탭용: 이벤트·장비·번뜩임을 이름 하나로 한 번에 찾는다."""
    q = str(query or "").strip()
    party = [p for p in (party or []) if isinstance(p, str) and p in data.JOB_OF][:3]
    lines = []
    lines.append(f"검색어: {q}" + (f" · 내 파티: {' · '.join(party)}" if party else " · 내 파티 없음 (체크 탭에서 선택)"))
    lines.append("")
    events = search_events(q, party)
    gears = search_gears(q, party)
    cards_hit = search_epiphanies(q, party)
    if not (events or gears or cards_hit):
        lines.append("이벤트·장비·번뜩임 어디에서도 찾지 못했어. 이름을 조금만 줄여서 다시 검색해줘.")
        return {"lines": lines, "events": events, "gears": gears, "cards": cards_hit}

    if events:
        lines.append(f"=== 이벤트 {len(events)}개 ===")
        for adv in events:
            lines.extend(adv["lines"])
            lines.append("")
    if gears:
        lines.append(f"=== 장비 {len(gears)}개 ===")
        for adv in gears:
            lines.extend(adv["lines"])
            lines.append("")
    if cards_hit:
        lines.append(f"=== 고유 카드·번뜩임 {len(cards_hit)}개 ===")
        for card in cards_hit:
            lines.extend(card["lines"])
            lines.append("")
    return {"lines": lines, "events": events, "gears": gears, "cards": cards_hit}


def events_overview():
    """검색어가 비었을 때 보여 줄 이벤트 목록."""
    by_area = {}
    for ev in GUIDE_EVENTS:
        by_area.setdefault(ev.get("area", ""), []).append(ev.get("name", ""))
    lines = [f"CZN 길잡이 미확인 구역 이벤트 보상 DB — 이벤트 {len(GUIDE_EVENTS)}개 · {len(by_area)}개 지역",
             "이벤트 이름·보상 장비·선택지·효과로 검색할 수 있어.", ""]
    for area, names in by_area.items():
        lines.append(f"[{area}] {len(names)}개")
        lines.append("  " + ", ".join(names))
    return lines
