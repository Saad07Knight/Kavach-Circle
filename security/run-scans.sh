#!/usr/bin/env bash
# Re-runs the static checks behind docs/security/SECURITY-TESTING-REPORT.md.
# Needs: semgrep (pip install semgrep), gitleaks, git, python3 with androguard (pip install androguard).
# Usage: security/run-scans.sh [path/to/SPD.apk]
set -uo pipefail
cd "$(dirname "$0")/.."
OUT=security/results
mkdir -p "$OUT"

RULES_DIR="${SEMGREP_RULES_DIR:-/tmp/semgrep-rules}"
if [ ! -d "$RULES_DIR" ]; then
  git clone --depth 1 https://github.com/semgrep/semgrep-rules "$RULES_DIR"
fi

echo "== Semgrep community rules (Kotlin, Android, secrets, GitHub Actions)"
semgrep scan --metrics=off --disable-version-check \
  --config "$RULES_DIR/kotlin" --config "$RULES_DIR/java/android" \
  --config "$RULES_DIR/generic/secrets" --config "$RULES_DIR/yaml/github-actions" \
  --config "$RULES_DIR/generic/ci" \
  --text -o "$OUT/semgrep-community.txt" . || true

echo "== Semgrep S.P.D rules"
semgrep scan --metrics=off --disable-version-check \
  --config security/semgrep/spd-rules.yml --text -o "$OUT/semgrep-spd.txt" . || true

echo "== Gitleaks (whole git history)"
gitleaks detect --source . --no-banner --report-format json --report-path "$OUT/gitleaks.json" || true

APK="${1:-}"
if [ -n "$APK" ] && [ -f "$APK" ]; then
  echo "== APK inspection: $APK"
  sha256sum "$APK" | tee "$OUT/apk-inspection.txt"
  python3 - "$APK" >> "$OUT/apk-inspection.txt" <<'PY'
import sys
from androguard.core.apk import APK
a = APK(sys.argv[1])
ns = '{http://schemas.android.com/apk/res/android}'
app = a.get_android_manifest_xml().find('application')
print("package", a.get_package(), a.get_androidversion_name())
for k in ["debuggable", "allowBackup", "usesCleartextTraffic"]:
    print(k, app.get(ns + k))
print("signing schemes v1/v2/v3:", a.is_signed_v1(), a.is_signed_v2(), a.is_signed_v3())
for c in a.get_certificates():
    print("signer:", c.subject.human_friendly)
    print("cert sha256:", c.sha256_fingerprint)
PY
  cat "$OUT/apk-inspection.txt"
fi
echo "Results are in $OUT/"
