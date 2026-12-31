#!/usr/bin/env bash
# Makes a diagnostics code for one viewer (README.md): six digits, valid 10 minutes, once. The viewer types it in
# Settings, Diagnostics, Live diagnostics; their device then shows its session code, to follow with tail.sh.
#   ONDO_RELAY    the relay's address, e.g. https://ondo-diagnostics-relay.<subdomain>.workers.dev
#   ONDO_READ_KEY the relay's READ_KEY
# Needs curl and jq.
set -euo pipefail
: "${ONDO_RELAY:?set ONDO_RELAY to the relay address}"
: "${ONDO_READ_KEY:?set ONDO_READ_KEY to the read key}"
command -v jq >/dev/null || { echo "code.sh needs jq" >&2; exit 1; }
# The key goes in a header read from stdin, never on the command line (where `ps` would show it).
made=$(printf 'header = "Authorization: Bearer %s"\n' "$ONDO_READ_KEY" |
  curl --silent --show-error --fail --max-time 15 --config - -X POST "${ONDO_RELAY%/}/v1/codes")
printf '%s' "$made" | jq -r '"Code \(.code), valid until \(.expiresAt) (once)"'
