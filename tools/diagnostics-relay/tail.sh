#!/usr/bin/env bash
# Prints a live diagnostics session as lines, polling the relay every 2 seconds (README.md).
#   ONDO_RELAY    the relay's address, e.g. https://ondo-diagnostics-relay.<subdomain>.workers.dev
#   ONDO_SESSION  the session code shown on the TV (Settings, Diagnostics)
#   ONDO_READ_KEY the relay's READ_KEY
#   ONDO_AFTER    optional: start after this event number (default 0, the whole session)
# Needs curl and jq. Ctrl-C stops.
set -euo pipefail
: "${ONDO_RELAY:?set ONDO_RELAY to the relay address}"
: "${ONDO_SESSION:?set ONDO_SESSION to the session code}"
: "${ONDO_READ_KEY:?set ONDO_READ_KEY to the read key}"
command -v jq >/dev/null || { echo "tail.sh needs jq" >&2; exit 1; }
relay="${ONDO_RELAY%/}"
after="${ONDO_AFTER:-0}"
while true; do
  # The key goes in a header read from stdin, never on the command line (where `ps` would show it).
  if page=$(printf 'header = "Authorization: Bearer %s"\n' "$ONDO_READ_KEY" |
      curl --silent --show-error --fail --max-time 15 --config - "$relay/v1/$ONDO_SESSION/events?after=$after"); then
    printf '%s' "$page" | jq -r '.events[] |
      "\(.seq | tostring | (" " * (6 - length)) + .)  \(((.t // 0) / 1000 * 10 | floor) / 10 | tostring)s  \(.type)  " +
      (del(.seq, .rx, .t, .type) | to_entries | map("\(.key)=\(.value | if type == "object" or type == "array" then tojson else tostring end)") | join(" "))'
    after=$(printf '%s' "$page" | jq -r '.last')
    more=$(printf '%s' "$page" | jq -r '.more')
    [ "$more" = "true" ] && continue
  else
    echo "-- relay unreachable or key refused, retrying" >&2
    sleep 3
  fi
  sleep 2
done
