"""추천·리세 판정 로직 (화면과 분리해서 테스트 가능하게)."""

from . import data


def combo_status(combo, owned):
    """조합 상태: ('완성'|'한 명 부족'|'멀음', 부족한 멤버 목록, 채운 대안 or None)."""
    owned = set(owned)
    # 원격 데이터 검증에서 강제하지만, 키가 빠져 있어도 죽지 않게 .get으로 읽는다.
    combo = combo if isinstance(combo, dict) else {}
    members = combo.get("members")
    members = [m for m in members if isinstance(m, str)] \
        if isinstance(members, (list, tuple)) else []
    alternatives = combo.get("alternatives")
    alternatives = [a for a in alternatives if isinstance(a, str)] \
        if isinstance(alternatives, (list, tuple)) else []
    missing = [m for m in members if m not in owned]
    filled_alt = None
    if alternatives:
        for alt in alternatives:
            if alt in owned:
                filled_alt = alt
                break
        if filled_alt is None:
            missing = missing + ["마지막 1자리 (" + "/".join(alternatives) + " 중 1명)"]
    if not missing:
        return ("완성", [], filled_alt)
    if len(missing) == 1:
        return ("한 명 부족", missing, filled_alt)
    return ("멀음", missing, filled_alt)


def recommend(owned):
    """보유 목록으로 추천 결과를 만든다.

    반환: dict(complete=[조합...], near=[(조합, 부족목록)...],
               missing_roles=[역할...], train_first=[전투원...])
    """
    owned = [n for n in owned if n in data.JOB_OF]
    complete, near = [], []
    for combo in data.COMBOS + data.GUIDE_TEAMS:
        status, missing, _alt = combo_status(combo, owned)
        if status == "완성":
            complete.append(combo)
        elif status == "한 명 부족":
            near.append((combo, missing))

    roles_have = {data.JOB_ROLE[data.JOB_OF[n]] for n in owned}
    missing_roles = [r for r in ("딜러", "탱커", "서포터") if r not in roles_have]

    # 육성 우선순위: 티어 확인된 보유 전투원을 티어 순으로. 티어 미확인은 뒤에 이름순.
    train_first = sorted(
        owned,
        key=lambda n: (data.TIER_ORDER.get(data.TIER.get(n), 9), n),
    )
    return {
        "complete": complete,
        "near": near,
        "missing_roles": missing_roles,
        "train_first": train_first,
    }


def reroll_verdict(name):
    """특별 구조 요청 5성 판정. (판정, 이유) 반환, 풀에 없으면 None."""
    return data.REROLL_VERDICT.get(name)
