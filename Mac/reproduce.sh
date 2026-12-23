#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin && "$(uname -m)" == arm64 && "$(sw_vers -productVersion | cut -d. -f1)" -ge 26 ]] || { echo "需要 macOS 26+ 和 Apple Silicon 原生终端"; exit 1; }
for cmd in python3 adb swiftc sips codesign curl shasum; do
    command -v "$cmd" >/dev/null || { echo "缺少 $cmd"; exit 1; }
done
python3 - <<'PY'
import os,sys,shutil
from pathlib import Path
if sys.version_info[:2] not in [(3,9),(3,10),(3,11),(3,12)]:
    sys.exit("建议使用 /usr/bin/python3 或 Python 3.9–3.12")
if not Path(shutil.which("adb")).resolve().with_name("NOTICE.txt").is_file():
    sys.exit("请使用完整的 Android Platform Tools，adb 旁缺少 NOTICE.txt")
if ':' in os.getcwd():
    sys.exit("Java classpath 不支持目录名称中的冒号")
PY
if [[ ! -x .venv/bin/python ]]; then python3 -m venv .venv; fi
source .venv/bin/activate
python3 -m pip --disable-pip-version-check install --only-binary=:all: -r requirements.txt
bash Mac/prepare.sh
bash Mac/build.sh
bash Mac/verify.sh
echo '离线验证通过。实机运行前请阅读 README.md 和 PRIVACY.md。'
