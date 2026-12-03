#!/usr/bin/env bash
set -euo pipefail

test "$GITHUB_ACTIONS" = true
test "$(git -C .. rev-parse HEAD)" = "$PREVIEW_BASE_SHA"
test "$(git -C ../Chenova-Oreach rev-parse HEAD)" = "$GITHUB_SHA"
git -C .. add -- Chenova-Oreach
git -C .. -c user.name='UI parity CI' -c user.email='ui-parity-ci@users.noreply.github.com' \
  commit --no-gpg-sign -m 'Bind preview to the source commit under review'
python3 -B scripts/reference_snapshot.py
mkdir -p build/diagnostics
PYTHONPATH=scripts python3 -B - <<'PY'
import json
from pathlib import Path
from verify_contract import source_snapshot, verify_clean_tree

source = Path('../Chenova-Oreach').resolve()
verify_clean_tree(source)
Path('build/diagnostics/shared-source-before.json').write_text(
    json.dumps(source_snapshot(source), indent=2) + '\n', encoding='utf-8')
PY
python3 -B scripts/prepare.py
python3 -B ../Chenova-Oreach/.github/ui-parity/install-fixtures.py
cp ../Chenova-Oreach/.github/ui-parity/*.mjs qa/
