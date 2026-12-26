"""설정·보유 목록 저장. 임시 파일에 쓴 뒤 교체하고 백업을 남긴다.

저장 중 프로그램이 죽어도 기존 파일이 깨지지 않고,
본 파일이 깨져 있으면 백업에서 복구한다. (PoE2-Helper v1.7.22 방식)
"""

import json
import os


def save_json(path, obj):
    """원자적 저장 + .bak 백업. 성공하면 True."""
    tmp = path + ".tmp"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(obj, f, ensure_ascii=False, indent=1)
            f.flush()
            os.fsync(f.fileno())
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    if os.path.exists(path):
        bak_tmp = path + ".bak.tmp"
        try:
            with open(path, "rb") as src:
                old = src.read()
            with open(bak_tmp, "wb") as dst:
                dst.write(old)
                dst.flush()
                os.fsync(dst.fileno())
            os.replace(bak_tmp, path + ".bak")
        except OSError:
            try:
                os.unlink(bak_tmp)
            except OSError:
                pass
    try:
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    return True


def load_json(path, default):
    """본 파일 -> 백업 -> 기본값 순으로 읽는다."""
    for candidate in (path, path + ".bak"):
        try:
            with open(candidate, encoding="utf-8") as f:
                value = json.load(f)
            if isinstance(value, dict):
                return value
        except (OSError, ValueError):
            continue
    return dict(default)


def default_checklist():
    """카오스 체크리스트/즐겨찾기 기본값 (비어 있음)."""
    return {"favorite_combatants": [], "target_cards": []}


def normalize_checklist(raw, valid_combatants=None, valid_cards=None):
    """저장된 체크리스트를 정리한다. 모르는 이름·중복·빈 값은 버린다.

    valid_combatants/valid_cards를 주면 그 목록에 있는 이름만 남긴다.
    """
    result = default_checklist()
    if not isinstance(raw, dict):
        return result

    def clean(values, valid):
        out = []
        seen = set()
        if not isinstance(values, (list, tuple, set)):
            return out
        for value in values:
            if not isinstance(value, str):
                continue
            name = value.strip()
            if not name or name in seen:
                continue
            if valid is not None and name not in valid:
                continue
            seen.add(name)
            out.append(name)
        return out

    result["favorite_combatants"] = clean(
        raw.get("favorite_combatants"), valid_combatants
    )
    result["target_cards"] = clean(raw.get("target_cards"), valid_cards)
    return result
