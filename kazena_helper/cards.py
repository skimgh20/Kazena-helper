"""전투원 카드·번뜩임·세이브 데이터 추천 데이터.

원본: kazena.co.kr 캐릭터 공략 페이지 본문 (2026-12-27 확인, 리세 풀 10명 +
주요 전투원 6명 + 사용 중인 활성 전투원 8명 = 24명). 여기 없는 전투원은
카드 데이터 미확인이다.
- 카드 목록은 kazena.co.kr 캐릭터 페이지의 번뜩임 '베이스' 카드와
  카노위키·나무위키 카드 목록에서 확인한 이름이다. 전체 카드 전수는 미확인.
- 슬롯별 번뜩임 BEST는 kazena.co.kr 원본 페이지에서 확인한다. 앱에는 본문으로
  확인된 카드·세이브 데이터 추천만 싣는다. (힐데·아라벨라는 본문 선택 가이드가
  있어 그 범위만 적었다.)
- 태그(복제 추천/제거 추천)는 세이브 데이터 추천에서 확인된 것만 붙인다.
- 데이터 원본은 kazena_helper/data/game_data.json 이다.
"""

from . import data as _data

_GAME = _data.GAME_DATA
_CARD_DATA = _GAME["cards"]

CARD_DATA_DATE = _GAME["card_data_date"]
CARD_SOURCE = _GAME["card_source"]

# 전투원 -> 확인된 카드 정보
COMBATANT_CARDS = _CARD_DATA["combatant_cards"]

# 세이브 데이터 추천에서 확인된 복제/제거 카드
_COPY_CARDS = list(_CARD_DATA["copy_cards"])
_REMOVE_CARDS = list(_CARD_DATA["remove_cards"])
COPY_CARDS = list(_COPY_CARDS)
REMOVE_CARDS = list(_REMOVE_CARDS)

# 구 표기 호환: 인식 텍스트에 옛 이름이 떠도 정식 이름으로 판정한다.
CARD_ALIASES = dict(_GAME["card_aliases"])

# 카드 이름 -> 추천 태그. 태그는 세이브 데이터 추천에서 확인된 것만 붙인다.
# tag: "복제 추천" | "제거 추천" | "핵심" | None(미확인)
CARD_INFO = {}


def _build_card_info():
    for owner, info in COMBATANT_CARDS.items():
        for card_name in info["cards"]:
            CARD_INFO.setdefault(card_name, {"owner": owner, "tag": None, "note": ""})
    for name in _COPY_CARDS:
        if name in CARD_INFO:
            CARD_INFO[name].update(
                {"tag": "복제 추천", "note": "세이브 데이터에서 복제 추천으로 확인됨"}
            )
    for name in _REMOVE_CARDS:
        if name in CARD_INFO:
            CARD_INFO[name].update(
                {"tag": "제거 추천", "note": "세이브 데이터에서 제거 추천으로 확인됨"}
            )


_build_card_info()
