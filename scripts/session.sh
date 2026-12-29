#!/usr/bin/env bash
# Run on a trusted machine, never inside CI. The API key is not passed in argv.
set -euo pipefail
set +x
if [[ -z "${OPENAI_API_KEY:-}" ]]; then
  read -r -s -p "OpenAI API key: " OPENAI_API_KEY
  printf '\n' >&2
fi
[[ "$OPENAI_API_KEY" =~ ^[a-zA-Z0-9._-]+$ ]] || { echo 'Invalid key format' >&2; exit 1; }
printf 'Authorization: Bearer %s\n' "$OPENAI_API_KEY" |
  curl -fsS --max-time 20 --header @- --header 'Content-Type: application/json' \
    https://api.openai.com/v1/realtime/translations/client_secrets \
    --data-binary "@$(dirname "$0")/session.json" |
  jq -er '.value | select(type == "string" and startswith("ek_"))'
