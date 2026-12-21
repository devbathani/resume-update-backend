#!/usr/bin/env bash
# Deploys production. Adapted from govyrl-backend/scripts/deploy.sh, without the ECR image step:
# SnapStart needs a zip on the managed java21 runtime.
#
#   npm run deploy                       # default AWS profile
#   npm run deploy -- --profile NAME     # another profile
#   EXPECTED_AWS_ACCOUNT=123456789012 SIGNUP_ALLOWED_EMAILS=you@example.com npm run deploy
set -euo pipefail
cd "$(dirname "$0")/.."

PROFILE_ARGS=()
if [[ "${1:-}" == "--profile" && -n "${2:-}" ]]; then
  export AWS_PROFILE="$2"
  PROFILE_ARGS=(--aws-profile "$2")
fi
REGION=ap-south-1

echo "1/5 Checking AWS identity"
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
if [[ -n "${EXPECTED_AWS_ACCOUNT:-}" && "$ACCOUNT" != "$EXPECTED_AWS_ACCOUNT" ]]; then
  echo "Signed in to account $ACCOUNT, expected $EXPECTED_AWS_ACCOUNT. Stopping."; exit 1
fi
echo "    account $ACCOUNT"

echo "2/5 Checking SSM parameters (names only, values are not read)"
for name in jwt-secret kimi-api-key; do
  aws ssm describe-parameters --region "$REGION" \
    --parameter-filters "Key=Name,Values=/resume-tailor/$name" --query 'Parameters[0].Name' --output text | grep -q resume-tailor \
    || { echo "Missing SSM parameter /resume-tailor/$name (see README)."; exit 1; }
done
if [[ -z "${SIGNUP_ALLOWED_EMAILS:-}" ]]; then
  echo "    Warning: SIGNUP_ALLOWED_EMAILS is empty, so anyone with the API URL can sign up and use your Kimi key."
fi

echo "3/5 Building the Lambda zip"
if curl -s -o /dev/null --max-time 2 http://localhost:8000; then
  ./mvnw -q -B verify
else
  echo "    DynamoDB Local is not running, so tests are skipped (start it with: docker compose up -d)."
  ./mvnw -q -B package -DskipTests
fi

echo "4/5 Checking the zip"
test -f target/resume-tailor-lambda.zip || { echo "target/resume-tailor-lambda.zip was not built."; exit 1; }

echo "5/5 Deploying with Serverless"
npx serverless deploy --stage prod --region "$REGION" "${PROFILE_ARGS[@]}"
