"""The shared golden vectors (used by the Android tests too) must match the Python implementation."""

import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def test_golden_files_are_current():
    res = subprocess.run([sys.executable, str(ROOT / "tools" / "gen_golden.py"), "--check"], capture_output=True, text=True)
    assert res.returncode == 0, res.stdout + res.stderr
