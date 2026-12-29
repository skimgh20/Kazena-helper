"""game_data.json 스키마·정합성 검사.

`scripts/validate_data.py`(CI)와 단위 테스트, 원격 데이터 캐시 검사에서 같이 쓴다.
통과하면 빈 목록, 문제가 있으면 사람이 읽을 수 있는 오류 문자열 목록을 돌려준다.
"""

import datetime
import hashlib
import json
import os
import re

REQUIRED_TOP = (
    "schema_version", "data_date", "card_data_date", "data_source", "card_source",
    "job_role", "combatants_by_job", "unreleased", "tier", "tier_order", "notes",
    "combos", "party_presets", "special_pool", "special_rules", "reroll_verdict",
    "coupons", "pickups", "events", "card_aliases", "cards",
    "guide_source", "guide_teams", "guide_equipment", "guide_partners",
    "guide_events", "guide_cards",
)
VERDICTS = ("정착", "정착 가능", "리세 고민")
TAGS = (None, "복제 추천", "제거 추천", "핵심")
KST = datetime.timezone(datetime.timedelta(hours=9))
# 쿠폰 ROAD2027MAP 사용 기한은 정확히 이 시각이어야 한다.
ROAD2027MAP_UNTIL = "2026-12-31T23:59:59+09:00"
_COUNT_SUFFIX_RE = re.compile(r"\s*[x×*]\s*\d+\s*$")


def _is_str(value):
    return isinstance(value, str) and bool(value.strip())


def is_iso_date(value):
    """YYYY-MM-DD 형식의 실제 달력 날짜인지."""
    if not _is_str(value) or len(value) != 10:
        return False
    try:
        datetime.date.fromisoformat(value)
    except ValueError:
        return False
    return True


def parse_iso_datetime(value):
    """시간대가 있는 ISO 8601 일시만 허용한다. 실패하면 None."""
    if not _is_str(value):
        return None
    try:
        parsed = datetime.datetime.fromisoformat(value)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        return None
    return parsed


def _check_string_list(errors, where, values, allow_empty=False):
    if not isinstance(values, list):
        errors.append(f"{where}: 목록이어야 함")
        return []
    if not allow_empty and not values:
        errors.append(f"{where}: 비어 있음")
    out = []
    seen = set()
    for item in values:
        if not _is_str(item):
            errors.append(f"{where}: 빈 문자열이거나 문자열이 아님 ({item!r})")
            continue
        if item in seen:
            errors.append(f"{where}: 중복 항목 {item!r}")
            continue
        seen.add(item)
        out.append(item)
    return out


def _parse_save_data_tags(save_data):
    """save_data 문구에서 복제/제거 추천 카드 이름을 뽑는다.

    '시작 카드 제거: A·B×2 / 복제 2회: C / 그 밖의 제거: D' 형태만 해석한다.
    반환: (복제 카드 목록, 제거 카드 목록)
    """
    copy_names, remove_names = [], []
    if not _is_str(save_data):
        return copy_names, remove_names
    for segment in save_data.split(" / "):
        if ":" not in segment:
            continue
        head, body = segment.split(":", 1)
        head = head.strip()
        if head.startswith("복제"):
            target = copy_names
        elif head.startswith("시작 카드 제거") or head.startswith("그 밖의 제거"):
            target = remove_names
        else:
            continue
        for token in body.split("·"):
            name = _COUNT_SUFFIX_RE.sub("", token).strip()
            if name:
                target.append(name)
    return copy_names, remove_names


def validate_payload(payload):
    """game_data.json 내용 검사. 오류 문자열 목록을 반환한다."""
    errors = []
    if not isinstance(payload, dict):
        return ["최상위 값이 JSON 객체가 아님"]

    for key in REQUIRED_TOP:
        if key not in payload:
            errors.append(f"필수 키 누락: {key}")
    if payload.get("schema_version") != 1:
        errors.append("schema_version 은 1 이어야 함")
    for key in ("data_date", "card_data_date"):
        if not is_iso_date(payload.get(key)):
            errors.append(f"{key}: YYYY-MM-DD 날짜가 아님 ({payload.get(key)!r})")
    for key in ("data_source", "card_source"):
        if not _is_str(payload.get(key)):
            errors.append(f"{key}: 비어 있음")

    job_role = payload.get("job_role")
    by_job = payload.get("combatants_by_job")
    roster = []
    if not isinstance(job_role, dict) or not job_role:
        errors.append("job_role: 비어 있거나 객체가 아님")
        job_role = {}
    if not isinstance(by_job, dict) or not by_job:
        errors.append("combatants_by_job: 비어 있거나 객체가 아님")
        by_job = {}
    for job, role in job_role.items():
        if not _is_str(job) or not _is_str(role):
            errors.append(f"job_role: 빈 값 ({job!r})")
    for job, names in by_job.items():
        if job not in job_role:
            errors.append(f"combatants_by_job: job_role에 없는 직업 {job!r}")
    for job in job_role:
        if job not in by_job:
            errors.append(f"combatants_by_job: 직업 {job!r} 목록 누락")
    for job, names in by_job.items():
        names = _check_string_list(errors, f"combatants_by_job[{job}]", names)
        for name in names:
            if name in roster:
                errors.append(f"전투원 중복: {name!r}")
            roster.append(name)
    roster_set = set(roster)

    _check_string_list(errors, "unreleased", payload.get("unreleased"),
                       allow_empty=True)

    tier = payload.get("tier")
    tier_order = payload.get("tier_order")
    if not isinstance(tier_order, dict) or not tier_order:
        errors.append("tier_order: 비어 있거나 객체가 아님")
        tier_order = {}
    for grade, rank in tier_order.items():
        if not _is_str(grade) or not isinstance(rank, (int, float)) or isinstance(rank, bool):
            errors.append(f"tier_order: 잘못된 항목 {grade!r}: {rank!r}")
    if not isinstance(tier, dict):
        errors.append("tier: 객체가 아님")
        tier = {}
    for name, grade in tier.items():
        if name not in roster_set:
            errors.append(f"tier: 로스터에 없는 전투원 {name!r}")
        if grade not in tier_order:
            errors.append(f"tier: tier_order에 없는 등급 {name!r}={grade!r}")

    notes = payload.get("notes")
    if not isinstance(notes, dict):
        errors.append("notes: 객체가 아님")
        notes = {}
    for name, note in notes.items():
        if name not in roster_set:
            errors.append(f"notes: 로스터에 없는 전투원 {name!r}")
        if not _is_str(note):
            errors.append(f"notes[{name}]: 빈 메모")

    combos = payload.get("combos")
    combo_names = set()
    if not isinstance(combos, list) or not combos:
        errors.append("combos: 비어 있거나 목록이 아님")
        combos = []
    for idx, combo in enumerate(combos):
        where = f"combos[{idx}]"
        if not isinstance(combo, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        name = combo.get("name")
        if not _is_str(name):
            errors.append(f"{where}: name 비어 있음")
        elif name in combo_names:
            errors.append(f"{where}: 조합 이름 중복 {name!r}")
        else:
            combo_names.add(name)
        members = _check_string_list(errors, f"{where}.members", combo.get("members"))
        # alternatives/note가 없으면 화면·로직이 KeyError로 죽을 수 있어
        # 누락 자체를 거부한다(빈 목록·빈 문자열은 허용).
        if "alternatives" not in combo:
            errors.append(f"{where}.alternatives: 키 누락")
        alts = _check_string_list(errors, f"{where}.alternatives",
                                  combo.get("alternatives"), allow_empty=True)
        for member in members + alts:
            if member not in roster_set:
                errors.append(f"{where}: 로스터에 없는 전투원 {member!r}")
        if set(members) & set(alts):
            errors.append(f"{where}: members와 alternatives가 겹침")
        if "note" not in combo:
            errors.append(f"{where}.note: 키 누락")
        elif not isinstance(combo.get("note"), str):
            errors.append(f"{where}.note: 문자열이 아님")

    presets = payload.get("party_presets")
    if not isinstance(presets, list):
        errors.append("party_presets: 목록이 아님")
        presets = []
    preset_names = set()
    for idx, preset in enumerate(presets):
        where = f"party_presets[{idx}]"
        if not isinstance(preset, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        name = preset.get("name")
        if not _is_str(name):
            errors.append(f"{where}: name 비어 있음")
        elif name in preset_names:
            errors.append(f"{where}: 프리셋 이름 중복 {name!r}")
        else:
            preset_names.add(name)
        members = _check_string_list(errors, f"{where}.members", preset.get("members"))
        for member in members:
            if member not in roster_set:
                errors.append(f"{where}: 로스터에 없는 전투원 {member!r}")

    verdict = payload.get("reroll_verdict")
    if not isinstance(verdict, dict):
        errors.append("reroll_verdict: 객체가 아님")
        verdict = {}
    for name, value in verdict.items():
        if name not in roster_set:
            errors.append(f"reroll_verdict: 로스터에 없는 전투원 {name!r}")
        if (not isinstance(value, (list, tuple)) or len(value) != 2
                or not all(_is_str(part) for part in value)):
            errors.append(f"reroll_verdict[{name}]: [판정, 이유] 두 문자열이어야 함")
        elif value[0] not in VERDICTS:
            errors.append(f"reroll_verdict[{name}]: 알 수 없는 판정 {value[0]!r}")

    pool = _check_string_list(errors, "special_pool", payload.get("special_pool"))
    for name in pool:
        if name not in roster_set:
            errors.append(f"special_pool: 로스터에 없는 전투원 {name!r}")
        if name not in verdict:
            errors.append(f"special_pool: 리세 판정이 없는 전투원 {name!r}")
    _check_string_list(errors, "special_rules", payload.get("special_rules"))

    cards = payload.get("cards")
    if not isinstance(cards, dict):
        errors.append("cards: 객체가 아님")
        cards = {}
    combatant_cards = cards.get("combatant_cards")
    if not isinstance(combatant_cards, dict) or not combatant_cards:
        errors.append("cards.combatant_cards: 비어 있거나 객체가 아님")
        combatant_cards = {}
    card_owners = {}
    for name, info in combatant_cards.items():
        where = f"cards.combatant_cards[{name}]"
        if name not in roster_set:
            errors.append(f"{where}: 로스터에 없는 전투원")
            continue
        if not isinstance(info, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        card_list = _check_string_list(errors, f"{where}.cards", info.get("cards"))
        for card_name in card_list:
            card_owners.setdefault(card_name, []).append(name)
        for key in ("play", "best", "save_data"):
            value = info.get(key)
            if value is not None and not _is_str(value):
                errors.append(f"{where}.{key}: null이거나 비지 않은 문자열이어야 함")
        source = info.get("source")
        if not _is_str(source) or not source.startswith(
                ("https://kazena.co.kr/", "https://loadczn.pages.dev/")):
            errors.append(f"{where}.source: 허용된 출처 주소가 아님 ({source!r})")
        if not is_iso_date(info.get("updated")):
            errors.append(f"{where}.updated: YYYY-MM-DD 날짜가 아님 ({info.get('updated')!r})")
        for key in ("element", "rarity", "job", "slug"):
            if key in info and not _is_str(info.get(key)):
                errors.append(f"{where}.{key}: 빈 문자열")
        if "job" in info and info.get("job") not in job_role:
            errors.append(f"{where}.job: 알 수 없는 직업 {info.get('job')!r}")
        elif "job" in info:
            expected = [job for job, names in by_job.items() if name in names]
            if expected and info.get("job") not in expected:
                errors.append(
                    f"{where}.job: 로스터 직업 {expected[0]!r}과 다름 ({info.get('job')!r})"
                )
        if "element" in info and not _is_str(info.get("element")):
            errors.append(f"{where}.element: 빈 문자열")
        if "rarity" in info and info.get("rarity") not in ("3★", "4★", "5★"):
            errors.append(f"{where}.rarity: 알 수 없는 등급 {info.get('rarity')!r}")

    copy_cards = _check_string_list(errors, "cards.copy_cards",
                                    cards.get("copy_cards"), allow_empty=True)
    remove_cards = _check_string_list(errors, "cards.remove_cards",
                                      cards.get("remove_cards"), allow_empty=True)
    for card_name in copy_cards:
        if card_name not in card_owners:
            errors.append(f"cards.copy_cards: 어떤 전투원 카드 목록에도 없는 카드 {card_name!r}")
    for card_name in remove_cards:
        if card_name not in card_owners:
            errors.append(f"cards.remove_cards: 어떤 전투원 카드 목록에도 없는 카드 {card_name!r}")
    both = sorted(set(copy_cards) & set(remove_cards))
    if both:
        errors.append(f"복제·제거 추천에 동시에 있는 카드: {', '.join(both)}")

    # save_data 문구에 적힌 복제/제거 카드가 실제 카드 목록·태그와 맞는지.
    copy_set, remove_set = set(copy_cards), set(remove_cards)
    for name, info in combatant_cards.items():
        if not isinstance(info, dict):
            continue
        owned = set(info.get("cards") or [])
        mentioned_copy, mentioned_remove = _parse_save_data_tags(info.get("save_data"))
        for card_name in mentioned_copy:
            if card_name not in owned:
                errors.append(
                    f"cards.combatant_cards[{name}].save_data: 복제 카드 {card_name!r}가 카드 목록에 없음"
                )
            elif card_name not in copy_set:
                errors.append(
                    f"cards.combatant_cards[{name}].save_data: 복제 추천 {card_name!r}가 copy_cards에 없음"
                )
        for card_name in mentioned_remove:
            if card_name not in owned:
                errors.append(
                    f"cards.combatant_cards[{name}].save_data: 제거 카드 {card_name!r}가 카드 목록에 없음"
                )
            elif card_name not in remove_set:
                errors.append(
                    f"cards.combatant_cards[{name}].save_data: 제거 추천 {card_name!r}가 remove_cards에 없음"
                )

    aliases = payload.get("card_aliases")
    if not isinstance(aliases, dict):
        errors.append("card_aliases: 객체가 아님")
        aliases = {}
    for alias, canonical in aliases.items():
        if not _is_str(alias) or not _is_str(canonical):
            errors.append(f"card_aliases: 빈 값 ({alias!r})")
        elif canonical not in card_owners:
            errors.append(f"card_aliases[{alias!r}]: 정식 카드 {canonical!r}가 카드 목록에 없음")
        elif alias == canonical:
            errors.append(f"card_aliases[{alias!r}]: 자기 자신을 가리킴")

    coupons = payload.get("coupons")
    if not isinstance(coupons, list):
        errors.append("coupons: 목록이 아님")
        coupons = []
    coupon_codes = set()
    for idx, coupon in enumerate(coupons):
        where = f"coupons[{idx}]"
        if not isinstance(coupon, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        code = coupon.get("code")
        if not _is_str(code):
            errors.append(f"{where}: code 비어 있음")
        elif code in coupon_codes:
            errors.append(f"{where}: 쿠폰 코드 중복 {code!r}")
        else:
            coupon_codes.add(code)
        for key in ("reward", "until_label", "how", "warn"):
            if not _is_str(coupon.get(key)):
                errors.append(f"{where}.{key}: 비어 있음")
        until = parse_iso_datetime(coupon.get("until"))
        if until is None:
            errors.append(f"{where}.until: 시간대가 있는 ISO 8601 일시가 아님 ({coupon.get('until')!r})")
        if code == "ROAD2027MAP" and coupon.get("until") != ROAD2027MAP_UNTIL:
            errors.append(
                f"{where}.until: ROAD2027MAP 기한은 {ROAD2027MAP_UNTIL} 이어야 함"
            )
        if "until_date" in coupon and not is_iso_date(coupon.get("until_date")):
            errors.append(f"{where}.until_date: YYYY-MM-DD 날짜가 아님")

    pickups = payload.get("pickups")
    if not isinstance(pickups, list):
        errors.append("pickups: 목록이 아님")
        pickups = []
    pickup_ids = set()
    for idx, pickup in enumerate(pickups):
        where = f"pickups[{idx}]"
        if not isinstance(pickup, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        pid = pickup.get("id")
        if not _is_str(pid):
            errors.append(f"{where}: id 비어 있음")
        elif pid in pickup_ids:
            errors.append(f"{where}: id 중복 {pid!r}")
        else:
            pickup_ids.add(pid)
        if not _is_str(pickup.get("title")):
            errors.append(f"{where}.title: 비어 있음")
        start, end = pickup.get("start"), pickup.get("end")
        if not is_iso_date(start):
            errors.append(f"{where}.start: YYYY-MM-DD 날짜가 아님 ({start!r})")
        if end is not None:
            if not is_iso_date(end):
                errors.append(f"{where}.end: YYYY-MM-DD 날짜나 null이어야 함 ({end!r})")
            elif is_iso_date(start) and end < start:
                errors.append(f"{where}: end가 start보다 앞섬 ({start} ~ {end})")

    events = payload.get("events")
    if not isinstance(events, list):
        errors.append("events: 목록이 아님")
        events = []
    event_ids = set()
    for idx, event in enumerate(events):
        where = f"events[{idx}]"
        if not isinstance(event, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        eid = event.get("id")
        if not _is_str(eid):
            errors.append(f"{where}: id 비어 있음")
        elif eid in event_ids:
            errors.append(f"{where}: id 중복 {eid!r}")
        else:
            event_ids.add(eid)
        if not _is_str(event.get("title")):
            errors.append(f"{where}.title: 비어 있음")
        start = parse_iso_datetime(event.get("start"))
        end_raw = event.get("end")
        end = parse_iso_datetime(end_raw) if end_raw is not None else None
        if start is None:
            errors.append(f"{where}.start: 시간대가 있는 ISO 8601 일시가 아님 ({event.get('start')!r})")
        if end_raw is not None and end is None:
            errors.append(f"{where}.end: 시간대가 있는 ISO 8601 일시가 아님 ({end_raw!r})")
        if start is not None and end is not None and end < start:
            errors.append(f"{where}: end가 start보다 앞섬")
        if "optional" in event and not isinstance(event["optional"], bool):
            errors.append(f"{where}.optional: true/false 여야 함")

    _validate_guide_data(errors, payload, roster_set, by_job)

    return errors


def _validate_guide_data(errors, payload, roster_set, by_job):
    """CZN 길잡이(loadczn.pages.dev) 데이터 검사 (v0.5.0)."""
    source = payload.get("guide_source")
    if not isinstance(source, dict):
        errors.append("guide_source: 객체가 아님")
    else:
        for key in ("site", "url", "retrieved", "note"):
            if not _is_str(source.get(key)):
                errors.append(f"guide_source.{key}: 비어 있음")
        if not is_iso_date(source.get("retrieved")):
            errors.append("guide_source.retrieved: YYYY-MM-DD 날짜가 아님")

    teams = payload.get("guide_teams")
    if not isinstance(teams, list) or not teams:
        errors.append("guide_teams: 비어 있거나 목록이 아님")
    else:
        for idx, team in enumerate(teams):
            where = f"guide_teams[{idx}]"
            if not isinstance(team, dict):
                errors.append(f"{where}: 객체가 아님")
                continue
            if not _is_str(team.get("name")):
                errors.append(f"{where}.name: 비어 있음")
            members = team.get("members")
            if not isinstance(members, list) or not members:
                errors.append(f"{where}.members: 비어 있거나 목록이 아님")
            else:
                for member in members:
                    if not _is_str(member) or member not in roster_set:
                        errors.append(f"{where}.members: 로스터에 없는 전투원 {member!r}")
            alts = team.get("alternatives")
            if alts is not None and not isinstance(alts, list):
                errors.append(f"{where}.alternatives: 목록이 아님")

    equipment = payload.get("guide_equipment")
    if not isinstance(equipment, dict) or not equipment:
        errors.append("guide_equipment: 비어 있거나 객체가 아님")
        equipment = {}
    for gname, info in equipment.items():
        where = f"guide_equipment[{gname}]"
        if not _is_str(gname):
            errors.append(f"{where}: 장비 이름이 비어 있음")
        if not isinstance(info, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        for key in ("slot", "rarity", "effect"):
            if not _is_str(info.get(key)):
                errors.append(f"{where}.{key}: 비어 있음")
        if info.get("rarity") not in ("신화", "전설", "희귀", "일반"):
            errors.append(f"{where}.rarity: 알 수 없는 등급 {info.get('rarity')!r}")
        if info.get("slot") not in ("무기", "방어구", "장신구"):
            errors.append(f"{where}.slot: 알 수 없는 부위 {info.get('slot')!r}")
        if not isinstance(info.get("how"), str):
            errors.append(f"{where}.how: 문자열이 아님")

    aliases = payload.get("guide_gear_aliases", {})
    if not isinstance(aliases, dict):
        errors.append("guide_gear_aliases: 객체가 아님")
    else:
        for alias, target in aliases.items():
            if not _is_str(alias) or not _is_str(target):
                errors.append(f"guide_gear_aliases: 빈 값 ({alias!r})")
            elif target not in equipment:
                errors.append(f"guide_gear_aliases[{alias!r}]: 실제 장비 {target!r}가 없음")

    partners = payload.get("guide_partners")
    if not isinstance(partners, dict) or not partners:
        errors.append("guide_partners: 비어 있거나 객체가 아님")
    else:
        for pname, info in partners.items():
            where = f"guide_partners[{pname}]"
            if not isinstance(info, dict):
                errors.append(f"{where}: 객체가 아님")
                continue
            if not _is_str(info.get("cls")):
                errors.append(f"{where}.cls: 비어 있음")
            if not isinstance(info.get("rarity"), int) or isinstance(info.get("rarity"), bool):
                errors.append(f"{where}.rarity: 정수가 아님")

    # 전투원별 추천 장비(guide.gear)의 장비 이름이 실제 장비 DB에 있어야 한다.
    combatant_cards = (payload.get("cards") or {}).get("combatant_cards") or {}
    if isinstance(combatant_cards, dict):
        for name, info in combatant_cards.items():
            if not isinstance(info, dict):
                continue
            guide = info.get("guide")
            if not isinstance(guide, dict):
                continue
            gear = guide.get("gear")
            if gear is None:
                continue
            if not isinstance(gear, dict):
                errors.append(f"cards.combatant_cards[{name}].guide.gear: 객체가 아님")
                continue
            for slot, items in gear.items():
                if not isinstance(items, list):
                    errors.append(f"cards.combatant_cards[{name}].guide.gear[{slot}]: 목록이 아님")
                    continue
                for item in items:
                    if not _is_str(item):
                        errors.append(f"cards.combatant_cards[{name}].guide.gear[{slot}]: 빈 값")
                    elif item not in equipment and item not in aliases:
                        errors.append(
                            f"cards.combatant_cards[{name}].guide.gear[{slot}]: "
                            f"장비 DB에 없는 이름 {item!r}"
                        )
            partner_aliases = payload.get("guide_partner_aliases", {}) or {}
            for p in guide.get("partners") or []:
                resolved_partner = partner_aliases.get(p, p) if isinstance(p, str) else p
                if not _is_str(p) or resolved_partner not in partners:
                    errors.append(
                        f"cards.combatant_cards[{name}].guide.partners: 파트너 DB에 없는 이름 {p!r}"
                    )

    guide_events = payload.get("guide_events")
    if not isinstance(guide_events, list) or not guide_events:
        errors.append("guide_events: 비어 있거나 목록이 아님")
        guide_events = []
    seen_events = set()
    for idx, event in enumerate(guide_events):
        where = f"guide_events[{idx}]"
        if not isinstance(event, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        area, ename = event.get("area"), event.get("name")
        if not _is_str(area):
            errors.append(f"{where}.area: 비어 있음")
        if not _is_str(ename):
            errors.append(f"{where}.name: 비어 있음")
        if _is_str(area) and _is_str(ename):
            key = (area, ename)
            if key in seen_events:
                errors.append(f"{where}: 이벤트 중복 {area} / {ename}")
            seen_events.add(key)
        steps = event.get("steps")
        if not isinstance(steps, list) or not steps:
            errors.append(f"{where}.steps: 비어 있거나 목록이 아님")
            continue
        for sidx, step in enumerate(steps):
            swhere = f"{where}.steps[{sidx}]"
            if not isinstance(step, dict):
                errors.append(f"{swhere}: 객체가 아님")
                continue
            if not isinstance(step.get("stage"), str):
                errors.append(f"{swhere}.stage: 문자열이 아님")
            if not isinstance(step.get("choice"), str):
                errors.append(f"{swhere}.choice: 문자열이 아님")
            item = step.get("item")
            if not _is_str(item):
                errors.append(f"{swhere}.item: 비어 있음")
            elif item not in equipment:
                errors.append(f"{swhere}.item: 장비 DB에 없는 이름 {item!r}")
            else:
                info = equipment[item]
                for field in ("rarity", "slot", "effect"):
                    if step.get(field) != info.get(field):
                        errors.append(
                            f"{swhere}.{field}: 장비 DB의 값과 다름 ({item})"
                        )

    guide_cards = payload.get("guide_cards")
    if not isinstance(guide_cards, dict) or not guide_cards:
        errors.append("guide_cards: 비어 있거나 객체가 아님")
        guide_cards = {}
    for cname, box in guide_cards.items():
        where = f"guide_cards[{cname}]"
        if cname not in roster_set:
            errors.append(f"{where}: 로스터에 없는 전투원")
            continue
        if not isinstance(box, dict):
            errors.append(f"{where}: 객체가 아님")
            continue
        cards_list = box.get("cards")
        if not isinstance(cards_list, list) or not cards_list:
            errors.append(f"{where}.cards: 비어 있거나 목록이 아님")
            continue
        seen_titles = set()
        for cidx, card in enumerate(cards_list):
            cwhere = f"{where}.cards[{cidx}]"
            if not isinstance(card, dict):
                errors.append(f"{cwhere}: 객체가 아님")
                continue
            title = card.get("name")
            if not _is_str(title):
                errors.append(f"{cwhere}.name: 비어 있음")
            elif title in seen_titles:
                errors.append(f"{cwhere}: 카드 이름 중복 {title!r}")
            else:
                seen_titles.add(title)
            for key in ("cost", "type", "effect"):
                if not _is_str(card.get(key)):
                    errors.append(f"{cwhere}.{key}: 비어 있음")
            tags = card.get("tags")
            if not isinstance(tags, list) or any(not isinstance(t, str) for t in tags):
                errors.append(f"{cwhere}.tags: 문자열 목록이 아님")
            for key in ("start", "mythic", "gen"):
                if key in card and not isinstance(card[key], bool):
                    errors.append(f"{cwhere}.{key}: true/false 여야 함")
            eps = card.get("epiphanies")
            if eps is None:
                continue
            if not isinstance(eps, list):
                errors.append(f"{cwhere}.epiphanies: 목록이 아님")
                continue
            numbers = []
            for eidx, ep in enumerate(eps):
                ewhere = f"{cwhere}.epiphanies[{eidx}]"
                if not isinstance(ep, dict):
                    errors.append(f"{ewhere}: 객체가 아님")
                    continue
                n = ep.get("n")
                if not isinstance(n, int) or isinstance(n, bool) or not (1 <= n <= 5):
                    errors.append(f"{ewhere}.n: 1~5 정수가 아님 ({n!r})")
                else:
                    numbers.append(n)
                for key in ("cost", "type", "effect"):
                    if not _is_str(ep.get(key)):
                        errors.append(f"{ewhere}.{key}: 비어 있음")
                etags = ep.get("tags")
                if not isinstance(etags, list) or any(not isinstance(t, str) for t in etags):
                    errors.append(f"{ewhere}.tags: 문자열 목록이 아님")
            if len(eps) != 5 or sorted(numbers) != [1, 2, 3, 4, 5]:
                errors.append(
                    f"{cwhere}.epiphanies: 번뜩임 1~5 다섯 개여야 함 (지금 {sorted(numbers)})"
                )


def file_bytes_lf(path):
    """파일 내용을 LF 줄바꿈으로 맞춘 바이트.

    윈도우 체크아웃(core.autocrlf)에서 CRLF로 바뀌어도 매니페스트 해시·크기가
    같도록 줄바꿈을 통일해서 읽는다. (.gitattributes로 eol=lf도 지정한다)
    """
    with open(path, "rb") as f:
        return f.read().replace(b"\r\n", b"\n")


def file_sha256(path):
    return hashlib.sha256(file_bytes_lf(path)).hexdigest()


def validate_manifest(data_path, manifest_path):
    """sync_manifest.json 이 실제 game_data.json 파일과 맞는지 확인한다."""
    errors = []
    try:
        with open(manifest_path, encoding="utf-8") as f:
            manifest = json.load(f)
    except (OSError, ValueError) as exc:
        return [f"sync_manifest.json을 읽지 못함: {exc}"]
    if not isinstance(manifest, dict):
        return ["sync_manifest.json 최상위 값이 객체가 아님"]
    if manifest.get("schema_version") != 1:
        errors.append("sync_manifest.json: schema_version 은 1 이어야 함")
    if manifest.get("file") != os.path.basename(data_path):
        errors.append("sync_manifest.json: file 이 game_data.json 이 아님")
    try:
        actual_size = len(file_bytes_lf(data_path))
        actual_sha = file_sha256(data_path)
    except OSError as exc:
        return [f"game_data.json을 읽지 못함: {exc}"]
    if manifest.get("size") != actual_size:
        errors.append(
            f"sync_manifest.json: size 불일치 (manifest {manifest.get('size')} != 실제 {actual_size})"
        )
    if manifest.get("sha256") != actual_sha:
        errors.append("sync_manifest.json: sha256 불일치")
    return errors


def validate_file(path, manifest_path=None, bundle_path=None):
    """JSON 파일을 읽어 검사한다. 매니페스트·임베드 번들도 있으면 함께 검사한다."""
    errors = []
    try:
        with open(path, encoding="utf-8") as f:
            payload = json.load(f)
    except (OSError, ValueError) as exc:
        return [f"{path}: JSON을 읽지 못함: {exc}"]
    errors.extend(validate_payload(payload))
    if manifest_path:
        errors.extend(validate_manifest(path, manifest_path))
    if bundle_path:
        errors.extend(validate_bundle(path, bundle_path))
    return errors


BUNDLE_TEMPLATE_HEAD = '''"""게임 데이터 임베드 사본 (자동 생성 파일).

원본: kazena_helper/data/game_data.json
PyInstaller에 JSON 파일이 빠졌을 때의 폴백이다. game_data.json을 고치면
`python scripts/validate_data.py --update-manifest`로 매니페스트와 함께 갱신한다.
"""

GAME_DATA_JSON = r\'\'\'
'''


def write_bundle(data_path, bundle_path):
    """game_data.json 내용을 data_bundle.py로 복사한다."""
    with open(data_path, encoding="utf-8") as f:
        text = f.read()
    if "'''" in text:
        raise ValueError("game_data.json에 ''' 가 들어 있어 번들 파일로 못 씀")
    with open(bundle_path, "w", encoding="utf-8") as f:
        f.write(BUNDLE_TEMPLATE_HEAD)
        f.write(text)
        f.write("\n'''\n")
    return bundle_path


def validate_bundle(data_path, bundle_path):
    """data_bundle.py가 game_data.json과 같은 내용인지 확인한다."""
    import importlib.util

    if not os.path.isfile(bundle_path):
        return [f"데이터 번들 파일이 없음: {bundle_path}"]
    try:
        spec = importlib.util.spec_from_file_location("_kazena_bundle_check", bundle_path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        bundled = json.loads(module.GAME_DATA_JSON)
    except Exception as exc:
        return [f"데이터 번들 파일을 읽지 못함: {exc}"]
    try:
        with open(data_path, encoding="utf-8") as f:
            payload = json.load(f)
    except (OSError, ValueError) as exc:
        return [f"{data_path}: JSON을 읽지 못함: {exc}"]
    if bundled != payload:
        return ["data_bundle.py가 game_data.json과 내용이 다름 (--update-manifest 필요)"]
    return []
