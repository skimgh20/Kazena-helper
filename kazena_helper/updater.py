"""자동 업데이트 — GitHub Releases 에서 새 EXE 를 받아 교체한다.

동작
----
1. 시작할 때(백그라운드) 또는 업데이트 버튼을 눌렀을 때
   ``https://api.github.com/repos/skimgh20/Kazena-helper/releases/latest``
   를 조회한다.
2. 릴리스 태그(``v0.3.0``)가 지금 버전보다 높으면 화면에 알린다.
3. 버튼을 누르면 ``Kazena-Helper.exe`` 를 임시 파일로 받고, 크기 상한·
   SHA-256·EXE 형식을 검증한 뒤, 실행 중인 EXE 를 임시 폴더 백업으로
   이름 바꾸고(윈도우는 실행 중 파일도 이름 변경은 허용한다) 새 파일을
   정식 이름 자리에 넣고 바로 다시 실행한다. 복사본
   (``Kazena-Helper (2).exe``)으로 실행 중이면 정식 이름 자리에 있던
   기존 파일도 따로 백업한다. 중간에 실패하거나 새 버전이 뜨자마자
   죽으면 원래대로 되돌리고 기존 파일을 유지한다.
4. 시작 시 정리는 확실히 이 프로그램이 만든 임시 파일
   (``kazena-helper-old-<uuid>.exe``, ``*.kazena-update-*.tmp``)만 지운다.
   복사본 EXE나 사용자가 둔 백업 파일은 묻지 않고 지우지 않는다.

네트워크 실패·저장소 없음(404) 같은 예외는 전부 잡아서 결과 객체로
돌려준다. 업데이트 확인 때문에 프로그램 실행이 막히는 일은 없다.
표준 라이브러리만 사용한다.
"""

from __future__ import annotations

import errno
import hashlib
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import dataclass
from typing import Callable, Optional, Tuple

from . import __version__

REPO = "skimgh20/Kazena-helper"
API_URL = f"https://api.github.com/repos/{REPO}/releases/latest"
RELEASES_URL = f"https://github.com/{REPO}/releases"
ASSET_NAME = "Kazena-Helper.exe"
BACKUP_PREFIX = "kazena-helper-old-"
# 정식 이름 + 브라우저 중복 다운로드 복사본 "(2)" 까지 인식한다.
_APP_EXE_RE = re.compile(r"^Kazena-Helper(?: \(\d+\))?\.exe$", re.IGNORECASE)
# 확실히 이 프로그램이 만든 임시 파일만 정리 대상이다. 복사본 EXE
# (Kazena-Helper (2).exe)나 .old.exe 같은 사용자 백업으로 보이는 이름은
# 시작 시 묻지 않고 지우지 않는다.
_LEFTOVER_RE = re.compile(
    r"^(?:kazena-helper-old-[0-9a-f]{32}\.exe"
    r"|Kazena-Helper(?: \(\d+\))?\.exe\.kazena-update-[A-Za-z0-9_]+\.tmp)$",
    re.IGNORECASE,
)
# 다운로드 크기 상한. asset_size가 0(모름)이어도 이 상한은 적용된다.
MAX_DOWNLOAD_BYTES = 128 * 1024 * 1024
_DIGEST_RE = re.compile(r"^sha256:[0-9a-f]{64}$")
HEADERS = {
    "Accept": "application/vnd.github+json",
    "User-Agent": f"Kazena-helper/{__version__} (github.com/{REPO})",
}
# 릴리스 첨부 파일은 github.com에서 아래 두 호스트 중 하나로 리다이렉트된다.
# githubusercontent.com 전체가 아니라 실제 릴리스 자산 호스트만 허용한다.
_ALLOWED_HOSTS = (
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)


def _is_app_exe_name(name: str) -> bool:
    return bool(_APP_EXE_RE.match(os.path.basename(name or "")))


def _is_leftover_name(name: str) -> bool:
    return bool(_LEFTOVER_RE.match(os.path.basename(name or "")))


class UpdateError(Exception):
    """사용자에게 그대로 보여줄 수 있는 한국어 오류 메시지."""


@dataclass
class ReleaseInfo:
    tag: str                 # 예: "v0.3.0"
    version: str             # 예: "0.3.0"
    asset_url: str           # EXE 다운로드 주소
    asset_size: int = 0      # 바이트 (모르면 0)
    asset_digest: str = ""   # "sha256:<hex>" (없거나 형식이 다르면 다운로드 거부)
    html_url: str = ""       # 릴리스 페이지


@dataclass
class UpdateCheck:
    # status: "update" | "latest" | "no_release" | "error"
    status: str
    release: Optional[ReleaseInfo] = None
    message: str = ""


# ---------------------------------------------------------------------------
# 버전 비교
# ---------------------------------------------------------------------------

def parse_version(text) -> Optional[Tuple[int, ...]]:
    """``v0.3.0`` → ``(0, 3, 0)``. 숫자가 아니면 None."""
    if not text:
        return None
    cleaned = str(text).strip().lstrip("vV")
    cleaned = re.split(r"[-+]", cleaned, maxsplit=1)[0]
    parts = cleaned.split(".")
    numbers = []
    for part in parts:
        if not part.isdigit():
            return None
        numbers.append(int(part))
    return tuple(numbers) if numbers else None


def is_newer(latest, current) -> bool:
    """latest 가 current 보다 높은 버전인지. 해석 불가면 False(조용히 넘어감)."""
    new = parse_version(latest)
    old = parse_version(current)
    if new is None or old is None:
        return False
    length = max(len(new), len(old))
    new += (0,) * (length - len(new))
    old += (0,) * (length - len(old))
    return new > old


# ---------------------------------------------------------------------------
# 릴리스 조회
# ---------------------------------------------------------------------------

def _is_allowed_url(url: str) -> bool:
    try:
        parsed = urllib.parse.urlparse(url)
    except ValueError:
        return False
    if parsed.scheme != "https":
        return False
    host = (parsed.hostname or "").lower()
    if host not in _ALLOWED_HOSTS:
        return False
    if host == "github.com":
        # 시작 주소는 이 저장소의 릴리스 자산 경로만 허용한다.
        prefix = f"/{REPO}/releases/download/"
        return parsed.path.startswith(prefix) and parsed.path.endswith(
            "/" + ASSET_NAME)
    return True


def _valid_digest(digest) -> bool:
    return bool(_DIGEST_RE.match(str(digest or "").lower()))


def _release_from_payload(payload) -> Optional[ReleaseInfo]:
    """GitHub API 응답에서 EXE 첨부가 있는 릴리스 정보만 뽑는다."""
    if not isinstance(payload, dict):
        return None
    tag = str(payload.get("tag_name") or "")
    if parse_version(tag) is None:
        return None
    for asset in payload.get("assets") or []:
        if not isinstance(asset, dict) or asset.get("name") != ASSET_NAME:
            continue
        url = str(asset.get("browser_download_url") or "")
        if not _is_allowed_url(url):
            return None
        try:
            size = int(asset.get("size") or 0)
        except (TypeError, ValueError):
            size = 0
        # 형식이 다른 digest를 빈 값으로 지워 검증을 건너뛰지 않는다.
        # 원본을 그대로 넘겨 다운로드 단계에서 fail-closed로 거부한다.
        digest = str(asset.get("digest") or "")
        return ReleaseInfo(
            tag=tag,
            version=tag.lstrip("vV"),
            asset_url=url,
            asset_size=size,
            asset_digest=digest.lower(),
            html_url=str(payload.get("html_url") or RELEASES_URL),
        )
    return None


def check_for_update(current_version: str = __version__, opener=None,
                     timeout: float = 10.0) -> UpdateCheck:
    """최신 릴리스를 확인한다. 어떤 실패도 예외로 던지지 않는다."""
    open_url = opener or urllib.request.urlopen
    request = urllib.request.Request(API_URL, headers=HEADERS)
    try:
        with open_url(request, timeout=timeout) as response:
            raw = response.read(1024 * 1024 + 1)
            if len(raw) > 1024 * 1024:
                raise ValueError("릴리스 응답이 너무 큼")
            payload = json.loads(raw.decode("utf-8"))
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            return UpdateCheck("no_release", message="아직 릴리스가 없어.")
        return UpdateCheck("error",
                           message=f"업데이트 확인 실패({exc.code}) — 나중에 다시 눌러줘.")
    except Exception:
        return UpdateCheck("error",
                           message="업데이트 확인 실패 — 인터넷 연결을 확인해줘.")
    release = _release_from_payload(payload)
    if release is None:
        return UpdateCheck("no_release",
                           message="릴리스에 EXE 파일이 없어서 업데이트할 수 없어.")
    if is_newer(release.version, current_version):
        if not _valid_digest(release.asset_digest):
            return UpdateCheck(
                "error", release=release,
                message="새 버전이 있지만 릴리스 해시 정보가 없거나 형식이 "
                        "달라 자동 업데이트를 막았어. 릴리스 페이지에서 "
                        f"직접 받아줘: {release.html_url or RELEASES_URL}")
        return UpdateCheck(
            "update", release=release,
            message=f"새 버전 {release.tag} 가 나왔어. (지금 v{current_version})")
    return UpdateCheck("latest", release=release,
                       message=f"최신 버전이야. (v{current_version})")


# ---------------------------------------------------------------------------
# 다운로드 + 교체
# ---------------------------------------------------------------------------

def is_frozen() -> bool:
    """PyInstaller EXE 로 실행 중인지."""
    return bool(getattr(sys, "frozen", False))


def current_exe_path() -> str:
    return os.path.abspath(sys.executable)


def _remove_quietly(path: str) -> None:
    if not path:
        return
    try:
        os.remove(path)
    except OSError:
        pass


def update_log_path() -> str:
    return os.path.join(tempfile.gettempdir(), "kazena-update.log")


def _log(message: str) -> None:
    try:
        stamp = time.strftime("%Y-%m-%d %H:%M:%S")
        with open(update_log_path(), "a", encoding="utf-8") as fh:
            fh.write(f"[{stamp}] {message}\n")
    except OSError:
        pass


def _error_detail(exc: BaseException) -> str:
    parts = [type(exc).__name__]
    code = getattr(exc, "code", None)
    if code is not None:
        parts.append(f"HTTP {code}")
    err_no = getattr(exc, "errno", None)
    if err_no is not None:
        parts.append(f"errno {err_no}")
    win_error = getattr(exc, "winerror", None)
    if win_error is not None:
        parts.append(f"WinError {win_error}")
    message = str(exc).strip()
    if message:
        parts.append(message)
    return " · ".join(parts)


class _DownloadStorageError(Exception):
    """로컬 파일 생성/쓰기 실패 — 다른 폴더로 재시도할 수 있다."""

    def __init__(self, path: str, cause: OSError):
        super().__init__(str(cause))
        self.path = path
        self.cause = cause


def _download_once(release: ReleaseInfo, dest_dir: str, opener=None,
                   progress: Optional[Callable[[int, int], None]] = None,
                   timeout: float = 60.0) -> str:
    """한 폴더에 새 EXE 를 임시 파일로 받고 검증한다."""
    dest = ""
    fd = None
    try:
        os.makedirs(dest_dir, exist_ok=True)
        fd, dest = tempfile.mkstemp(
            prefix=ASSET_NAME + ".kazena-update-", suffix=".tmp", dir=dest_dir)
    except OSError as exc:
        if fd is not None:
            try:
                os.close(fd)
            except OSError:
                pass
        _remove_quietly(dest)
        raise _DownloadStorageError(dest or dest_dir, exc) from exc

    # asset_size를 모르면(0) 전체 상한, 알면 그 크기가 스트리밍 상한이다.
    limit = MAX_DOWNLOAD_BYTES
    if release.asset_size and release.asset_size > 0:
        limit = min(limit, release.asset_size)
    _log(f"download start tag={release.tag} dest={dest} "
         f"expected_size={release.asset_size} limit={limit}")
    request = urllib.request.Request(release.asset_url, headers=HEADERS)
    open_url = opener or urllib.request.urlopen
    received = 0
    try:
        try:
            response = open_url(request, timeout=timeout)
        except Exception as exc:
            raise UpdateError(
                "다운로드 연결에 실패했어. 인터넷 연결을 확인해줘. "
                f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})"
            ) from exc
        final_url = ""
        try:
            final_url = response.geturl() or ""
        except Exception:
            final_url = ""
        if final_url and not _is_allowed_url(final_url):
            try:
                response.close()
            except Exception:
                pass
            raise UpdateError(
                "다운로드 주소가 이상한 곳으로 연결돼서 중단했어. "
                f"(로그: {update_log_path()})")
        try:
            out = os.fdopen(fd, "wb")
            fd = None
        except OSError as exc:
            try:
                response.close()
            except Exception:
                pass
            raise _DownloadStorageError(dest, exc) from exc
        hasher = hashlib.sha256()
        with response, out:
            while True:
                try:
                    chunk = response.read(1024 * 256)
                except Exception as exc:
                    raise UpdateError(
                        "다운로드가 중간에 끊겼어. 인터넷 연결을 확인하고 "
                        f"다시 눌러줘. (원인: {_error_detail(exc)} · "
                        f"로그: {update_log_path()})") from exc
                if not chunk:
                    break
                if received + len(chunk) > limit:
                    raise UpdateError(
                        "받은 파일이 예상 크기 상한을 넘어서 중단했어. "
                        f"({received + len(chunk)}>{limit}바이트 · "
                        f"로그: {update_log_path()})")
                hasher.update(chunk)
                try:
                    out.write(chunk)
                except OSError as exc:
                    raise _DownloadStorageError(dest, exc) from exc
                received += len(chunk)
                if progress is not None:
                    try:
                        progress(received, release.asset_size)
                    except Exception:
                        pass
    except BaseException:
        if fd is not None:
            try:
                os.close(fd)
            except OSError:
                pass
        _remove_quietly(dest)
        raise

    # 검증: 크기와 EXE 형식(MZ)이 맞아야만 교체 단계로 넘어간다.
    if release.asset_size and received != release.asset_size:
        _remove_quietly(dest)
        raise UpdateError(
            f"다운로드가 중간에 끊겼어. ({received}/{release.asset_size}바이트 · "
            f"로그: {update_log_path()}) 다시 눌러줘.")
    try:
        with open(dest, "rb") as fh:
            magic = fh.read(2)
    except OSError as exc:
        _remove_quietly(dest)
        raise UpdateError(
            "받은 파일을 확인할 수 없어서 중단했어. "
            f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})") from exc
    # digest가 없거나 형식이 다르면 검증을 건너뛰지 않고 거부한다(fail-closed).
    if not _valid_digest(release.asset_digest):
        _remove_quietly(dest)
        raise UpdateError(
            "릴리스 해시 정보가 없거나 형식이 달라서 중단했어. "
            f"릴리스 페이지에서 직접 받아줘: {release.html_url or RELEASES_URL} "
            f"(로그: {update_log_path()})")
    expected = str(release.asset_digest).lower().split(":", 1)[1]
    if hasher.hexdigest() != expected:
        _remove_quietly(dest)
        raise UpdateError(
            "받은 파일이 릴리스 해시와 달라서 중단했어. 다시 눌러줘. "
            f"(로그: {update_log_path()})")
    if magic != b"MZ":
        _remove_quietly(dest)
        raise UpdateError(
            f"받은 파일이 EXE 형식이 아니야. 중단했어. (로그: {update_log_path()})")
    _log(f"download ok dest={dest} received={received}")
    return dest


def download_update(release: ReleaseInfo, dest_dir: str, opener=None,
                    progress: Optional[Callable[[int, int], None]] = None,
                    timeout: float = 60.0,
                    fallback_dir: Optional[str] = None) -> str:
    """새 EXE 를 임시 파일로 받고 경로를 돌려준다.

    먼저 dest_dir(보통 EXE 옆)에 받고, 로컬 저장만 실패하면
    fallback_dir(기본 ``%TEMP%``)에 다시 받는다.
    """
    if not _is_allowed_url(release.asset_url):
        raise UpdateError(
            f"다운로드 주소가 이상해서 중단했어. (로그: {update_log_path()})")
    if not _valid_digest(release.asset_digest):
        raise UpdateError(
            "릴리스 해시 정보가 없거나 형식이 달라서 중단했어. "
            f"릴리스 페이지에서 직접 받아줘: {release.html_url or RELEASES_URL} "
            f"(로그: {update_log_path()})")
    if release.asset_size and (release.asset_size < 0
                               or release.asset_size > MAX_DOWNLOAD_BYTES):
        raise UpdateError(
            "릴리스 파일 크기가 상한을 넘어서 중단했어. "
            f"({release.asset_size}>{MAX_DOWNLOAD_BYTES}바이트 · "
            f"로그: {update_log_path()})")
    candidates = []
    for folder in (dest_dir,
                   tempfile.gettempdir() if fallback_dir is None
                   else fallback_dir):
        if not folder:
            continue
        absolute = os.path.abspath(folder)
        if os.path.normcase(absolute) not in [
                os.path.normcase(item) for item in candidates]:
            candidates.append(absolute)
    storage_errors = []
    for index, folder in enumerate(candidates):
        try:
            return _download_once(release, folder, opener=opener,
                                  progress=progress, timeout=timeout)
        except _DownloadStorageError as exc:
            storage_errors.append(exc)
            if index + 1 < len(candidates):
                _log(f"download fallback from={folder} "
                     f"to={candidates[index + 1]}")
    details = "; ".join(
        f"{exc.path}: {_error_detail(exc.cause)}" for exc in storage_errors)
    raise UpdateError(
        "새 파일 저장에 실패했어. 프로그램 폴더와 임시 폴더 모두 쓸 수 "
        f"없었어. (원인: {details} · 로그: {update_log_path()})")


def target_exe_path(current_exe: str) -> str:
    """새 버전이 들어갈 자리. 복사본으로 실행 중이면 정식 이름 자리."""
    current = os.path.abspath(current_exe)
    if _is_app_exe_name(current):
        return os.path.join(os.path.dirname(current), ASSET_NAME)
    return current


def _restart_env() -> dict:
    """PyInstaller onefile 부모-자식 구분을 끊고 새 버전을 띄우기 위한 환경."""
    env = {key: value for key, value in os.environ.items()
           if not key.startswith("_PYI_") and key != "_MEIPASS2"}
    env["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
    return env


def _launch(exe_path: str, popen=None):
    run = popen or subprocess.Popen
    kwargs = {"cwd": os.path.dirname(os.path.abspath(exe_path)) or ".",
              "env": _restart_env(),
              "stdin": subprocess.DEVNULL, "stdout": subprocess.DEVNULL,
              "stderr": subprocess.DEVNULL, "close_fds": True}
    if os.name == "nt":
        kwargs["creationflags"] = (
            getattr(subprocess, "DETACHED_PROCESS", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0))
    return run([exe_path], **kwargs)


def _launch_died_immediately(proc, wait_seconds=2.0, sleep=None) -> bool:
    """새 프로세스가 뜨자마자 죽었는지 짧게 지켜본다.

    poll()이 없는 가짜 실행 객체(테스트 등)는 살아 있는 것으로 본다.
    """
    poll = getattr(proc, "poll", None)
    if not callable(poll) or not wait_seconds or wait_seconds <= 0:
        return False
    wait = sleep or time.sleep
    deadline_steps = max(1, int(wait_seconds / 0.1))
    for _ in range(deadline_steps):
        if poll() is not None:
            return True
        wait(0.1)
    return poll() is not None


def _move_new_file(new_exe: str, target: str) -> None:
    try:
        os.replace(new_exe, target)
        return
    except OSError as exc:
        if exc.errno != errno.EXDEV:
            raise
    target_dir = os.path.dirname(os.path.abspath(target)) or "."
    fd, staged = tempfile.mkstemp(
        prefix=os.path.basename(target) + ".kazena-update-",
        suffix=".tmp", dir=target_dir)
    try:
        with os.fdopen(fd, "wb") as out, open(new_exe, "rb") as source:
            shutil.copyfileobj(source, out, length=1024 * 256)
        os.replace(staged, target)
    except BaseException:
        _remove_quietly(staged)
        raise
    _remove_quietly(new_exe)


def _rename_to_backup(path: str,
                      backup_dir: Optional[str] = None) -> str:
    """파일을 임시 폴더 백업으로 치운다. 다른 드라이브면 옆자리 고유 이름.

    옆자리 폴백도 ``kazena-helper-old-<uuid>.exe`` 고유 이름을 써서,
    기존 파일을 묻지 않고 지우거나 덮지 않는다.
    """
    folder = backup_dir or tempfile.gettempdir()
    backup = os.path.join(folder, f"{BACKUP_PREFIX}{uuid.uuid4().hex}.exe")
    try:
        os.makedirs(folder, exist_ok=True)
        os.rename(path, backup)
        return backup
    except OSError as exc:
        _log(f"backup to temp failed dir={folder} "
             f"error={_error_detail(exc)}; falling back beside exe")
    backup = os.path.join(
        os.path.dirname(os.path.abspath(path)),
        f"{BACKUP_PREFIX}{uuid.uuid4().hex}.exe")
    os.rename(path, backup)
    return backup


def _rename_current_to_backup(current: str,
                              backup_dir: Optional[str] = None) -> str:
    return _rename_to_backup(current, backup_dir=backup_dir)


def _restore_backup(backup: str, current: str) -> None:
    try:
        os.rename(backup, current)
        return
    except OSError:
        shutil.copyfile(backup, current)
        _remove_quietly(backup)


def replace_and_restart(new_exe: str, current_exe: Optional[str] = None,
                        popen=None, backup_dir: Optional[str] = None,
                        launch_wait_seconds: float = 2.0,
                        sleep=None) -> str:
    """새 파일을 제자리에 넣고 바로 다시 실행한다. 실패하면 원래대로 되돌린다.

    복사본으로 실행 중이라 정식 이름 자리가 따로 있으면, 그 자리에 있던
    기존 파일도 백업해 두고 실패 시 함께 되돌린다. 새 버전이 뜨자마자
    죽은 경우도 실패로 보고 롤백한다.
    """
    current = os.path.abspath(current_exe or current_exe_path())
    target = target_exe_path(current)
    same_place = os.path.normcase(target) == os.path.normcase(current)
    canonical_target = target
    _log(f"replace start current={current} target={target} new={new_exe}")
    try:
        backup = _rename_current_to_backup(current, backup_dir=backup_dir)
    except OSError as exc:
        raise UpdateError(
            "지금 파일을 치울 수 없어서 업데이트를 중단했어. "
            f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})") from exc

    target_backup = None
    if not same_place and os.path.exists(target):
        try:
            target_backup = _rename_to_backup(target, backup_dir=backup_dir)
        except OSError as exc:
            try:
                _restore_backup(backup, current)
            except OSError as rollback_exc:
                _log(f"rollback failed: {rollback_exc!r}")
            raise UpdateError(
                "정식 이름 파일을 백업할 수 없어서 업데이트를 중단했어. "
                f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})") from exc

    def rollback(placed_target=None):
        if placed_target:
            _remove_quietly(placed_target)
        try:
            _restore_backup(backup, current)
        except OSError as rollback_exc:
            _log(f"rollback failed: {rollback_exc!r}")
        if target_backup:
            try:
                _restore_backup(target_backup, canonical_target)
            except OSError as rollback_exc:
                _log(f"target rollback failed: {rollback_exc!r}")

    placed = None
    try:
        try:
            _move_new_file(new_exe, target)
            placed = target
        except OSError:
            if same_place:
                raise
            _move_new_file(new_exe, current)
            placed = current
            target = current
    except OSError as exc:
        rollback(placed)
        raise UpdateError(
            "새 파일을 제자리에 넣을 수 없어서 업데이트를 중단했어. "
            f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})") from exc
    try:
        proc = _launch(target, popen=popen)
        if _launch_died_immediately(proc, launch_wait_seconds, sleep=sleep):
            raise OSError("새 버전이 뜨자마자 종료됨")
    except Exception as exc:
        rollback(placed)
        raise UpdateError(
            "새 버전을 실행할 수 없어서 업데이트를 중단했어. "
            f"(원인: {_error_detail(exc)} · 로그: {update_log_path()})") from exc
    _log(f"launched ok target={target} backup={backup} "
         f"target_backup={target_backup}")
    return target


def _cleanup_targets(current: str) -> list:
    """확실히 이 프로그램이 만든 임시 파일만 정리 대상으로 삼는다.

    복사본 EXE(Kazena-Helper (2).exe), 정식 이름 파일, .old.exe 같은
    사용자 백업으로 보이는 파일은 지우지 않는다.
    """
    folder = os.path.dirname(current)
    targets = []

    def add(path):
        if os.path.abspath(path).lower() == current.lower():
            return
        if os.path.abspath(path).lower() not in [
                os.path.abspath(item).lower() for item in targets]:
            targets.append(path)

    for base in (folder, tempfile.gettempdir()):
        try:
            names = os.listdir(base)
        except OSError:
            continue
        for name in names:
            if _is_leftover_name(name):
                add(os.path.join(base, name))
    return targets


def _try_remove(path: str):
    try:
        os.remove(path)
        return True, ""
    except FileNotFoundError:
        return True, ""
    except OSError as exc:
        first_error = exc
    try:
        os.chmod(path, stat.S_IWRITE)
        os.remove(path)
        return True, ""
    except FileNotFoundError:
        return True, ""
    except OSError as exc:
        return False, _error_detail(exc) + f" (first: {_error_detail(first_error)})"


def cleanup_leftovers(exe_path: Optional[str] = None, retries: int = 1,
                      delay=2.0, sleep=None) -> list:
    """이 프로그램이 만든 업데이트 임시 파일만 정리한다.

    복사본 EXE와 사용자 백업으로 보이는 파일은 지우지 않는다.
    """
    if exe_path is None:
        if not is_frozen():
            return []
        exe_path = current_exe_path()
    current = os.path.abspath(exe_path)
    wait = sleep or time.sleep
    removed = []
    for attempt in range(max(1, retries)):
        remaining = []
        for path in _cleanup_targets(current):
            if not os.path.exists(path):
                continue
            ok, _error = _try_remove(path)
            if ok:
                removed.append(path)
            else:
                remaining.append(path)
        if not remaining:
            break
        if attempt + 1 < max(1, retries):
            wait(delay(attempt) if callable(delay) else delay)
    return removed


def cleanup_leftovers_async(exe_path: Optional[str] = None,
                            retries: int = 40, delay=None,
                            initial_delay: float = 30.0, sleep=None):
    """정리를 백그라운드에서 오래 재시도한다. 시작 화면은 막지 않는다.

    업데이트 직후 새 버전이 바로 죽는 경우에 대비해, 백업 임시 파일은
    시작 후 initial_delay초가 지나기 전에는 지우지 않는다.
    """
    if exe_path is None and not is_frozen():
        return None
    if delay is None:
        delay = lambda attempt: 2.0 if attempt < 15 else 30.0  # noqa: E731
    wait = sleep or time.sleep

    def work():
        try:
            if initial_delay and initial_delay > 0:
                wait(initial_delay)
            cleanup_leftovers(exe_path, retries=retries, delay=delay)
        except Exception as exc:
            _log(f"cleanup async failed error={_error_detail(exc)}")

    thread = threading.Thread(target=work, daemon=True, name="kazena-cleanup")
    thread.start()
    return thread


def apply_update(release: ReleaseInfo, opener=None,
                 progress: Optional[Callable[[int, int], None]] = None,
                 exe_path: Optional[str] = None, popen=None) -> str:
    """새 EXE 를 받아 제자리에 넣고 다시 실행한다. 호출한 쪽은 바로 종료해야 한다."""
    if exe_path is None:
        if not is_frozen():
            raise UpdateError(
                "자동 업데이트는 EXE 로 실행할 때만 돼. "
                f"릴리스 페이지에서 받아줘: {release.html_url or RELEASES_URL}")
        exe_path = current_exe_path()
    exe_path = os.path.abspath(exe_path)
    dest_dir = os.path.dirname(exe_path) or "."
    _log(f"apply {release.tag} current={exe_path}")
    new_exe = download_update(release, dest_dir, opener=opener,
                              progress=progress,
                              fallback_dir=tempfile.gettempdir())
    try:
        return replace_and_restart(new_exe, current_exe=exe_path, popen=popen)
    except UpdateError:
        _remove_quietly(new_exe)
        raise
