# Resume Tailor backend

Spring Boot 4 API on AWS Lambda (SnapStart), DynamoDB, S3 and an SQS worker for AI runs. Design: `../resume-update/TECHNICAL_PLAN.md` §2–§9.

## Requirements
- JDK 17+ (Lambda runs it on `java21`)
- Docker (for DynamoDB Local)
- Node 22.22+ (only for the Serverless Framework when deploying)

No system Maven needed: use `./mvnw`.

## Run locally
```bash
docker compose up -d                 # DynamoDB Local on :8000
./scripts/setup-local.sh             # writes .local/secrets.properties (git-ignored)
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```
`setup-local.sh` creates a random JWT secret and asks for your Kimi API key (hidden input). Leave the key blank to either:
- use the built-in **fake AI** (answer Y): rule-based stand-ins for every AI step, good for trying the whole flow offline, or
- let the app read `/resume-tailor/kimi-api-key` from SSM with your AWS credentials (answer n).

Run it again with `--force` to replace the file, e.g. once you have a Kimi key.

The API listens on `http://localhost:8080`. On start the `local` profile creates any missing `Rt*` tables. Locally, uploads and PDFs go to `.local/files/` through signed `/api/files/...` links instead of S3, and AI runs execute on two background threads instead of SQS.

Then start the frontend (`../resume-update`, `npm run dev`), open http://localhost:5173/signup and create your account.

## Auth
Email + password. Sign-up and sign-in return a **30-day access token** (JWT, HS256) and a **refresh token** that lasts 90 days and rotates on every use: the old one stops working, and reusing it ends that session. The frontend refreshes on its own when the access token is rejected.

| Route | Does |
|---|---|
| `POST /api/auth/signup` | `{ name, email, password }` (8+ characters) → tokens |
| `POST /api/auth/login` | `{ email, password }` → tokens |
| `POST /api/auth/refresh` | `{ refreshToken }` → new tokens |
| `POST /api/auth/logout` | Ends this session |
| `GET /api/auth/session` | `{ userId, email, name }` |

Set `SIGNUP_ALLOWED_EMAILS=you@example.com` (comma-separated) to stop anyone else signing up. Empty means open sign-up.

## AI (Kimi)
Same client pattern and model as govyrl-backend: `kimi-k3.1-pro` on `https://api.moonshot.ai/v1/responses`, low reasoning effort, one function tool per step, and the reply checked against a JSON schema with up to 3 correction rounds. Override with `KIMI_MODEL` / `KIMI_BASE_URL`; `AI_PROVIDER=fake` switches to the offline stand-in. Name, email, phone, links and your "never send" terms are replaced with tokens before every call.

The live Kimi path has only been tested against a mock server, not the real API.

## Flow
Import reads your resume as written: roles, bullets, summary, education and skill categories in their order. Re-importing replaces the imported bullets. Analyze extracts the job's requirements and up to 30 ATS keywords; the job view lists which keywords your resume already has (`keywordsFound`) and which it doesn't (`keywordsMissing`). Generate rewrites each bullet in place, writes a summary and may append JD skills to your existing categories. Every word that the rewrite adds and your resume never had is returned in `added` (bullets, skill groups) or `summaryAdded`, for the UI to highlight. `GET /api/jobs/{jobId}` returns `ats` (the imported resume scored against the job) and the preview returns `ats` for the printed version plus a `searchability` checklist read back from the PDF; `domain/ats/AtsScorer` is pure code, no AI (plan §12). Code still blocks invented numbers and bullets that cite no bullet of their role; company, title and dates always come from the database.

## Test and build
```bash
docker compose up -d   # the tests use DynamoDB Local
./mvnw verify          # 28 tests + target/resume-tailor-lambda.zip (classes at the root, jars in lib/)
```

## Layout
```
src/main/java/com/resumetailor/
  LambdaHandler.java      HTTP API v2 events → Spring (api function)
  WorkerHandler.java      SQS events → RunDispatcher (aiWorker function)
  config/                 AppProperties, AWS clients, local table creation
  ai/                     KimiAgent, FakeAgent, AiSteps (prompts in resources/prompts, schemas in resources/schemas)
  domain/                 plain Java, no AWS: ATS score, skill aliases and keywords, PII redaction, dates, checks, one-page fitting
  integration/            secrets (SSM or local), file storage (S3 or local), job-page fetcher
  pdf/                    ResumeHtml + OpenHTMLtoPDF renderer
  repository/             Tables.java (the 10 DynamoDB tables), DynamoTable, Store
  service/                Auth, ProofBank, Import, Job, JobAnalyzer, Resume, Application, Run, Upload
  web/                    controllers, DTOs, JWT filter, error envelope
  worker/                 RunQueue (SQS or local threads), RunDispatcher
```
Every response uses `{ success, data }` or `{ success: false, error, message }`.

## Deploy
1. Create the SecureString parameters in `ap-south-1`:
   ```bash
   aws ssm put-parameter --region ap-south-1 --type SecureString --name /resume-tailor/jwt-secret --value "$(openssl rand -base64 48)"
   aws ssm put-parameter --region ap-south-1 --type SecureString --name /resume-tailor/kimi-api-key --value 'YOUR_KIMI_KEY'
   ```
   Optional: `/resume-tailor/firecrawl-api-key` for job links on sites that block plain fetches. Without it, links are fetched directly, and you're asked to paste the text when that fails.
2. `npm install` (Serverless Framework 3.40.0)
3. Set what applies:
   - `SIGNUP_ALLOWED_EMAILS=you@example.com`: strongly recommended, or anyone with the URL can sign up and spend your Kimi credits.
   - `FRONTEND_ORIGIN=https://...`: CORS for a hosted frontend (localhost:5173 is always allowed).
   - `EXPECTED_AWS_ACCOUNT=<id>`: the script stops on the wrong account.
4. `npm run deploy`: checks the parameters exist (it doesn't read their values), runs the tests if DynamoDB Local is up, builds the zip and deploys stage `prod`. It prints `ApiUrl`.
5. Point the frontend at it: `VITE_API_URL=<ApiUrl>` in `../resume-update/.env.local`.

What it creates: the `api` and `aiWorker` functions (SnapStart), an HTTP API throttled to 10 rps (burst 20), 10 DynamoDB tables (`Rt*`; sessions and runs expire by TTL), a private S3 bucket (uploads expire after 30 days), and the AI runs queue with a dead-letter queue.
