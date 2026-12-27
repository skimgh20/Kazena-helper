"""쿠폰·픽업·이벤트 D-Day 계산과 일정 탭 문구.

시간대는 항상 KST(Asia/Seoul) 기준이다.
- 마감 전: "D-N" (당일이면 "오늘 마감")
- 마감 후: "마감"
- 남은 날이 3일 이하(오늘 포함)면 urgent=True → 화면에서 강조한다.
"""

import datetime

try:
    from zoneinfo import ZoneInfo

    KST = ZoneInfo("Asia/Seoul")
except Exception:  # pragma: no cover - tzdata 없는 환경
    KST = datetime.timezone(datetime.timedelta(hours=9))

URGENT_DAYS = 3


def now_kst():
    return datetime.datetime.now(KST)


def _as_kst(value):
    """datetime을 KST로. naive면 KST로 간주한다."""
    if value is None:
        return now_kst()
    if isinstance(value, datetime.datetime):
        if value.tzinfo is None:
            return value.replace(tzinfo=KST)
        return value.astimezone(KST)
    if isinstance(value, datetime.date):
        return datetime.datetime(value.year, value.month, value.day,
                                 23, 59, 59, tzinfo=KST)
    raise TypeError(f"날짜/일시가 아님: {value!r}")


def parse_point(value, end_of_day=False):
    """YYYY-MM-DD 또는 ISO 8601 일시를 KST datetime으로 바꾼다."""
    if isinstance(value, (datetime.datetime, datetime.date)):
        dt = _as_kst(value)
        if (end_of_day and isinstance(value, datetime.date)
                and not isinstance(value, datetime.datetime)):
            dt = dt.replace(hour=23, minute=59, second=59)
        return dt
    text = str(value).strip()
    if len(text) == 10 and text[4] == "-" and text[7] == "-":
        day = datetime.date.fromisoformat(text)
        if end_of_day:
            return datetime.datetime(day.year, day.month, day.day,
                                     23, 59, 59, tzinfo=KST)
        return datetime.datetime(day.year, day.month, day.day, tzinfo=KST)
    dt = datetime.datetime.fromisoformat(text)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=KST)
    return dt.astimezone(KST)


def d_day(deadline, now=None):
    """마감 일시까지 D-Day.

    반환 dict: label("D-4"|"오늘 마감"|"마감"), days, closed, today, urgent, phase
    """
    current = _as_kst(now)
    limit = parse_point(deadline, end_of_day=True)
    if current > limit:
        return {"label": "마감", "days": 0, "closed": True, "today": False,
                "urgent": False, "phase": "closed"}
    days = (limit.date() - current.date()).days
    if days <= 0:
        return {"label": "오늘 마감", "days": 0, "closed": False, "today": True,
                "urgent": True, "phase": "today"}
    return {"label": f"D-{days}", "days": days, "closed": False, "today": False,
            "urgent": days <= URGENT_DAYS, "phase": "active"}


def event_status(start=None, end=None, now=None):
    """기간 이벤트(픽업·이벤트)의 D-Day.

    - 아직 시작 전: 시작일까지 D-N, phase="upcoming"
    - 진행 중 + 마감 있음: 마감일까지 D-N/오늘 마감, phase="active"
    - 시작 지남 + 마감 없음: "종료일 미정", phase="unknown_end"
      (끝났는지 알 수 없어 "진행 중"이라고 단정하지 않는다)
    - 마감 지남: "마감", closed=True
    """
    current = _as_kst(now)
    start_dt = parse_point(start, end_of_day=False) if start else None
    end_dt = parse_point(end, end_of_day=True) if end else None
    if end_dt is not None and current > end_dt:
        return {"label": "마감", "days": 0, "closed": True, "today": False,
                "urgent": False, "phase": "closed"}
    if start_dt is not None and current < start_dt:
        days = (start_dt.date() - current.date()).days
        return {"label": f"D-{days}", "days": days, "closed": False, "today": False,
                "urgent": days <= URGENT_DAYS, "phase": "upcoming"}
    if end_dt is None:
        return {"label": "종료일 미정", "days": None, "closed": False,
                "today": False, "urgent": False, "phase": "unknown_end"}
    days = (end_dt.date() - current.date()).days
    if days <= 0:
        return {"label": "오늘 마감", "days": 0, "closed": False, "today": True,
                "urgent": True, "phase": "active"}
    return {"label": f"D-{days}", "days": days, "closed": False, "today": False,
            "urgent": days <= URGENT_DAYS, "phase": "active"}


def _badge_text(status, kind):
    """일정 한 줄에 붙일 배지 문구."""
    if status["closed"]:
        return "[마감]"
    if status["phase"] == "upcoming":
        return f"[{status['label']} 시작]"
    return f"[{status['label']}]"


def _style_for(status):
    if status["closed"]:
        return "closed"
    if status["urgent"]:
        return "urgent"
    return ""


def build_schedule_lines(game_data, now=None):
    """일정 탭에 그릴 (문장, 스타일) 목록.

    스타일: "head"(제목) / "urgent"(3일 이하 강조) / "closed"(마감) / ""(보통)
    """
    current = _as_kst(now)
    lines = [("[쿠폰]", "head")]
    for coupon in game_data.get("coupons", []):
        status = d_day(coupon["until"], current)
        badge = _badge_text(status, "coupon")
        label = coupon.get("until_label") or coupon["until"]
        text = f"· {coupon['code']} — {coupon['reward']} ({label})"
        if badge:
            text += f" {badge}"
        lines.append((text, _style_for(status)))
        lines.append((f"   등록: {coupon['how']}", ""))
        lines.append((f"   주의: {coupon['warn']}", ""))

    lines.append(("", ""))
    lines.append(("[시즌6 픽업 일정]", "head"))
    for pickup in game_data.get("pickups", []):
        status = event_status(pickup.get("start"), pickup.get("end"), current)
        badge = _badge_text(status, "pickup")
        period = pickup.get("start", "") + " ~ " + (pickup.get("end") or "종료일 미정")
        text = f"· {period}: {pickup['title']}"
        if badge:
            text = f"· {badge} {period}: {pickup['title']}"
        lines.append((text, _style_for(status)))

    events = game_data.get("events", [])
    if events:
        lines.append(("", ""))
        lines.append(("[이벤트]", "head"))
        for event in events:
            status = event_status(event.get("start"), event.get("end"), current)
            badge = _badge_text(status, "event")
            period = _format_period(event.get("start"), event.get("end"))
            text = f"· {event['title']}"
            if event.get("reward"):
                text += f" — {event['reward']}"
            if period:
                text += f" ({period})"
            if badge:
                text += f" {badge}"
            if event.get("optional"):
                text += " · 선택"
            lines.append((text, _style_for(status)))
            if event.get("how"):
                lines.append((f"   방법: {event['how']}", ""))
            if event.get("note"):
                lines.append((f"   비고: {event['note']}", ""))

    lines.append(("", ""))
    lines.append((game_data.get("data_source", ""), ""))
    return lines


def _format_period(start, end):
    def fmt(value, end_of_day):
        if not value:
            return ""
        if len(str(value)) >= 19 and "T" in str(value):
            dt = parse_point(value, end_of_day=end_of_day)
            return dt.strftime("%Y-%m-%d %H:%M")
        return str(value)

    left = fmt(start, False)
    right = fmt(end, True)
    if left and right:
        return f"{left} ~ {right}"
    if left:
        return f"{left} ~ 종료일 미정"
    if right:
        return f"~ {right}"
    return ""
