# Meridian · AI Course Registration Agent

Meridian is a browser workspace for graduate course registration. Students can explore the catalog, ask for course matches, check a plan, confirm enrollment, and track decisions. Staff use the same workspace for scoped reviews, policy versions, capacity changes, and audit history. The Java 17+ service uses synthetic data in embedded H2 (or PostgreSQL when hosted) and loads 17 default policies from an ANTLR 4 rule file.

![Meridian student dashboard with registration summary, recommended courses, and current enrollments](docs/dashboard.webp)

**Live site:** https://meridian-registration.vercel.app. Choose a demo profile to sign in. All data is synthetic. The first page can take several seconds.

## Demo video

[![Moving preview of the Meridian demo video. Select it to open the full video.](docs/demo/preview.webp)](https://cdn.jsdelivr.net/gh/UrCoderAdil/ai-course-registration-agent@b99fdbd/docs/demo/meridian-demo.mp4)

**[Watch the full demo](https://cdn.jsdelivr.net/gh/UrCoderAdil/ai-course-registration-agent@b99fdbd/docs/demo/meridian-demo.mp4)** (5 minutes, with voiceover and captions) or [open the file](docs/demo/meridian-demo.mp4). It explains the problem, then shows course search, eligibility checks, reasons for each decision, the last-seat waitlist, AI supervisor matching, staff reviews and policy changes. The screens were recorded on a local copy, and the AI wait is shortened.

## Run locally

Install Java 17 or later and Maven 3.9+.

```sh
mvn clean verify
java -jar target/registration-agent-1.0.0.jar --demo
```

Open `http://127.0.0.1:8080` and choose the **Graduate student · S001** demo profile. Find **Machine Learning** in the catalog, add it to your course plan, check eligibility, and review the submission before confirming. Open your account menu to switch between the student and staff examples below.

The first start seeds 110 synthetic students, accounts for five demo roles, and 28 courses in two demo terms. It writes generated bearer tokens to `data/demo-tokens.json`. The data directory is ignored by Git. Start the JAR without `--demo` to use bearer-token sign-in only. The service binds to the local machine in both modes.

### Match a thesis with a supervisor

Students can open **Thesis supervisor**, enter a thesis title and description, and get one recommended supervisor with the reasoning and a score for every available supervisor. The comparison runs on a language model through [OpenRouter](https://openrouter.ai), so it needs an API key.

1. Copy `.env.example` to `.env` in the folder you start the JAR from. Git ignores `.env`.
2. Create a key at `https://openrouter.ai/settings/keys` and paste it after `OPENROUTER_API_KEY=`.
3. Restart the server.

The default models are free. A free OpenRouter account gets 50 free-model requests a day, and free models are sometimes busy. A match usually takes about a minute. Most free providers may store what they receive and train on it, so they only work with `OPENROUTER_DATA_COLLECTION=allow`. The page then warns students. If you add credits, set `OPENROUTER_MODEL=anthropic/claude-sonnet-5.6` and `OPENROUTER_DATA_COLLECTION=deny`.

Without a key the rest of the workspace runs normally and the page says that matching is off.

The 12 supervisors are synthetic. Edit [supervisors.json](src/main/resources/supervisors.json) and rebuild, or point `REGISTRATION_SUPERVISORS` at your own file in the same format. The directory reloads on every start. Only supervisors with `accepting: true` and an open place are compared.

OpenRouter receives the thesis title, the description and the supervisor profiles. It does not receive the student's ID, grades or registrations. The server rejects an answer that skips a supervisor, scores one twice, or selects anyone but a top scorer. It retries once, then reports an error.

### Call the REST API directly

Use PowerShell 7 for these examples.

```powershell
$base = 'http://127.0.0.1:8080'
$tokens = Get-Content data/demo-tokens.json -Raw | ConvertFrom-Json
$headers = @{ Authorization = "Bearer $($tokens.S001)" }
$request = @{ term = 'DEMO'; offerings = @('CS545'); allOrNone = $false } | ConvertTo-Json

Invoke-RestMethod "$base/api/courses?q=machine%20learning" -Headers $headers
Invoke-RestMethod "$base/api/check" -Method Post -Headers $headers -ContentType 'application/json' -Body $request
$preview = Invoke-RestMethod "$base/api/registration/preview" -Method Post -Headers $headers -ContentType 'application/json' -Body $request
$preview.decisions | ConvertTo-Json -Depth 8
```

After reviewing the displayed sections and decisions, run the confirmation command within five minutes. It reserves any approved seats and returns their registration IDs.

```powershell
$confirmation = @{ confirmed = $true; confirmationToken = $preview.confirmationToken } | ConvertTo-Json
Invoke-RestMethod "$base/api/registration/confirm" -Method Post -Headers $headers -ContentType 'application/json' -Body $confirmation
Invoke-RestMethod "$base/api/status?term=DEMO" -Headers $headers | ConvertTo-Json -Depth 12
```

### Try with different accounts

| Account | Scenario |
| --- | --- |
| S001 | Three seats initially open for Machine Learning (CS545). An approval increases this student's term load from six to nine credits. |
| S003 and S004 | Compete for the last seat in Distributed Systems (CS530). Withdraw the approved registration to promote the first eligible waitlisted student. |
| S014 | Check Advanced Artificial Intelligence (CS560) for a missing prerequisite and active hold. A blocking hold also means the alternatives list is empty. |
| S003 and A002 | Submit Data Ethics (DS575) as S003. Use A002 to see the instructor consent task and approve with a written justification. |
| B001, A001, D001, X001 | Branch Officer, Advisor, Department Admin and System Admin. Switch bearer tokens to see the permission matrix in action. |

Use a fresh database to replay these scenarios. Stop the running server, then run `java -jar target/registration-agent-1.0.0.jar --reseed`. This resets the synthetic local database, clears its audit history, rotates its tokens, and reopens the demo windows. [PowerShell reseed script](scripts/reseed.ps1)

## Host it online

The `Dockerfile` builds the server and `vercel.json` runs it as a container on Vercel, whose container support is in beta. Any container host works.

1. Add a PostgreSQL database and set `DATABASE_URL`. Hosts can run several copies of the server and discard their disks. Without a shared database, each copy has its own data and visitors can see different results.
2. Set `REGISTRATION_TOKEN_SECRET` to a long random value. Every copy derives the same demo account tokens from it.
3. Set `OPENROUTER_API_KEY` and `OPENROUTER_DATA_COLLECTION` as private environment variables to turn on supervisor matching.
4. Run `vercel deploy --prod`.

The container sets `REGISTRATION_PUBLIC=true`, which listens on every network interface and lets anyone sign in as any demo account, staff included. Use it only with synthetic data. All visitors share the OpenRouter key's daily limit.

## REST API

Send `Authorization: Bearer <demo token>` and use `Content-Type: application/json` on POST requests. `term` defaults to `DEMO` where documented below. A student defaults to their own account. Staff supply `student` where the role permits it.

| Method and path | Parameters or JSON body |
| --- | --- |
| GET /health | Public health status |
| GET /api/session, /api/terms | Current principal and available terms |
| GET /api/courses | `term`, `q`, `credits`, `day` (e.g. MON), `after`/`before` in minutes since midnight, `instructor`, `department`, `limit` |
| GET /api/catalog | Same filters as courses, plus `offset`. Returns a page and the total result count. |
| GET /api/offerings | `term` and comma-separated section `ids`. Returns section details by ID. |
| POST /api/agent/resolve | `text`, `term`. Returns catalog matches, a confirmation requirement for fuzzy matches, or a no-match result. |
| GET /api/supervisors | Students only. Supervisor directory, your ten latest matches, and whether matching is configured. |
| POST /api/supervisors/match | Students only. `title` (5 to 200 characters), `description` (40 to 4,000). Returns the selected supervisor, `reasoning` and a `ranking` of all available supervisors. |
| POST /api/check | `term`, `offerings` (course codes or section IDs), `student`, `allOrNone`. Evaluates and logs the result without changing enrollment. |
| POST /api/registration/preview | Same request as check. Returns canonical section IDs, decisions and a single-use token. |
| POST /api/registration/confirm | `confirmationToken`, `confirmed: true`. Rechecks the request in the transaction before committing. |
| POST /api/withdrawal/preview | `registration`. Previews releasing the enrollment or removing the waitlist/review item. |
| POST /api/withdrawal/confirm | `confirmationToken`, `confirmed: true`. Reports any promotions as a count. |
| GET /api/recommend | `term`, `student`, catalog filters, `includeWeak`; default 5, maximum 20. |
| GET /api/status, /api/transcript | `student`; status also takes `term` and includes waitlist positions and notices. |
| GET /api/explain, /api/audit | `decision` or `registration` for explain. Optional `student` for audit. |
| POST /api/overrides | `registration`, `justification`. Opens an exception request. |
| POST /api/overrides/approve | `registration`, `justification`. Applies an exception as a scoped Branch Officer or Department Admin. |
| GET /api/reviews | Open and closed tasks visible to the reviewer. |
| POST /api/reviews/resolve | `review`, `approve`, `justification`. |
| GET /api/rules | `department`. Lists baseline and departmental rule versions. |
| POST /api/rules | `department`, `source`. Validates the full DSL source before activation. |
| POST /api/capacity | `offering`, `capacity`. Expanding capacity can promote eligible waitlisted students. |

Errors have a stable `code`, a safe `message`, and where applicable a `field`. Invalid rules also return line and column diagnostics. Rule-based decisions include reason codes and next steps.

## Configuration

| Setting | Default and purpose |
| --- | --- |
| `REGISTRATION_PORT` | `8080`, loopback HTTP port |
| `PORT` | Used when `REGISTRATION_PORT` is not set, as hosting services do |
| `REGISTRATION_PUBLIC` | `false`. Set `true` to accept visitors from other machines. |
| `DATABASE_URL` | Optional `postgres://user:password@host/database` address. Uses PostgreSQL instead of embedded H2. |
| `REGISTRATION_TOKEN_SECRET` | Keeps demo account tokens the same across restarts and servers. Required with `DATABASE_URL`. |
| `REGISTRATION_RESET_HOURS` | Optional. A server that starts on a PostgreSQL database older than this seeds the synthetic data again. |
| `REGISTRATION_DATA` | `data`, embedded database and local demo tokens |
| `REGISTRATION_SETTINGS` | Optional override of [score and policy settings](src/main/resources/settings.properties) |
| `REGISTRATION_SCHEMA` | Optional override of [logical-to-physical bindings](src/main/resources/schema.properties) |
| `REGISTRATION_DB_ADMIN`, `REGISTRATION_DB_PASSWORD` | Embedded database bootstrap credentials. A fresh local demo defaults to H2's development account. Request transactions use a separate limited account. |
| `REGISTRATION_LLM_URL`, `REGISTRATION_LLM_MODEL`, `REGISTRATION_LLM_KEY` | Optional chat-completions endpoint, model and API key for interpreting course phrases. Only the current course request text goes to the configured endpoint. The local phrase resolver runs by default without a key. |
| `OPENROUTER_API_KEY` | Turns on supervisor matching. This and the four settings below can also go in `.env`. Environment variables win. |
| `OPENROUTER_MODEL` | Up to three OpenRouter model IDs separated by commas, tried in order. Defaults to `nvidia/nemotron-3.5-super-vl:free`, `particle-ai/particle-1:free` and `google/gemma-4-31b-it:free`. |
| `OPENROUTER_DATA_COLLECTION` | `deny`. Set `allow` to use providers that may store the thesis and train on it, which most free models require. |
| `OPENROUTER_TIMEOUT_SECONDS` | `150`, the longest wait for one answer |
| `OPENROUTER_URL` | `https://openrouter.ai/api/v1/chat/completions` |
| `REGISTRATION_SUPERVISORS` | Optional path to a replacement supervisor directory |

See the [architecture, contracts and testing notes](docs/architecture.md) for the CEP mapping. The real university authentication service and database schema were unspecified. This build uses a loopback REST service, a scoped synthetic identity store and a replaceable repository adapter.

The default policy warns below the six-credit minimum so students can enroll in stages. Set a different minimum in configuration or change the rule to a hard requirement through the department policy API.

## Semester project (CEP) additions

| Topic | Where |
| --- | --- |
| Recursive pathway planner with termination proof | `PathPlanner.java`, `PathPlannerTest` |
| Thread-safe ADT with AF, RI, checkRep | `SeatGrid.java`, `docs/adt-specifications.md` |
| Concurrent DSL-driven workers | `AgentRuntime.java`, `stream.rules`, `docs/concurrency-proof.md` |
| Bug fix sprint | `docs/bug-fix-log.md`, `docs/evidence/` |
| Test plan, UML, Git flow, peer review | `docs/test-plan.md`, `docs/uml/`, `docs/git-workflow.md`, `docs/peer-review-log.md` |
