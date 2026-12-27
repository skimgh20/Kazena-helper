"""원격 game_data.json 동기화 (선택 기능).

- 기본은 꺼져 있다. 사용자가 설정에서 켰을 때만 시작 시 백그라운드로 확인하고,
  캐시도 켜져 있을 때만 적용한다. 꺼져 있으면 캐시 파일이 있어도 번들을 쓴다.
- sync_manifest.json(파일 크기·SHA-256)을 먼저 받고, game_data.json을 받아
  크기와 SHA-256을 검증한 뒤 스키마 검사를 통과한 경우에만 로컬 캐시에
  원자적으로 저장한다. 저장할 때 해시·크기·기준일을 메타 파일
  (``<캐시>.meta.json``)에 함께 남기고, 다음 실행에서 캐시를 읽을 때
  해시를 다시 검증한다. 메타가 없거나 어긋난 캐시는 무시한다.
- 미래 날짜(data_date/card_data_date가 오늘 KST보다 뒤)인 데이터와,
  지금 캐시·번들보다 오래된 데이터로는 캐시를 덮지 않는다(롤백 금지).
- 실패·오프라인·타임아웃은 조용히 번들 데이터로 폴백한다. 시작을 막지 않는다.
표준 라이브러리만 사용한다.
"""

import datetime
import hashlib
import json
import os
import re
import sys
import threading
import urllib.parse
import urllib.request

from . import validation

REPO = "skimgh20/Kazena-helper"
RAW_BASE = f"https://raw.githubusercontent.com/{REPO}/main/kazena_helper/data"
MANIFEST_URL = f"{RAW_BASE}/sync_manifest.json"
DATA_URL = f"{RAW_BASE}/game_data.json"
ALLOWED_HOSTS = ("raw.githubusercontent.com",)
ALLOWED_PATH_PREFIX = f"/{REPO}/"
MAX_BYTES = 2 * 1024 * 1024
CACHE_NAME = "kazena-helper-game-data.json"
SETTINGS_NAME = "kazena-helper-settings.json"
HEADERS = {
    "User-Agent": f"Kazena-helper (github.com/{REPO})",
    "Cache-Control": "no-cache",
}
_SHA_RE = re.compile(r"^[0-9a-f]{64}$")
_KST = datetime.timezone(datetime.timedelta(hours=9))


def is_allowed_url(url):
    try:
        parsed = urllib.parse.urlparse(str(url or ""))
    except ValueError:
        return False
    if parsed.scheme != "https":
        return False
    host = (parsed.hostname or "").lower()
    if host not in ALLOWED_HOSTS:
        return False
    return parsed.path.startswith(ALLOWED_PATH_PREFIX)


def default_cache_path():
    """원격 데이터 캐시 파일 경로. 설정 파일과 같은 폴더에 둔다."""
    override = os.environ.get("KAZENA_HELPER_DATA_CACHE")
    if override:
        return override
    if getattr(sys, "frozen", False):
        base = os.path.dirname(sys.executable)
        if not os.access(base, os.W_OK):
            appdata = os.environ.get("APPDATA") or os.path.expanduser("~")
            base = os.path.join(appdata, "KazenaHelper")
    else:
        base = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, CACHE_NAME)


def cache_meta_path(cache_path):
    """캐시 해시·크기·기준일을 남기는 메타 파일 경로."""
    return str(cache_path) + ".meta.json"


def default_settings_path(cache_path=None):
    """설정 파일 경로. 캐시와 같은 폴더에 있다고 본다."""
    cache = cache_path or default_cache_path()
    return os.path.join(os.path.dirname(os.path.abspath(cache)), SETTINGS_NAME)


def remote_sync_enabled(settings_path=None, cache_path=None):
    """설정에서 원격 데이터 확인이 켜져 있는지. 못 읽으면 꺼진 것으로 본다.

    본 파일이 깨졌으면 storage.load_json과 같은 순서로 .bak를 본다.
    """
    path = settings_path or default_settings_path(cache_path)
    for candidate in (path, path + ".bak"):
        try:
            with open(candidate, "rb") as f:
                raw = f.read(1024 * 1024 + 1)
            if len(raw) > 1024 * 1024:
                continue
            settings = json.loads(raw.decode("utf-8"))
        except (OSError, ValueError):
            continue
        if isinstance(settings, dict):
            return settings.get("remote_sync") is True
    return False


def _today_kst(today=None):
    if today is None:
        return datetime.datetime.now(_KST).date()
    if isinstance(today, datetime.datetime):
        return today.date()
    return today


def _is_future_payload(payload, today=None):
    """기준일이 오늘(KST)보다 미래면 True. 날짜 형식이 틀려도 True로 막는다."""
    limit = _today_kst(today).isoformat()
    for key in ("data_date", "card_data_date"):
        value = payload.get(key)
        if not validation.is_iso_date(value) or value > limit:
            return True
    return False


def _validate_payload(payload):
    try:
        return validation.validate_payload(payload)
    except Exception as exc:  # 검사기 자체가 예외를 내도 캐시는 무시된다
        return [f"검사 중 오류: {exc}"]


def _read_capped(path, max_bytes=MAX_BYTES):
    with open(path, "rb") as f:
        raw = f.read(max_bytes + 1)
    if len(raw) > max_bytes:
        raise ValueError("파일이 너무 큼")
    return raw


def read_cached(cache_path=None, today=None):
    """해시·스키마·날짜 검증을 통과한 캐시 데이터. 없거나 깨졌으면 None.

    sync()가 남긴 메타 파일의 SHA-256·크기·기준일과 실제 캐시 파일이
    일치해야 한다. 메타가 없는 옛 캐시(수동 복사본 포함)는 적용하지 않는다.
    """
    path = cache_path or default_cache_path()
    if not path:
        return None
    try:
        raw = _read_capped(path)
        meta_raw = _read_capped(cache_meta_path(path), 64 * 1024)
        meta = json.loads(meta_raw.decode("utf-8"))
        payload = json.loads(raw.decode("utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(meta, dict) or not isinstance(payload, dict):
        return None
    if payload.get("schema_version") != 1 or meta.get("schema_version") != 1:
        return None
    if meta.get("size") != len(raw):
        return None
    digest = hashlib.sha256(raw).hexdigest()
    if str(meta.get("sha256") or "").lower() != digest:
        return None
    if meta.get("data_date") != payload.get("data_date"):
        return None
    if _is_future_payload(payload, today):
        return None
    if _validate_payload(payload):
        return None
    return payload


def parse_manifest(raw):
    """sync_manifest.json 내용을 검사해 돌려준다. 잘못되면 ValueError."""
    if isinstance(raw, (bytes, bytearray)):
        raw = raw.decode("utf-8")
    manifest = json.loads(raw)
    if not isinstance(manifest, dict):
        raise ValueError("매니페스트 최상위 값이 객체가 아님")
    if manifest.get("schema_version") != 1:
        raise ValueError("매니페스트 schema_version이 1이 아님")
    if manifest.get("file") != "game_data.json":
        raise ValueError("매니페스트 file이 game_data.json이 아님")
    sha = str(manifest.get("sha256") or "").lower()
    if not _SHA_RE.match(sha):
        raise ValueError("매니페스트 sha256 형식이 잘못됨")
    size = manifest.get("size")
    if not isinstance(size, int) or isinstance(size, bool) or size <= 0 or size > MAX_BYTES:
        raise ValueError("매니페스트 size가 잘못됨")
    return {"sha256": sha, "size": size}


def _fetch(url, opener=None, timeout=5.0, max_bytes=MAX_BYTES):
    if not is_allowed_url(url):
        raise ValueError("허용되지 않은 주소")
    request = urllib.request.Request(url, headers=HEADERS)
    open_url = opener or urllib.request.urlopen
    with open_url(request, timeout=timeout) as response:
        try:
            final_url = response.geturl() or ""
        except Exception:
            final_url = ""
        if final_url and not is_allowed_url(final_url):
            raise ValueError("리다이렉트된 주소가 허용 범위 밖")
        data = response.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise ValueError("응답이 너무 큼")
    return data


def _write_atomic(path, data):
    folder = os.path.dirname(os.path.abspath(path)) or "."
    os.makedirs(folder, exist_ok=True)
    tmp = path + ".tmp"
    try:
        with open(tmp, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def _snapshot(path, max_bytes=MAX_BYTES):
    try:
        return _read_capped(path, max_bytes)
    except (OSError, ValueError):
        return None


def _restore_snapshot(path, raw):
    if raw is None:
        try:
            os.unlink(path)
        except OSError:
            pass
    else:
        _write_atomic(path, raw)


def _write_cache(path, data, digest, payload):
    """캐시+메타를 함께 쓴다. 중간 실패 시 이전 캐시 상태로 되돌린다."""
    meta = {
        "schema_version": 1,
        "sha256": digest,
        "size": len(data),
        "data_date": payload.get("data_date", ""),
    }
    meta_bytes = (json.dumps(meta, ensure_ascii=False, indent=1) + "\n").encode("utf-8")
    old_data = _snapshot(path)
    old_meta = _snapshot(cache_meta_path(path), 64 * 1024)
    try:
        _write_atomic(path, data)
        _write_atomic(cache_meta_path(path), meta_bytes)
    except BaseException:
        # 데이터만 바뀌고 메타가 옛것이면 해시 불일치로 캐시가 무시된다.
        # 이전에 쓰던 캐시가 있었다면 그 상태로 복원해 본다(실패해도 무시됨).
        try:
            _restore_snapshot(path, old_data)
            _restore_snapshot(cache_meta_path(path), old_meta)
        except OSError:
            pass
        raise


def sync(opener=None, timeout=5.0, cache_path=None,
         manifest_url=MANIFEST_URL, data_url=DATA_URL,
         bundled_data_date=None, today=None):
    """원격 데이터 확인 + 검증 + 캐시 저장. 예외를 던지지 않는다.

    반환: {"status": "updated"|"stale"|"error"|"invalid", "message": str, ...}
    미래 날짜이거나 지금 캐시·번들(bundled_data_date)보다 오래된 원격
    데이터는 캐시를 덮지 않는다.
    """
    try:
        manifest = parse_manifest(_fetch(manifest_url, opener=opener,
                                         timeout=timeout, max_bytes=64 * 1024))
        data = _fetch(data_url, opener=opener, timeout=timeout)
    except Exception as exc:
        return {"status": "error",
                "message": "원격 데이터 확인 실패 — 번들 데이터를 그대로 쓴다. "
                           f"({type(exc).__name__})"}
    if len(data) != manifest["size"]:
        return {"status": "error",
                "message": "원격 데이터 크기가 매니페스트와 달라 반영하지 않았다."}
    digest = hashlib.sha256(data).hexdigest()
    if digest != manifest["sha256"]:
        return {"status": "error",
                "message": "원격 데이터 SHA-256이 매니페스트와 달라 반영하지 않았다."}
    try:
        payload = json.loads(data.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        return {"status": "invalid", "message": "원격 데이터가 JSON이 아니다."}
    if not isinstance(payload, dict):
        return {"status": "invalid", "message": "원격 데이터가 JSON 객체가 아니다."}
    errors = _validate_payload(payload)
    if errors:
        return {"status": "invalid",
                "message": "원격 데이터가 스키마 검사를 통과하지 못했다: " + errors[0]}
    if _is_future_payload(payload, today):
        return {"status": "invalid",
                "message": "원격 데이터 기준일이 미래라 반영하지 않았다: "
                           f"{payload.get('data_date', '')}"}
    path = cache_path or default_cache_path()
    incoming_date = str(payload.get("data_date", ""))
    floors = []
    if bundled_data_date and validation.is_iso_date(str(bundled_data_date)):
        floors.append(str(bundled_data_date))
    existing = read_cached(path, today=today)
    if existing is not None:
        floors.append(str(existing.get("data_date", "")))
    if floors and incoming_date < max(floors):
        return {"status": "stale",
                "message": "원격 데이터가 지금 데이터보다 오래돼 반영하지 않았다: "
                           f"{incoming_date} < {max(floors)}",
                "data_date": incoming_date, "path": path}
    try:
        _write_cache(path, data, digest, payload)
    except OSError as exc:
        return {"status": "error",
                "message": f"원격 데이터를 저장하지 못했다. ({type(exc).__name__})"}
    return {"status": "updated",
            "message": f"원격 데이터({payload.get('data_date', '')})를 받았다. "
                       "다음 실행부터 반영된다.",
            "sha256": digest, "size": len(data),
            "data_date": payload.get("data_date", ""), "path": path}


def sync_async(on_done=None, **kwargs):
    """데몬 스레드로 sync() 실행. 시작 화면을 막지 않는다."""
    def work():
        result = sync(**kwargs)
        if on_done is not None:
            try:
                on_done(result)
            except Exception:
                pass

    thread = threading.Thread(target=work, daemon=True, name="kazena-data-sync")
    thread.start()
    return thread
