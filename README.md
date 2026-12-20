# Meridian · AI Course Registration Agent

Meridian is a browser workspace for graduate course registration. Students can explore the catalog, ask for course matches, check a plan, confirm enrollment, and track decisions. Staff use the same workspace for scoped reviews, policy versions, capacity changes, and audit history. The Java 17+ service uses synthetic data in embedded H2 and loads 17 default policies from an ANTLR 4 rule file.

![Meridian student dashboard with registration summary, recommended courses, and current enrollments](docs/dashboard.webp)

## Run locally

Install Java 17 or later and Maven 3.9+.

```sh
mvn clean verify
java -jar target/registration-agent-1.0.0.jar --demo
```

Open `http://127.0.0.1:8080` and choose the **Graduate student · S001** demo profile. Find **Machine Learning** in the catalog, add it to your course plan, check eligibility, and review the submission before confirming. Open your account menu to switch between the student and staff examples below.

The first start seeds 110 synthetic students, accounts for five demo roles, and 28 courses in two demo terms. It writes generated bearer tokens to `data/demo-tokens.json`. The data directory is ignored by Git. Start the JAR without `--demo` to use bearer-token sign-in only. The service binds to the local machine in both modes.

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
| `REGISTRATION_DATA` | `data`, embedded database and local demo tokens |
| `REGISTRATION_SETTINGS` | Optional override of [score and policy settings](src/main/resources/settings.properties) |
| `REGISTRATION_SCHEMA` | Optional override of [logical-to-physical bindings](src/main/resources/schema.properties) |
| `REGISTRATION_DB_ADMIN`, `REGISTRATION_DB_PASSWORD` | Embedded database bootstrap credentials. A fresh local demo defaults to H2's development account. Request transactions use a separate limited account. |
| `REGISTRATION_LLM_URL`, `REGISTRATION_LLM_MODEL`, `REGISTRATION_LLM_KEY` | Optional chat-completions endpoint, model and API key for interpreting course phrases. Only the current course request text goes to the configured endpoint. The local phrase resolver runs by default without a key. |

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
