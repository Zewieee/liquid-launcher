"""Verify pinned third-party library SHA-256 checksums in libs/checksums.json."""
import hashlib
import json
from pathlib import Path

root = Path(__file__).resolve().parent
checksums = json.loads((root / 'libs/checksums.json').read_text(encoding='utf-8'))
for name, expected in checksums.items():
    actual = hashlib.sha256((root / 'libs' / name).read_bytes()).hexdigest()
    if actual != expected:
        raise RuntimeError(f'Checksum mismatch for {name}: expected {expected}, got {actual}')
