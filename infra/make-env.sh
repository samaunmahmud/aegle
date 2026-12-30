#!/usr/bin/env bash
# Writes .env from .env.example with a fresh random value for every secret.
# Refuses to replace an existing .env: losing AEGLE_PHI_ENC_KEY makes stored identifiers unreadable.
#
# Usage: infra/make-env.sh
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ -e .env ]]; then
    echo ".env already exists; left alone."
    exit 0
fi

umask 077   # only the owner may read the secrets
while IFS= read -r line; do
    case $line in
        AEGLE_*=) echo "$line$(openssl rand -base64 32)" ;;      # these must be 32 bytes, base64
        *=change-me*) echo "${line%%=*}=$(openssl rand -hex 16)" ;;   # hex needs no quoting in a shell or JSON
        *) echo "$line" ;;
    esac
done < .env.example > .env
echo "Wrote .env with random secrets."
