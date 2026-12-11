# AI Prompt and Use Record

**Tool:** Claude Code (Claude Sonnet 5.5) used as an engineering assistant for planning, implementation, testing, review and documentation of the course waitlist service.
**Privacy:** no credentials or personal data were used in prompts. Local paths are shown as placeholders.
**About the prompts:** each prompt below is the refined, structured wording of the request made at that step. The order, intent and outcomes follow the actual session. Prompt 1 in this structured form was run in plan mode, and the plan it produced is summarised. The later steps record the AI's real output and the decisions made.


## 1. Prompts, responses and decisions

### Prompt 1: requirements analysis and plan (plan mode)
> **Role:** You are a senior Java / Spring Boot engineer acting as my planning partner. This is plan mode: read-only. Produce a plan; do not write or modify any files.
>
> **Context:** I am implementing a bounded course-registration feature from a requirements document at `Downloads/MUNI GANESH_AI_Assessment.pdf` (extract text with `pdftotext -layout`). Treat the baseline as only: `pom.xml` (Spring Boot 4.2.0, Java 17, `spring-boot-starter-webmvc`), `WaitinglistApplication.java`, an empty `application.properties` and the context-load test. Ignore anything under `domain/`, `service/`, `web/`, `docs/` and any other tests or README, because that is later work and must not influence the plan.
>
> **Task:** Read the whole document first. Then produce an implementation plan for exactly the bounded feature it describes: enrollment, dropping and FIFO waitlist promotion for ONE course offering.
>
> **Constraints:** no frontend, catalog, payments, identity, multi-term, deployment or new database; no configurable policy engine; if the starter has no data model, use a minimal in-memory service; add no dependencies unless unavoidable; prerequisite and waitlist assumptions must be stated explicitly, including what happens when an ineligible learner reaches the front of the queue; no credentials or personal data in the plan.
>
> **Output:**
> 1. Requirement digest: each acceptance criterion and deliverable, one line each, with ambiguities flagged.
> 2. Starter review: what exists and what is missing.
> 3. Proposed assumptions: the prerequisite rule, and the ineligible-at-front-of-queue policy with at least two options, trade-offs and a recommendation.
> 4. Design outline: components, data model, API, invariants, concurrency approach.
> 5. Ordered work breakdown, each step with how it will be verified.
> 6. Test matrix mapping every acceptance criterion to concrete tests.
> 7. Risks, and what the AI-use record must capture.
> 8. Open decisions for me: at most five, each with options and your recommendation. Do not decide these silently.
>
> Mark clearly which statements come from the document and which are your inferences.

**Response (summary):**
- **Digest:** correctly listed AC1-AC7 and deliverables D1-D5, and flagged six ambiguities: the prerequisite is undefined, eligibility re-check at promotion, the duplicate-request response, whether a waitlisted learner can leave, whether an ineligible learner can join a full waitlist, and whether capacity is configurable.
- **Starter:** no data model, persistence, locking or test conventions, so an in-memory service is needed.
- **Assumptions:** one fixed prerequisite course. Three front-of-queue options: A skip-and-retain (recommended), B block, C skip-and-remove.
- **Design:** one service holding all state under a single lock, a thin controller, and a central exception handler. Invariants: capacity never exceeded, no learner twice, FIFO order, only eligible learners enrolled, failed requests change nothing.
- **Plan:** nine ordered steps, test matrix per acceptance criterion, risks (non-atomic check-then-act, Spring Boot 4 API drift, a stuck ineligible entry).
- **Open decisions:** skip policy, prerequisite source, duplicate response, waitlist leave, configuration style.

**Review:**
- *Accepted:* ambiguity list, invariants, single-lock concurrency, test matrix structure, risk list.
- *Overridden:* the skip policy, the prerequisite source and the waitlist exit (see the decisions table below).
- *Not followed:* "build the baseline first" and "test-first". Tests were written alongside the code.
- *Changed:* the plan's `GET /enrollment-status` became `GET /offering`, and the `completedCourses` field in the enroll body became a separate `PUT /learners/{id}`.

### Decisions taken on the plan
| # | Question | AI recommendation | **Decision** | Reason |
|---|---|---|---|---|
| 1 | Ineligible learner at front of queue | A: skip and retain | **C: skip and remove** (override) | Simpler to state and implement. No stale entries stay in the queue, and the skipped learner is reported in the drop response. Trade-off accepted: a removed learner must re-enroll and goes to the back. |
| 2 | Prerequisite data source | Completed courses in the enroll request | **In-memory learner registry** via `PUT /learners/{id}` (override) | If eligibility is fixed at join time, "ineligible at the front of the queue" can never happen and cannot be tested. A registry lets eligibility change while a learner waits. |
| 3 | Duplicate request | 409 Conflict | **409 Conflict** (accepted) | Clearer than a silent 200 and creates no new record. |
| 4 | Waitlisted learner leaving | Out of scope | **Allowed via separate `DELETE /waitlist/{id}`** (override) | Realistic behaviour. A separate endpoint keeps `DELETE /enrollments` meaning "give up a seat". |
| 5 | Configuration | `@ConfigurationProperties` | **`@Value` properties** (implementation choice, reviewed and kept) | Three values do not need a properties class. |

Also decided: a single prerequisite course is sufficient, and docs live in `docs/`.

### Prompt 2: implementation
> **Role:** You are implementing the plan as a Spring Boot / Java 17 engineer. You may create and edit files in `<project dir>`.
>
> **Decisions (final, do not revisit):** ineligible waitlisted learners are skipped and removed from the waitlist; one fixed prerequisite course; learner records in a small in-memory registry so eligibility can change while waiting; duplicate requests return 409; docs go in `docs/`.
>
> **Task:** Implement enrollment, drop with FIFO promotion, and the supporting layers for one offering.
>
> **Constraints:** no new dependencies; all state changes under one lock; failed requests must not change state; business errors carry a type that maps to an HTTP status; thin controller with no business rules; use `MockMvcBuilders.standaloneSetup` in tests to avoid Spring Boot 4 package relocation risk.
>
> **Output:** `Learner`, `LearnerRegistry`, `EnrollmentService`, `RegistrationController`, `ApiExceptionHandler`, `RegistrationException`; unit tests for available capacity, full capacity, duplicates, FIFO promotion, prerequisite failure, skipped-ineligible promotion, invalid and repeated drops; two concurrency tests; a controller test. Then run `./mvnw test` and report the result.

**Response:** created the classes and 14 tests.
**Decision:** accepted with fixes.
- *Bug caught in review:* a concurrent-drop test had wrong expected IDs (`l10..l14` instead of `l5..l9`). I re-checked the FIFO arithmetic before the first run and corrected it.
- *Tooling failure:* the first attempt to generate the files with a single large shell command failed with a quoting error and wrote nothing. It was redone with file-write tools, so no partial files existed.
- *Rejected:* Boot's `@AutoConfigureMockMvc`, in favour of standalone MockMvc.

**Files:** `domain/Learner`, `service/*`, `web/*`, `application.properties`, `EnrollmentServiceTest`, `RegistrationControllerTest`.
**Verification:** `./mvnw test`: 14 tests, 0 failures.

### Prompt 3: close the gaps
> **Role:** You are the implementer again; you may edit files.
>
> **Task:** (1) Add a generic error handler so every failure returns `{code, message}`, plus HTTP tests. (2) Add one mixed enroll/drop concurrency test and the small unit tests for constructor validation, a skipped learner re-enrolling, and a missing learner record at promotion. (3) Add `DELETE /waitlist/{id}` so a waitlisted learner can withdraw without triggering promotion.
>
> **Constraints:** keep the single-lock approach; mixed concurrency test must assert invariants at every observation, not only at the end.
>
> **Verification:** `./mvnw test` plus a real `spring-boot:run` session.

**Response:** added `ApiExceptionHandler` (extends `ResponseEntityExceptionHandler`), `leaveWaitlist`, and 7 tests.
**Decision:** accepted.
**Verification:** `./mvnw test`: 21 tests, 0 failures. The live curl run is in section 3.

### Prompt 4: code comments
> **Role:** Maintainer; comments only, no behaviour change.
> **Task:** Add comments where they help a reader: why the lock exists and what it guards, why a `LinkedHashSet` gives FIFO and rejects duplicates, why the learner lookup in `enroll` is outside the lock, the skip-and-remove policy in `drop`, and each public method's exceptions. Do not comment code that explains itself.
> **Verification:** `./mvnw test` must still pass.

**Response:** added Javadoc and intent comments to `EnrollmentService`, the controller, the exception types and the registry.
**Decision:** accepted.
**Verification:** `./mvnw test`: 21 tests, 0 failures.

### Prompt 5: mutation verification
> **Role:** QA engineer; you may edit source temporarily but must restore it.
> **Task:** Check that the tests actually detect defects. Apply four deliberate bugs one at a time to `EnrollmentService` (capacity check `<` to `<=`; promote without the eligibility check; remove the lock from `enroll`; remove the lock from `drop`), run the service tests after each (three times for the lock mutants), then restore the file.
> **Output:** a table of mutant, result and failing tests. Confirm the file was restored with a diff and a full test run.

**Response:** ran all four and restored the source.
**Decision:** accepted. The result exposed a weak spot (see section 3).

## 2. Verification evidence

### Automated tests: `./mvnw test`
21 tests, 0 failures: `EnrollmentServiceTest` 17 (including three concurrency tests), `RegistrationControllerTest` 3, context load 1.

### Live run (real server, capacity 2, prerequisite CS101)
Enroll `a`, `b` -> 201 ENROLLED. `c`, `d` -> 201 WAITLISTED (positions 1, 2). Duplicate `a` / `c` -> 409. Learner without CS101 -> 422. Unknown learner -> 404. `{}` -> 400. Invalid JSON -> 400 "Malformed request body". `text/plain` -> 415. `PUT /enrollments` -> 405 (all JSON `{code, message}`). Drop `a` -> promotes `c`. Repeated drop `a`, unknown learner, and waitlisted `d` -> 404 with state unchanged. After `d` lost the prerequisite, drop `b` -> promoted `e` with `skippedIneligible: ["d"]` and an empty waitlist. `DELETE /waitlist/f` -> 204, unknown -> 404.

### Mutation checks (temporary deliberate bugs, then restored)
| Mutant | Result |
|---|---|
| Capacity check `<` changed to `<=` (oversell) | **Killed**: 12 of 17 service tests failed |
| Promotion without the eligibility check | **Killed**: 4 tests failed |
| Lock removed from `enroll` | **Killed** in 3 of 3 runs (wrong oversell/duplicate counts, `ArrayIndexOutOfBounds`) |
| Lock removed from `drop` | **Killed in 1 of 3 runs only.** Two runs passed. |

After each mutant the source was restored and diffed against the original, and the full suite passed again (21/21).
**Finding:** the concurrency tests reliably catch races in `enroll` but only sometimes catch a missing lock in `drop`. The drop-race coverage is probabilistic. A stress loop or more iterations would strengthen it.

## 3. What the AI got wrong or I changed
- Recommended skip-and-retain, request-supplied completed courses, and no waitlist exit. I overrode all three.
- Wrong expected IDs in a concurrent test (fixed before the first run).
- A shell command that failed and wrote nothing (redone with file tools).
- The plan said "test-first" and "build the baseline first". Neither was followed.
- The lock-removed-from-`drop` mutant survived two of three runs, so that concurrency coverage is weaker than it first looked.
