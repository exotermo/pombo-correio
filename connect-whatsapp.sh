#!/usr/bin/env bash
# Creates a WhatsApp channel, writes the latest pairing QR to a local PNG, and
# polls until Baileys reports CONNECTED. Credentials are supplied by the shell
# and are never printed or persisted by this script.
set -euo pipefail
umask 077

CORE_URL="${MESSAGING_CORE_URL:-http://127.0.0.1:8090}"
QR_FILE="${WHATSAPP_QR_FILE:-whatsapp-qr.png}"
POLL_SECONDS="${WHATSAPP_POLL_SECONDS:-5}"

for command in curl jq base64; do
  command -v "$command" >/dev/null || { echo "missing required command: $command" >&2; exit 1; }
done

: "${CLIENT_ID:?set CLIENT_ID to the tenant clientId}"
: "${CLIENT_SECRET:?set CLIENT_SECRET to the tenant clientSecret}"

request_token() {
  curl --fail-with-body --silent --show-error \
    -X POST "$CORE_URL/oauth/token" \
    -u "$CLIENT_ID:$CLIENT_SECRET" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    -d 'grant_type=client_credentials' | jq -er '.access_token'
}

TOKEN="$(request_token)"
CHANNEL_ID="$(curl --fail-with-body --silent --show-error \
  -X POST "$CORE_URL/api/v1/channels" \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"channelType":"WHATSAPP"}' | jq -er '.id')"

echo "Channel created: $CHANNEL_ID"
echo "Waiting for the QR. Scan it in WhatsApp > Dispositivos conectados > Conectar dispositivo."

last_qr=""
while true; do
  # Tokens are short lived. Refresh them for long-running pairing attempts.
  TOKEN="$(request_token)"
  response="$(curl --fail-with-body --silent --show-error \
    "$CORE_URL/api/v1/channels/$CHANNEL_ID" \
    -H "Authorization: Bearer $TOKEN")"

  status="$(jq -er '.status' <<<"$response")"
  if [[ "$status" == "CONNECTED" ]]; then
    echo "WhatsApp connected."
    exit 0
  fi

  qr="$(jq -r '.qrCode // empty' <<<"$response")"
  if [[ -n "$qr" && "$qr" != "$last_qr" ]]; then
    encoded="${qr#data:image/png;base64,}"
    if [[ "$encoded" == "$qr" ]]; then
      echo "core returned a QR with an unexpected format" >&2
      exit 1
    fi
    printf '%s' "$encoded" | base64 -d > "$QR_FILE"
    last_qr="$qr"
    echo "New QR saved to: $QR_FILE"
    echo "Open it now with: xdg-open '$QR_FILE'"
  fi

  if [[ "$status" == "DISCONNECTED" ]]; then
    echo "Sidecar reported DISCONNECTED; waiting for its reconnect/next QR..." >&2
  fi
  sleep "$POLL_SECONDS"
done
