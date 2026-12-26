"""카제나 헬퍼 데이터 — kazena_helper/data/game_data.json에서 불러온다.

기준일: 2026-12-27 웹 확인.
- 전투원 목록: 나무위키 전투원 템플릿 직업별 분류 + 에테아(2026-12-23 출시).
- 티어: 2026-12 국내 갤러리 공략 종합(사용자 평가, 공식 아님).
- 특별 구조 요청 풀/규칙: 게임조선 리세마라 정리, Prydwen 가챠 가이드.
- 픽업 일정: 스마일게이트 시즌6 발표(2026-12-19 로드맵 쇼케이스).
확인 안 된 것(4성/5성 구분 전체, 달리아·에테아 티어)은 표시하지 않거나
"평가 대기"로 적는다. 추측으로 채우지 않는다.

데이터는 JSON 한 파일(game_data.json)에 모여 있고, 원격 데이터를 켠 경우에만
검증을 통과한 캐시 파일이 번들 데이터보다 새로우면 그쪽을 쓴다.
"""

import json
import os
import sys

from . import data_bundle

DATA_FILENAME = "game_data.json"
DATA_SUBDIR = "data"


def resolve_data_path():
    """번들(또는 PyInstaller _MEIPASS) 안의 game_data.json 경로."""
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        frozen_path = os.path.join(
            sys._MEIPASS, "kazena_helper", DATA_SUBDIR, DATA_FILENAME
        )
        if os.path.isfile(frozen_path):
            return frozen_path
    return os.path.join(os.path.dirname(os.path.abspath(__file__)),
                        DATA_SUBDIR, DATA_FILENAME)


BUNDLED_DATA_PATH = os.path.join(
    os.path.dirname(os.path.abspath(__file__)), DATA_SUBDIR, DATA_FILENAME
)


def load_payload(path=None):
    """JSON 파일을 읽어 dict로 돌려준다.

    기본 경로의 JSON 파일이 없으면(예: PyInstaller에 --add-data가 빠진 경우)
    data_bundle.py에 들어 있는 같은 내용으로 폴백한다.
    """
    target = path or resolve_data_path()
    try:
        with open(target, encoding="utf-8") as f:
            payload = json.load(f)
    except FileNotFoundError:
        if path is not None:
            raise
        payload = json.loads(data_bundle.GAME_DATA_JSON)
    if not isinstance(payload, dict):
        raise ValueError("game_data.json 최상위 값이 객체가 아니야.")
    return payload


def load_game_data(cache_path=None):
    """번들 데이터를 읽고, 검증된 원격 캐시가 더 새로우면 그것을 쓴다."""
    bundled = load_payload()
    cached = None
    try:
        from . import remote_data
        cached = remote_data.read_cached(cache_path)
    except Exception:
        cached = None
    if cached and cached.get("schema_version") == bundled.get("schema_version"):
        if str(cached.get("data_date", "")) >= str(bundled.get("data_date", "")):
            return cached
    return bundled


GAME_DATA = load_game_data()

# ---------- 기본 정보 ----------
DATA_DATE = GAME_DATA["data_date"]
DATA_SOURCE = GAME_DATA["data_source"]
CARD_DATA_DATE = GAME_DATA["card_data_date"]
CARD_SOURCE = GAME_DATA["card_source"]

# ---------- 전투원 ----------
# 직업 -> 역할군. 뱅가드=탱커, 컨트롤러=서포터, 나머지=딜러.
JOB_ROLE = dict(GAME_DATA["job_role"])

# 직업별 전투원 (나무위키 템플릿 기준 + 에테아)
COMBATANTS_BY_JOB = {
    job: list(names) for job, names in GAME_DATA["combatants_by_job"].items()
}

ALL_COMBATANTS = [name for names in COMBATANTS_BY_JOB.values() for name in names]
JOB_OF = {name: job for job, names in COMBATANTS_BY_JOB.items() for name in names}

# 미출시 (시즌6 예정) — 보유 목록에는 넣지 않는다.
UNRELEASED = list(GAME_DATA["unreleased"])

# 티어 (2026-12 갤러리 종합). 여기 없는 전투원은 티어 미표시(미확인).
TIER = dict(GAME_DATA["tier"])
TIER_ORDER = dict(GAME_DATA["tier_order"])

# 전투원 메모 (확인된 것만)
NOTES = dict(GAME_DATA["notes"])

# 조합: members는 고정 멤버, alternatives는 마지막 한 자리 후보.
# alternatives가 비어 있으면 members 전원이 있어야 완성.
COMBOS = [dict(combo) for combo in GAME_DATA["combos"]]

# 일반적인 인기 파티 프리셋 (체크리스트 즐겨찾기 채우기 예시)
PARTY_PRESETS = [
    {"name": preset["name"], "members": list(preset["members"])}
    for preset in GAME_DATA["party_presets"]
]

# 특별 구조 요청 (초보자 전용) 5성 풀 10명
SPECIAL_POOL = list(GAME_DATA["special_pool"])

SPECIAL_RULES = list(GAME_DATA["special_rules"])

# 리세 판정: (판정, 이유). 판정은 정착 / 정착 가능 / 리세 고민 중 하나.
REROLL_VERDICT = {
    name: (value[0], value[1]) for name, value in GAME_DATA["reroll_verdict"].items()
}

# ---------- 쿠폰·일정 ----------
# 쿠폰: {"code", "reward", "until"(ISO 8601), "until_label", "how", "warn"}
COUPONS = [dict(coupon) for coupon in GAME_DATA["coupons"]]

# 픽업 일정: {"id", "title", "start"(YYYY-MM-DD), "end"(YYYY-MM-DD 또는 null)}
PICKUPS = [dict(pickup) for pickup in GAME_DATA["pickups"]]

# 이벤트(선택): {"id", "title", "reward", "how", "start", "end", "note", "optional"}
EVENTS = [dict(event) for event in GAME_DATA["events"]]

# 구 표기 호환: (기간 문자열, 내용) 튜플 목록
SCHEDULE = [
    (pickup["start"] + " ~ " + (pickup["end"] or ""), pickup["title"])
    for pickup in PICKUPS
]
