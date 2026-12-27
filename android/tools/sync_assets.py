#!/usr/bin/env python3
"""PC 공용 데이터(kazena_helper/data)를 검증한 뒤에만 안드로이드 assets 로 복사한다.

PC 데이터를 고친 뒤(scripts/validate_data.py --update-manifest) 이 스크립트를 실행하면
Android 앱의 번들 오프라인 데이터가 PC와 같은 파일로 유지된다.

    python android/tools/sync_assets.py

검증(매니페스트 형식·크기·SHA-256·JSON 파싱)이 실패하면 assets를 건드리지 않고
종료 코드 1로 끝난다. 복사본은 LF 줄바꿈으로 정규화해 쓴다(해시 기준과 일치).
"""

import hashlib
import json
import sys
from pathlib import Path

ANDROID_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = ANDROID_DIR.parent
SRC = REPO_ROOT / "kazena_helper" / "data"
DST = ANDROID_DIR / "app" / "src" / "main" / "assets"
FILES = ("game_data.json", "sync_manifest.json")
MAX_BYTES = 2 * 1024 * 1024


def lf(raw: bytes) -> bytes:
    """CRLF -> LF (PC validation.file_bytes_lf 와 같은 규칙)."""
    return raw.replace(b"\r\n", b"\n")


def fail(message: str) -> int:
    print(message, file=sys.stderr)
    return 1


def main() -> int:
    try:
        data_raw = (SRC / "game_data.json").read_bytes()
        manifest_raw = (SRC / "sync_manifest.json").read_bytes()
    except OSError as exc:
        return fail(f"원본 데이터를 읽지 못했어: {exc}")

    data_lf = lf(data_raw)
    manifest_lf = lf(manifest_raw)

    # --- 복사 전에 전부 검증한다 ---
    if len(data_lf) > MAX_BYTES:
        return fail(f"game_data.json이 너무 커 ({len(data_lf)} bytes > {MAX_BYTES}). 복사하지 않았어.")
    try:
        manifest = json.loads(manifest_lf.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        return fail(f"sync_manifest.json이 JSON이 아니야: {exc}. 복사하지 않았어.")
    if manifest.get("schema_version") != 1 or manifest.get("file") != "game_data.json":
        return fail("매니페스트 schema_version/file이 올바르지 않아. 복사하지 않았어.")
    size = len(data_lf)
    sha = hashlib.sha256(data_lf).hexdigest()
    if manifest.get("size") != size or manifest.get("sha256") != sha:
        return fail(
            "매니페스트 불일치: PC에서 python scripts/validate_data.py --update-manifest 를 먼저 실행해줘. "
            "복사하지 않았어."
        )
    try:
        payload = json.loads(data_lf.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        return fail(f"game_data.json이 JSON이 아니야: {exc}. 복사하지 않았어.")
    if payload.get("schema_version") != 1:
        return fail("game_data.json schema_version이 1이 아니야. 복사하지 않았어.")

    # --- 검증을 통과한 뒤에만 복사한다 (LF 정규화본) ---
    DST.mkdir(parents=True, exist_ok=True)
    (DST / "game_data.json").write_bytes(data_lf)
    (DST / "sync_manifest.json").write_bytes(manifest_lf)
    print(f"동기화 완료: game_data.json {size} bytes · sha256 {sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
