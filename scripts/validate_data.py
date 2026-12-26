#!/usr/bin/env python3
"""game_data.json 검증 스크립트 (테스트·CI 공용).

사용법:
    python scripts/validate_data.py
    python scripts/validate_data.py --update-manifest   # game_data.json 변경 후 해시 갱신
"""

import argparse
import hashlib
import json
import os
import sys

for _stream in (sys.stdout, sys.stderr):
    try:  # 윈도우 cp1252 콘솔에서도 한글 출력이 깨지지 않게
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

from kazena_helper import validation  # noqa: E402

DATA_PATH = os.path.join(ROOT, "kazena_helper", "data", "game_data.json")
MANIFEST_PATH = os.path.join(ROOT, "kazena_helper", "data", "sync_manifest.json")
BUNDLE_PATH = os.path.join(ROOT, "kazena_helper", "data_bundle.py")


def update_manifest(data_path=DATA_PATH, manifest_path=MANIFEST_PATH):
    with open(data_path, encoding="utf-8") as f:
        payload = json.load(f)
    manifest = {
        "schema_version": 1,
        "file": os.path.basename(data_path),
        "size": len(validation.file_bytes_lf(data_path)),
        "sha256": validation.file_sha256(data_path),
        "updated": payload.get("data_date", ""),
    }
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
        f.write("\n")
    validation.write_bundle(data_path, BUNDLE_PATH)
    return manifest


def main(argv=None):
    parser = argparse.ArgumentParser(description="game_data.json 검증")
    parser.add_argument("--data", default=DATA_PATH)
    parser.add_argument("--manifest", default=MANIFEST_PATH)
    parser.add_argument("--bundle", default=BUNDLE_PATH)
    parser.add_argument("--update-manifest", action="store_true",
                        help="game_data.json 기준으로 sync_manifest.json 해시를 다시 쓴다")
    args = parser.parse_args(argv)
    if args.update_manifest:
        manifest = update_manifest(args.data, args.manifest)
        print("sync_manifest.json 갱신:", manifest["sha256"], manifest["size"])
    errors = validation.validate_file(args.data, args.manifest, args.bundle)
    if errors:
        print(f"검증 실패: {len(errors)}건")
        for error in errors:
            print(f" - {error}")
        return 1
    print(f"검증 통과: {args.data} (sync_manifest.json 해시·data_bundle.py 일치)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
