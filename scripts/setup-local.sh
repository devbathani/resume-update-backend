#!/usr/bin/env bash
# Creates .local/secrets.properties for the `local` profile (git-ignored):
#   - a random JWT secret
#   - your Kimi API key, if you paste one (hidden input). Leave it blank to use the built-in fake AI,
#     or to let the app read /resume-tailor/kimi-api-key from SSM with your AWS credentials.
set -euo pipefail
cd "$(dirname "$0")/.."

mkdir -p .local
if [[ -f .local/secrets.properties && "${1:-}" != "--force" ]]; then
  echo ".local/secrets.properties already exists. Re-run with --force to replace it."
  exit 0
fi

read -r -s -p "Kimi API key (blank = fake AI or SSM): " kimi; echo
read -r -p "Use the fake AI when no key is found? [Y/n] " fake; echo
jwt_secret=$(openssl rand -base64 48 | tr -d '\n')

umask 077
{
  echo "app.secrets.local.jwt-secret=${jwt_secret}"
  if [[ -n "$kimi" ]]; then
    echo "app.secrets.local.kimi-api-key=${kimi}"
  elif [[ "${fake:-Y}" != "n" && "${fake:-Y}" != "N" ]]; then
    echo "app.ai.provider=fake"
  fi
} > .local/secrets.properties
echo "Wrote .local/secrets.properties (git-ignored)."
