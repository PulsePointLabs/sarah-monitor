#!/usr/bin/env bash
# Signs a built APK with the 2026 key plus the lineage that hands trust over from the old key (Dec 14, 2026).
# The old key (signing/sarah-monitor.jks) was public, so it can no longer sign updates on its own: the lineage turns
# off its rollback right (it can never sign an update over a phone that has the rotated build). Its other rights stay at the defaults: the Dec 14 emulator rehearsal showed Android refuses the update if the permission right is off. It still signs the v1/v2 block so Android 8 to 8.1
# installs keep working; Android 9 and up trust only the new key.
#
# Usage: sign-rotated.sh <in.apk> <out.apk>
# Needs: APKSIGNER (path to apksigner), NEW_KS (path to the 2026 keystore), NEW_KS_PASS (its password).
# The 2026 keystore and its password are never in this repo: on the PC they live in F:\SarahHome\keys, and in CI in
# the SM_KEYSTORE_B64 and SM_KEYSTORE_PASSWORD secrets.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
in="$1"; out="$2"
: "${APKSIGNER:?}" "${NEW_KS:?}" "${NEW_KS_PASS:?}"
# The certificate every release must end up signed with (SHA-256 of the 2026 key's certificate).
PINNED="0d4a0c9811a604eb878f67ec73c625cacbb6afbcaa1793ca95b460d8d9f201a3"
export OLD_KS_PASS=sarahmonitor NEW_KS_PASS
"$APKSIGNER" sign --in "$in" --out "$out" \
  --ks "$here/sarah-monitor.jks" --ks-key-alias sarahmonitor --ks-pass env:OLD_KS_PASS \
  --next-signer --ks "$NEW_KS" --ks-key-alias sarahmonitor2026 --ks-pass env:NEW_KS_PASS \
  --lineage "$here/lineage.bin" --rotation-min-sdk-version 28
"$APKSIGNER" verify --verbose --print-certs "$out" > "$out.signers.txt"
# On Android 9 and up the signer is the 2026 key (verify reports the newest signer in the lineage).
if ! grep -qi "certificate SHA-256 digest: $PINNED" "$out.signers.txt"; then
  echo "APK is not signed with the pinned 2026 certificate $PINNED" >&2
  cat "$out.signers.txt" >&2
  exit 1
fi
echo "Signed with the 2026 key (lineage from the old key): $out"
