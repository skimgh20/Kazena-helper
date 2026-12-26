#!/usr/bin/env python3
"""PC 공용 데이터(kazena_helper/data)를 안드로이드 assets 로 복사하고 매니페스트를 검증한다.

PC 데이터를 고친 뒤(scripts/validate_data.py --update-manifest) 이 스크립트를 실행하면
Android 앱의 번들 오프라인 데이터가 PC와 같은 파일로 유지된다.

    python android/tools/sync_assets.py
"""

import hashlib
import json
import shutil
import sys
from pathlib import Path

ANDROID_DIR = Path(__file__).resolve().parents[1]
REPO_ROOT = ANDROID_DIR.parent
SRC = REPO_ROOT / "kazena_helper" / "data"
DST = ANDROID_DIR / "app" / "src" / "main" / "assets"
FILES = ("game_data.json", "sync_manifest.json")


def main() -> int:
    DST.mkdir(parents=True, exist_ok=True)
    for name in FILES:
        shutil.copyfile(SRC / name, DST / name)
    raw = (DST / "game_data.json").read_bytes()
    lf = raw.replace(b"\r\n", b"\n")  # PC validation.file_bytes_lf 와 같은 규칙
    manifest = json.loads((DST / "sync_manifest.json").read_text(encoding="utf-8"))
    size = len(lf)
    sha = hashlib.sha256(lf).hexdigest()
    if manifest.get("size") != size or manifest.get("sha256") != sha:
        print(
            "매니페스트 불일치: PC에서 python scripts/validate_data.py --update-manifest 를 먼저 실행해줘.",
            file=sys.stderr,
        )
        return 1
    print(f"동기화 완료: game_data.json {size} bytes · sha256 {sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
