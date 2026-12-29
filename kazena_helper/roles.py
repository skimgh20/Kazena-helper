"""역할(딜러/서포터/실더) 가중치와 효과 키워드 분류 (v0.5.0).

PC `kazena_helper/advisor.py` 와 안드로이드 `Roles.kt` 가 같은 규칙을 쓴다.
사이트(loadczn)에 BEST 순위가 없어서, 실제 효과 문구 + 내 파티 역할로
어느 선택지·장비가 더 맞는지 상대 비교하는 용도다.
"""

import re

from . import cards, data

# (정규식, 기본점수, 수치 1당 점수, 수치 상한, 이유 문구)
ROLE_RULES = {
    "offense": [
        (r"피해량\s*\+?\s*(\d+)\s*%", 0, 0.35, 150, "피해량 {v}%"),
        (r"(?<!받는 )피해\s*(\d+)\s*%", 0, 0.25, 300, "피해 {v}%"),
        (r"치명타|치명\s*확률|치명\s*피해", 7, 0, 1, "치명타"),
        (r"공격력", 6, 0, 1, "공격력"),
        (r"약점\s*공격|약점|관통|피해\s*증폭|추가\s*피해|받는\s*피해\s*증가", 6, 0, 1, "약점·관통"),
        (r"타격|연속\s*:|연속\s*공격|추가\s*공격|협공|공격\s*카드", 5, 0, 1, "타격·공격 카드"),
        (r"개전", 6, 0, 1, "개전"),
        (r"처치\s*시|처형|격파", 4, 0, 1, "처치·격파"),
        (r"반격", 4, 0, 1, "반격"),
        (r"행동\s*포인트|AP", 5, 0, 1, "행동 포인트(AP)"),
        (r"비용[이가은는]?\s*\d*\s*감소|비용이?\s*0(?:이|가)?\s*(?:됩니다|됨)?", 5, 0, 1, "비용 감소"),
        (r"잔불|화상|출혈|중독|지속\s*피해", 4, 0, 1, "지속 피해"),
    ],
    "support": [
        (r"드로우|뽑을|핸드로", 8, 0, 1, "드로우"),
        (r"행동\s*포인트|AP", 9, 0, 1, "행동 포인트(AP)"),
        (r"치유|회복", 6, 0, 1, "치유·회복"),
        (r"실드", 5, 0, 1, "실드"),
        (r"스트레스\s*\d*\s*감소", 8, 0, 1, "스트레스 감소"),
        (r"스트레스\s*\d+\s*(?:증가|획득)", -8, 0, 1, "스트레스 증가"),
        (r"사기\s*\+?\s*\d+", 7, 0, 1, "사기"),
        (r"결의\s*\+?\s*\d+", 5, 0, 1, "결의"),
        (r"축복", 5, 0, 1, "축복"),
        (r"비용[이가은는]?\s*\d*\s*감소|비용이?\s*0(?:이|가)?\s*(?:됩니다|됨)?", 7, 0, 1, "비용 감소"),
        (r"비용[이가은는]?\s*\d+\s*증가|비용\s*증가", -7, 0, 1, "비용 증가"),
        (r"생성", 5, 0, 1, "카드 생성"),
        (r"소멸\s*2|선택\s*카드\s*제거|카드[를을]?\s*\d*\s*장?\s*제거", 5, 0, 1, "카드 소멸·제거"),
        (r"에고", 5, 0, 1, "에고"),
    ],
    "tank": [
        (r"방어력", 6, 0, 1, "방어력"),
        (r"체력", 5, 0, 1, "체력"),
        (r"피해\s*감소", 7, 0, 1, "피해 감소"),
        (r"실드", 5, 0, 1, "실드"),
        (r"불굴|도발|회피|면역", 5, 0, 1, "생존기"),
        (r"반격", 3, 0, 1, "반격"),
    ],
}


def guide_of(name):
    info = cards.COMBATANT_CARDS.get(name)
    if not isinstance(info, dict):
        return {}
    guide = info.get("guide")
    return guide if isinstance(guide, dict) else {}


def role_text(name):
    guide = guide_of(name)
    role = guide.get("role")
    if isinstance(role, str) and role.strip():
        return role.strip()
    job = data.JOB_OF.get(name)
    return data.JOB_ROLE.get(job, "")


def role_weights(name):
    """전투원의 역할 가중치 {'offense','support','tank'} (0~1)."""
    role = role_text(name)
    tokens = [t.strip() for t in re.split(r"[,/]", role) if t.strip()]
    weights = {"offense": 0.0, "support": 0.0, "tank": 0.0}
    for token in tokens:
        if "서브 딜러" in token or "보조 딜러" in token:
            weights["offense"] = max(weights["offense"], 0.7)
        elif "딜러" in token:
            weights["offense"] = 1.0
        if "서포터" in token or "행포" in token or "드로우" in token:
            weights["support"] = 1.0
        if "실더" in token or "탱커" in token:
            weights["tank"] = max(weights["tank"], 0.8)
    if not any(weights.values()):
        job_role = data.JOB_ROLE.get(data.JOB_OF.get(name, ""), "")
        if job_role == "딜러":
            weights["offense"] = 1.0
        elif job_role == "서포터":
            weights["support"] = 1.0
        elif job_role == "탱커":
            weights["tank"] = 0.8
    return weights


def role_label(name):
    weights = role_weights(name)
    labels = []
    if weights["offense"] >= 0.85:
        labels.append("딜러")
    elif weights["offense"] > 0:
        labels.append("서브 딜러")
    if weights["support"] > 0:
        labels.append("서포터")
    if weights["tank"] > 0:
        labels.append("실더")
    return "·".join(labels) if labels else "역할 미정"


def category_scores(effect_text):
    """효과 문구를 공격/서포터/탱커 키워드로 분류한다.

    반환: {"offense": (점수, [이유...]), "support": ..., "tank": ...}
    """
    text = str(effect_text or "")
    out = {}
    for cat, rules in ROLE_RULES.items():
        score = 0.0
        labels = []
        for pattern, base, per, cap, label in rules:
            m = re.search(pattern, text)
            if not m:
                continue
            value = 1
            if per:
                try:
                    value = min(int(m.group(1)), cap)
                except (IndexError, ValueError, TypeError):
                    value = 1
            score += base + per * value
            labels.append(label.format(v=value) if "{v}" in label else label)
        out[cat] = (round(score, 1), labels)
    return out


def fit_reasons(name, cats):
    """(fit 점수, 이유 목록) — 이 전투원 역할에 이 효과가 얼마나 맞는지."""
    weights = role_weights(name)
    matched = []
    total = 0.0
    best_cat, best_contrib = None, 0.0
    for cat, (score, labels) in cats.items():
        contrib = weights.get(cat, 0.0) * score
        total += contrib
        if labels and weights.get(cat, 0.0) > 0 and score > 0:
            matched.append((cat, labels))
        if contrib > best_contrib:
            best_cat, best_contrib = cat, contrib
    reasons = []
    if best_cat is not None:
        cat_labels = dict(matched).get(best_cat) or cats[best_cat][1]
        reasons.append(f"{role_label(name)} — {', '.join(cat_labels[:3])} 효과와 맞음")
    elif any(labels for _, labels in cats.values()):
        negs = [", ".join(labels[:2]) for cat, (_s, labels) in cats.items()
                if weights.get(cat, 0.0) > 0 and cats[cat][0] < 0]
        if negs:
            reasons.append(f"{role_label(name)} — {negs[0]}은 불리")
    return round(total, 1), reasons


def party_role_bonus(effect_text, party):
    """내 파티 역할 기준으로 효과 문구에 보너스 점수와 이유를 낸다."""
    cats = category_scores(effect_text)
    party = [p for p in (party or []) if isinstance(p, str)]
    if not party:
        return 0.0, []
    totals = {"offense": 0.0, "support": 0.0, "tank": 0.0}
    for member in party:
        w = role_weights(member)
        for cat in totals:
            totals[cat] += w.get(cat, 0.0)
    n = len(party)
    bonus = 0.0
    reasons = []
    for cat, (score, labels) in cats.items():
        avg_w = totals[cat] / n
        if avg_w <= 0 or score == 0:
            continue
        bonus += avg_w * score
        if score > 0 and labels:
            members = [m for m in party if role_weights(m).get(cat, 0.0) > 0]
            role_name = {"offense": "딜러", "support": "서포터", "tank": "실더"}[cat]
            if members:
                reasons.append(
                    f"내 파티 {role_name}({', '.join(members[:2])}) 우대: {', '.join(labels[:2])}"
                )
    return round(bonus * 0.5, 1), reasons
