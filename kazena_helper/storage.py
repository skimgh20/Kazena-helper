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
        try:
            with open(path, "rb") as src:
                old = src.read()
            bak_tmp = path + ".bak.tmp"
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
