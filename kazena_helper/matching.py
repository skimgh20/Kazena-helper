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
            reasons.append("얻으면 조합 완성: " + ", ".join(new_combos))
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


def rank_choices(text, owned=(), card_info=None, targets=()):
    """인식 텍스트 속 선택지들을 비교해 순위를 매긴다.

    targets: 체크리스트에 담아 둔 전투원·카드 이름(있으면 이유에 표시만 한다).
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
