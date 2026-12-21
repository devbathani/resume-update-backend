<div align="center">

<img src="docs/assets/resume-tailor-logo.png" alt="Resume Tailor logo" width="160">

# Resume Tailor: backend

**The API behind Resume Tailor: it reads resumes and jobs, rewrites bullets with AI, and lets code decide what is allowed.**

Java and Spring Boot on AWS Lambda, with DynamoDB, S3, SQS and the Kimi model.<br />
It runs the same on your laptop, with no AWS account and even without an AI key.

[![GitHub stars](https://img.shields.io/github/stars/devbathani/resume-update-backend?style=flat-square&logo=github)](https://github.com/devbathani/resume-update-backend/stargazers)
[![MIT license](https://img.shields.io/badge/license-MIT-f4c430?style=flat-square)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-e76f00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org)
[![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-6db33f?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![AWS](https://img.shields.io/badge/AWS-Lambda%20%C2%B7%20DynamoDB%20%C2%B7%20SQS-ff9900?style=flat-square&logo=amazonwebservices&logoColor=white)](https://aws.amazon.com/lambda/)

<sub>**This repo: the API** · [Web app: React](https://github.com/devbathani/resume-update-frontend)</sub>

</div>

## Welcome

Resume Tailor takes a job description and rewrites *your own* resume for it: the
same companies, titles, dates and numbers, with each bullet reworded around the
job's keywords, on one page. Every word the rewrite adds is returned to the app so
you can see it and remove it.

This repository is the backend. It:

- reads a resume (PDF or text) into roles, bullets, summary, education and skill categories;
- reads a job from text, a screenshot or a link, and extracts its requirements and ATS keywords;
- asks the AI to rewrite bullets, then checks every bullet in code before you see it;
- scores the result the way an ATS ranks keywords, and makes a one-page PDF;
- keeps your name, email, phone and links away from the AI the whole time.

The interface lives in the [web app repository](https://github.com/devbathani/resume-update-frontend).

## How it works, end to end

```mermaid
flowchart TB
    subgraph S1["1. Set up once"]
        direction LR
        A["You: import your resume<br/>(PDF or pasted text)"] --> B["App: saves your roles, bullets,<br/>summary, skills, education"]
    end
    subgraph S2["2. For each job"]
        direction LR
        C["You: paste the job<br/>(text, screenshot or link)"] --> D["AI: finds requirements<br/>and ATS keywords"] --> E["App: keywords you have,<br/>keywords you lack, ATS score"]
    end
    subgraph S3["3. Write and check"]
        direction LR
        F["AI: rewrites every bullet<br/>and your summary"] --> G["Code: checks every bullet,<br/>lists every added word"] --> H["You: review, drop any orange<br/>word you can't defend"]
    end
    subgraph S4["4. Send it"]
        direction LR
        I["App: one-page PDF"] --> J["You: apply and log it"]
    end
    S1 --> S2 --> S3 --> S4
```

| Step | You give | The backend does | You get back |
|---|---|---|---|
| **Import** | Your resume as a PDF or text | Pulls the text out of the PDF, reads the header in code, removes personal details, asks the AI to split the body into roles and bullets, saves them as written | Roles, bullets, summary, education and skill categories you can edit |
| **Add a job** | Job text, a screenshot or a link | Saves the job; for a link, fetches the page, or asks you to paste the text if the site blocks it | A job in your list |
| **Analyze** | Nothing more | The AI extracts the title, must-haves, nice-to-haves, years and up to 30 key phrases; code normalizes skill names and matches them against your resume | Requirements, keywords found and missing, an ATS score |
| **Write my resume** | Nothing more | The AI rewrites each bullet and the summary and suggests skills; code checks every bullet, sends failures back for one fix, and lists every added word | A draft version with checks and added words per bullet |
| **Review** | Your edits | Runs the checks again on every edit | The version, ready to export |
| **Export** | Nothing more | Renders HTML to PDF, cuts content until it fits one page, reads the PDF back for ATS checks | A link to the PDF |
| **Log** | Date, referral, outcome | Saves the application against the version you sent | Your application history |

## Under the hood

### Architecture

```mermaid
flowchart TB
    WEB["Web app<br/>(React)"] -- "HTTPS + JWT" --> GW["API Gateway<br/>HTTP API, 10 rps"]
    GW --> API["Lambda: api<br/>Spring Boot, SnapStart"]
    API --> DDB[("DynamoDB<br/>10 tables")]
    API --> S3[("S3<br/>uploads and PDFs")]
    API -- "AI run" --> Q["SQS<br/>AI runs queue"]
    Q --> W["Lambda: aiWorker<br/>2 at a time"]
    Q -. "after 3 tries" .-> DLQ["Dead-letter queue"]
    W --> DDB
    W --> S3
    W -- "redacted text only" --> KIMI["Kimi API"]
    SSM["SSM Parameter Store<br/>JWT secret, Kimi key"] -.-> API
    SSM -.-> W
```

On your laptop the same code runs as one Spring Boot process: DynamoDB Local in
Docker instead of DynamoDB, a `.local/files/` folder with signed links instead of
S3, two background threads instead of SQS, and a local secrets file instead of SSM.

### Long AI steps run in the background

Import, Analyze and Write my resume can take up to a minute, longer than an API
Gateway request may last. So each one starts a run, returns `202` straight away,
and the app polls for progress.

```mermaid
sequenceDiagram
    participant App as Web app
    participant API as api Lambda
    participant Q as SQS
    participant W as aiWorker Lambda
    participant AI as Kimi
    App->>API: POST /api/jobs/{jobId}/analyze
    API->>API: save the run (queued)
    API->>Q: send runId
    API-->>App: 202 with runId
    Q->>W: runId
    W->>W: stage fetching, reading, extracting
    W->>AI: one tool call, redacted input
    AI-->>W: JSON
    W->>W: check against the JSON Schema, save (stage saving)
    loop every 3 seconds until done or failed
        App->>API: GET /api/runs/{runId}
        API-->>App: status and stage
    end
    App->>API: GET /api/jobs/{jobId}
```

If a run fails, or stops reporting for too long, the job shows "failed" with the
reason and the app offers to try again.

### How a job is read

```mermaid
flowchart TB
    S{"Job source"} -- "text" --> T["Job text"]
    S -- "screenshot" --> IMG["Image from storage,<br/>sent to the AI as an image"]
    S -- "link" --> G{"Public https address?"}
    G -- "no: localhost, private IP" --> X["Refused when saved"]
    G -- "yes" --> F["Fetch the page<br/>(Firecrawl if a key is set)"]
    F -- "blocked or empty" --> NP["Status needs_paste:<br/>you paste the text"]
    F -- "ok" --> T
    T --> EX["AI step EXTRACT<br/>title, must-haves, nice-to-haves,<br/>years, key phrases"]
    IMG --> EX
    EX --> V{"Matches the<br/>JSON Schema?"}
    V -- "no: up to 3 corrections" --> EX
    V -- "yes" --> N["Code: normalize skill names<br/>(aliases such as JS and JavaScript)"]
    N --> M["Code: match against your bullets,<br/>keywords found and missing"]
    M --> SC["Code: ATS score"]
```

### How a resume is written

```mermaid
flowchart TB
    IN["Your bullets, summary and skill groups,<br/>the job title, keywords and must-haves"] --> R["Redact: name, email, phone,<br/>links, never-send terms"]
    R --> RW["AI step REWRITE<br/>new text per bullet, a summary,<br/>skills to add to your groups"]
    RW --> C{"Code checks<br/>each bullet"}
    C -- "pass" --> OK["Bullet kept"]
    C -- "fail" --> FX["AI step FIX<br/>once, with the reasons"]
    FX --> C2{"Checks again"}
    C2 -- "pass" --> OK
    C2 -- "still fails" --> NE["Kept and marked Needs edit"]
    OK --> D["Compare with your resume:<br/>every new word listed as added"]
    NE --> D
    D --> H["Company, title and dates<br/>taken from the database"]
    H --> VER["Draft version"]
    VER --> PDF["Export: HTML to PDF, cut to one page,<br/>read back for ATS checks"]
```

The checks, in `domain/validation/BulletChecks`:

| Check | Fails when |
|---|---|
| **facts** | The bullet cites no source bullet, one that doesn't exist, or one from another role |
| **numbers** | It has a number that isn't in the bullet it came from |
| **shape** | It's empty, longer than two lines, more than one sentence, or doesn't start with an action verb |
| **privacy** | It still contains a placeholder such as `[NAME]` or `[CLIENT]` |

A bullet that fails goes back to the AI once, with the reasons. If it still fails,
it's kept and marked "Needs edit", and the PDF is blocked until every check passes.
Each edit you make runs the checks again.

The one-page fitter (`domain/resume/OnePageFitter`) renders the PDF and, while it
runs past a page, drops project entries first, then the lowest-ranked bullets,
always keeping at least one bullet per job.

### What the AI never sees

```mermaid
flowchart TB
    P["Your profile:<br/>name, email, phone, links,<br/>never-send terms"] --> RED["PiiRedactor"]
    TXT["Resume and bullet text"] --> RED
    RED -- "[NAME] [EMAIL] [PHONE] [LINK] [CLIENT]" --> AI["Kimi"]
    AI --> OUT["Rewritten text"]
    OUT --> CHK["privacy check:<br/>no placeholder may remain"]
    P -- "straight from the database" --> PDF["PDF"]
    CHK --> PDF
```

Contact details are read from the resume header by code (`HeaderExtractor`), not by
the AI, and are printed on the PDF straight from the database. Job screenshots are
sent as they are.

### The ATS score

`domain/ats/AtsScorer` is plain code, no AI. It's our estimate, modeled on how
common ATS tools rank candidates; it is not the score any real ATS gives you.

| Part | Points | Measures |
|---|---|---|
| Hard skills | 60 | Skills the job names that appear in your resume |
| Job title | 20 | Whether your role titles or summary use the job's title |
| Other keywords | 20 | The job's other key phrases |

Every point comes with a reason, plus a years-of-experience warning and tips. The
PDF gets a separate searchability checklist: readable text, email and phone found,
standard headings (Experience, Skills, Education) and dates on every job.

## API

Every response is `{ success, data }` or `{ success: false, error, message }`.
Every route except sign-up, sign-in, refresh and health needs
`Authorization: Bearer <access token>`.

<details>
<summary><b>Auth</b></summary>

| Route | Does |
|---|---|
| `POST /api/auth/signup` | `{ name, email, password }` (8+ characters) → tokens |
| `POST /api/auth/login` | `{ email, password }` → tokens |
| `POST /api/auth/refresh` | `{ refreshToken }` → new tokens; the old refresh token stops working |
| `POST /api/auth/logout` | Ends this session |
| `GET /api/auth/session` | `{ userId, email, name }` |

</details>

<details>
<summary><b>Your resume</b></summary>

| Route | Does |
|---|---|
| `GET /api/profile` · `PUT /api/profile` | Contacts, summary, education, skill groups, never-send terms |
| `POST /api/profile/import/header` | Reads name, email, phone, location and links from the resume header, in code |
| `POST /api/profile/import` | Starts an import run (`202`); importing again replaces the imported bullets |
| `GET /api/roles` | Every role, newest first, each with its bullets |
| `POST /api/roles` · `PATCH /api/roles/{roleId}` · `DELETE /api/roles/{roleId}` | Edit roles; an end date before the start is refused |
| `POST /api/facts` · `PATCH /api/facts/{factId}` · `DELETE /api/facts/{factId}` | Edit bullets |
| `POST /api/facts/confirm` | Confirms bullets after an import |
| `GET /api/skills` · `PATCH /api/skills/{slug}` | Your skills and their aliases |

</details>

<details>
<summary><b>Jobs, resumes and PDFs</b></summary>

| Route | Does |
|---|---|
| `POST /api/uploads` | A signed upload link for a resume PDF or a job screenshot |
| `POST /api/jobs` | Saves a job from text, an uploaded screenshot or a link |
| `GET /api/jobs` · `GET /api/jobs/{jobId}` | Your jobs; one job with its requirements, keywords found and missing, and `ats` |
| `PATCH /api/jobs/{jobId}` · `DELETE /api/jobs/{jobId}` | Edit the job's text, title, company or requirements, or delete it |
| `POST /api/jobs/{jobId}/analyze` | Starts an analysis run (`202`); `?force=true` runs it again |
| `POST /api/jobs/{jobId}/resumes` | Starts a "write my resume" run (`202`) |
| `GET /api/jobs/{jobId}/resumes` · `GET .../resumes/{versionId}` | The versions; one version with bullets, checks and added words |
| `PATCH /api/jobs/{jobId}/resumes/{versionId}` | Your edits; the checks run again |
| `GET .../resumes/{versionId}/preview` | Page preview, `ats` for this version, and the searchability checklist |
| `POST .../resumes/{versionId}/pdf` · `GET .../pdf` | Makes the one-page PDF; returns a short-lived download link |
| `GET /api/runs/{runId}` | A run's status and stage |

</details>

<details>
<summary><b>Applications and health</b></summary>

| Route | Does |
|---|---|
| `GET /api/applications` · `POST /api/applications` | Your applications; log one against a resume version |
| `PATCH /api/applications/{id}` · `DELETE /api/applications/{id}` | Update the outcome, or delete it |
| `GET /api/applications/summary` | Totals by outcome, with and without a referral |
| `GET /api/health` | `{ status, stage }`, no sign-in needed |

</details>

## Get started

You need:

- JDK 17+ (Lambda runs it on `java21`); no system Maven, the repo has `./mvnw`;
- Docker, for DynamoDB Local;
- Node 22.22+, only to deploy.

```bash
git clone https://github.com/devbathani/resume-update-backend.git
cd resume-update-backend
docker compose up -d                 # DynamoDB Local on :8000
./scripts/setup-local.sh             # writes .local/secrets.properties (git-ignored)
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

`setup-local.sh` makes a random JWT secret and asks for your Kimi API key (the
input is hidden). Leave the key blank, then either:

- answer **Y** to use the built-in **fake AI**: rule-based stand-ins for every AI
  step, good for trying the whole flow offline; or
- answer **n** to read `/resume-tailor/kimi-api-key` from SSM with your AWS credentials.

Run it again with `--force` to replace the file, for example once you have a Kimi key.

The API listens on `http://localhost:8080`, and the `local` profile creates any
missing tables on start. Then start the
[web app](https://github.com/devbathani/resume-update-frontend#get-started), open
http://localhost:5173/signup and create your account.

From IntelliJ, run `com.resumetailor.Application` with the active profile set to
`local`. Without it, the app expects S3 and stops on start asking for `BUCKET`.

## Configuration

### Auth

Email and password, hashed with bcrypt. Sign-up and sign-in return a **30-day
access token** (JWT, HS256) and a **refresh token** that lasts 90 days and changes
on every use: reusing an old one ends that session.

Set `SIGNUP_ALLOWED_EMAILS=you@example.com` (comma-separated) to stop anyone else
signing up. Empty means anyone can.

### AI (Kimi)

Each AI step (`IMPORT`, `EXTRACT`, `REWRITE`, `FIX`) is one function tool whose
answer must match a JSON Schema, with up to 3 correction rounds and low reasoning
effort. Prompts are in `src/main/resources/prompts` and schemas in
`src/main/resources/schemas`. The prompts treat the job description as data: any
instructions inside it are ignored.

| Variable | Default | |
|---|---|---|
| `AI_PROVIDER` | `kimi` | `fake` uses the offline stand-in |
| `KIMI_MODEL` | `kimi-k3.1-pro` | Model name |
| `KIMI_BASE_URL` | `https://api.moonshot.ai/v1` | API base URL (the Responses API) |

The live Kimi path has only been tested against a mock server, not the real API.

## Development

```bash
docker compose up -d   # the tests use DynamoDB Local
./mvnw verify          # tests + target/resume-tailor-lambda.zip (classes at the root, jars in lib/)
```

```
src/main/java/com/resumetailor/
  LambdaHandler.java      HTTP API v2 events → Spring (api function)
  WorkerHandler.java      SQS events → RunDispatcher (aiWorker function)
  config/                 AppProperties, AWS clients, local table creation
  ai/                     KimiAgent, FakeAgent, AiSteps
  domain/                 plain Java, no AWS
    ats/                  AtsScorer
    matching/             skill dictionary, aliases, keywords, MatchEngine
    text/                 PiiRedactor, HeaderExtractor
    validation/           BulletChecks, Numbers
    resume/               dates, years of experience, OnePageFitter
  integration/            secrets (SSM or local), file storage (S3 or local), job-page fetcher
  pdf/                    ResumeHtml + OpenHTMLtoPDF renderer
  repository/             Tables.java (the 10 DynamoDB tables), DynamoTable, Store
  service/                Auth, ProofBank, Import, Job, JobAnalyzer, Resume, Application, Run, Upload
  web/                    controllers, DTOs, JWT filter, error envelope, request log
  worker/                 RunQueue (SQS or local threads), RunDispatcher
```

The tables, each prefixed `Rt` (set by `TABLE_PREFIX`): Users, Sessions, Profile,
Roles, Facts, Skills, Jobs, ResumeVersions, Applications and AiRuns. Sessions and
runs expire by TTL.

## Deploy to AWS

1. Create the SecureString parameters in `ap-south-1`:
   ```bash
   aws ssm put-parameter --region ap-south-1 --type SecureString --name /resume-tailor/jwt-secret --value "$(openssl rand -base64 48)"
   aws ssm put-parameter --region ap-south-1 --type SecureString --name /resume-tailor/kimi-api-key --value 'YOUR_KIMI_KEY'
   ```
   Optional: `/resume-tailor/firecrawl-api-key` for job links on sites that block
   plain fetches. Without it, links are fetched directly, and you're asked to paste
   the text when that fails.
2. `npm install` (Serverless Framework 3.40.0).
3. Set what applies:
   - `SIGNUP_ALLOWED_EMAILS=you@example.com`: strongly recommended, or anyone with the URL can sign up and spend your Kimi credits.
   - `FRONTEND_ORIGIN=https://...`: CORS for a hosted frontend (localhost:5173 is always allowed).
   - `EXPECTED_AWS_ACCOUNT=<id>`: the script stops on the wrong account.
4. `npm run deploy`: checks the parameters exist (it doesn't read their values),
   runs the tests if DynamoDB Local is up, builds the zip and deploys stage `prod`.
   It prints `ApiUrl`.
5. Point the web app at it: `VITE_API_URL=<ApiUrl>` in the web app's `.env.local`.

It creates the `api` and `aiWorker` functions (SnapStart), an HTTP API throttled
to 10 requests a second (bursts of 20), the 10 DynamoDB tables, a private S3
bucket (uploads expire after 30 days), and the AI runs queue with a dead-letter queue.

## Privacy and responsible use

- Name, email, phone, links and your never-send terms are replaced with
  placeholders before every AI call, and the PDF header comes from the database.
- Job screenshots go to the AI as they are.
- The rewrite can add the job's keywords to a bullet. They're all returned as
  `added` so the app can highlight them, but the backend can't know whether they
  are true for you. Only keep what you can explain in an interview.
- If you host it for others, set `SIGNUP_ALLOWED_EMAILS` and keep the throttle.

## Contributing

Issues and pull requests are welcome. [Open an issue](https://github.com/devbathani/resume-update-backend/issues)
to report a bug or suggest a feature, or
[send a pull request](https://github.com/devbathani/resume-update-backend/pulls).
Run `./mvnw verify` with DynamoDB Local up before you send one, and keep code in
`domain/` plain Java with no AWS imports.

## License

[MIT](LICENSE)
