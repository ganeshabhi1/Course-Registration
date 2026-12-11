# Design Specification: Course Waitlist (single offering)

Covers: service boundary, data/API design, invariants, waitlist-promotion rule, concurrency and persistence approach,
assumptions and tradeoffs, and (at the end) limitations.

## 1. Service boundary
**In scope:** for one course offering, enroll a learner, drop an enrolled learner, withdraw a waitlisted learner, and promote from a FIFO waitlist when a seat opens.

**Out of scope:** frontend, course catalog, payments, identity integration, multi-term registration, deployment, and a database.

The starter project was an empty Spring Boot skeleton with no data model, so a small REST service with an in-memory store is used (the permitted fallback).

```
HTTP client -> RegistrationController -> EnrollmentService -> enrolled / waitlist (in memory)
                 (thin, no rules)         (all rules + lock)  -> LearnerRegistry (learner records)
                 ApiExceptionHandler: every error -> {code, message}
```

| Class | Responsibility |
|---|---|
| `RegistrationController` | Maps HTTP to service calls. Holds no business rules. |
| `EnrollmentService` | Enrollment, capacity, waitlist, promotion, locking. The only place rules live. |
| `LearnerRegistry` | Stand-in for a records system: learner id -> completed courses. |
| `ApiExceptionHandler` | Turns business and framework errors into one JSON shape. |
| `RegistrationException` | Business failure with a type (maps to an HTTP status). |

## 2. Assumptions
| Topic | Assumption |
|---|---|
| Offering | One offering, `course.code` (default `CS201`), fixed `course.capacity` (default 2), set in `application.properties`. |
| Prerequisite | One required course, `course.prerequisite` (default `CS101`). A learner is eligible if it is in their `completedCourses`. |
| Learner records | Held in `LearnerRegistry` and set with `PUT /learners/{id}`. They can change while a learner is waitlisted (for example a prerequisite is revoked). |
| Ineligible at enrollment | Rejected with 422. Not enrolled and not waitlisted. |
| **Ineligible at front of queue** | **Skipped and removed from the waitlist (not retained).** The next waitlisted learner is examined. Skipped IDs are reported in the drop response. |
| Unknown learner at promotion | Treated as ineligible (skipped and removed). |
| Dropping | An enrolled learner drops via `DELETE /enrollments/{id}` (frees a seat, promotes). A waitlisted learner withdraws via `DELETE /waitlist/{id}` (no seat change, no promotion). Each endpoint returns 404 for a learner in the other state, an unknown learner, or a repeat request. |
| Identifiers | Trimmed strings. Blank or null is an invalid request. |

## 3. Data model
In memory, inside `EnrollmentService` and guarded by one lock:

| Field | Type | Meaning |
|---|---|---|
| `enrolled` | `LinkedHashSet<String>` | Learner ids holding a seat. |
| `waitlist` | `LinkedHashSet<String>` | Learner ids waiting. **Insertion order is the FIFO order**, and the set rejects duplicates. |

`LearnerRegistry` holds `Learner(id, completedCourses)` records (immutable) in a `ConcurrentHashMap`.

A learner is in exactly one state: **none**, **WAITLISTED** or **ENROLLED**.

```
none --enroll (seat free)--> ENROLLED
none --enroll (full)-------> WAITLISTED --promoted on a drop--> ENROLLED
WAITLISTED --withdraw / skipped as ineligible--> none
ENROLLED --drop--> none
```

## 4. API
| Method and path | Request | Success |
|---|---|---|
| `PUT /learners/{id}` | `{"completedCourses":["CS101"]}` | 200, learner record |
| `POST /enrollments` | `{"learnerId":"a"}` | 201 `{learnerId, status: ENROLLED or WAITLISTED, waitlistPosition}` (position is 1-based, 0 when enrolled) |
| `DELETE /enrollments/{learnerId}` | none | 200 `{droppedLearnerId, promotedLearnerId (nullable), skippedIneligible[]}` |
| `DELETE /waitlist/{learnerId}` | none | 204 |
| `GET /offering` | none | 200 `{courseCode, capacity, enrolled[], waitlist[], seatsLeft}` |

All errors are `{code, message}`:

| Status | Code | When |
|---|---|---|
| 400 | `INVALID_REQUEST` | Blank or missing id, malformed JSON |
| 404 | `NOT_FOUND` | Unknown learner on enroll. Drop of a learner who is not enrolled (including a repeated drop). Withdrawal of a learner who is not waitlisted. |
| 409 | `CONFLICT` | Already enrolled or already waitlisted (duplicate request) |
| 422 | `INELIGIBLE` | Prerequisite not completed |
| 405 / 415 | `METHOD_NOT_ALLOWED` / `UNSUPPORTED_MEDIA_TYPE` | Framework-level errors, same JSON shape |
| 500 | `INTERNAL_ERROR` | Anything unexpected (generic message, no internals leaked) |

Every failure leaves enrolled, waitlist and capacity unchanged.

## 5. Enrollment and capacity invariants
Held at every point where the lock is released:
1. `enrolled.size() <= capacity`.
2. A learner appears at most once, and in at most one of `enrolled` and `waitlist`.
3. Everyone enrolled or waitlisted was eligible when they joined, and everyone enrolled by promotion was eligible at promotion.
4. Waitlist order equals joining order. Promotion and withdrawal never reorder the remaining learners.
5. No idle seat while an eligible learner waits. After a drop, either the seat is filled by the earliest eligible waitlisted learner, or the waitlist is empty.

How they are enforced: invariants 1 and 2 by the check-then-add happening under the lock and by the set types. Invariant 3 by the eligibility check on both paths. Invariant 4 by `LinkedHashSet` order. Invariant 5 by the promotion loop below.

## 6. Waitlist-promotion rule
Triggered only by a successful drop of an enrolled learner:
1. Remove the dropped learner from `enrolled` (a seat is now free).
2. Take the **front** of the waitlist and remove it from the waitlist.
3. If that learner is eligible *now* (current learner record contains the prerequisite), add them to `enrolled` and stop. They are the promoted learner.
4. Otherwise they are **skipped and not retained**: they stay removed and are added to `skippedIneligible`. Go to step 2.
5. If the waitlist runs out, the seat stays open and `promotedLearnerId` is null.

At most one learner is promoted per drop. Eligibility is re-evaluated at promotion time because records can change while waiting. Applied identically on every drop, so the policy is consistent.

## 7. Concurrency and persistence approach
**Concurrency.** One private lock guards every read-modify-write of `enrolled` and `waitlist` (enroll, drop with promotion, waitlist withdrawal, snapshot). That makes "check capacity then add" and "remove then promote" atomic, so capacity can't be exceeded, duplicates can't be created by racing requests, and promotion can't hand one seat to two learners. Snapshots copy the collections under the lock, so callers can't mutate internal state.

The learner lookup in `enroll` happens before taking the lock. This is safe because `Learner` is immutable and the decision uses that one fetched record. The registry itself is thread-safe. Promotion looks learners up inside the lock so the decision matches the state it changes.

**Persistence.** None, deliberately: state lives in memory and is lost on restart. The starter has no database, and the requirements exclude adding one. In a persistent version the same atomicity would come from a row lock on the offering (`SELECT ... FOR UPDATE`), or a version column with retry, inside a transaction. The lock boundaries here map directly to transaction boundaries.

## 8. Key tradeoffs
- **Skip and remove** is simple and never blocks the queue behind an ineligible learner. The cost is that a skipped learner who becomes eligible later must re-enroll and goes to the back.
- **Eligibility re-checked at promotion** against live records keeps the rule meaningful and testable, at the price of an extra lookup per candidate.
- **One coarse lock over lock-free structures:** easiest to reason about and prove correct, and contention is irrelevant for a single offering.
- **Separate drop and waitlist-withdrawal endpoints** keep "drop" meaning "give up a seat", so 404 on a wrong-state request is precise. It costs one extra endpoint (not required by the requirements).
- **No policy engine:** one hardcoded prerequisite, as the scope requires.

## 9. Verification (21 automated tests)
| Behaviour | Where |
|---|---|
| Capacity available, full capacity, waitlist positions | `EnrollmentServiceTest` |
| Duplicate enroll, no duplicate records | `EnrollmentServiceTest` |
| FIFO promotion | `EnrollmentServiceTest` |
| Prerequisite failure, skipped-ineligible promotion, all-ineligible queue, missing record, skipped learner re-enrolling | `EnrollmentServiceTest` |
| Invalid, unknown, repeated and waitlisted drops; waitlist withdrawal | `EnrollmentServiceTest` |
| Concurrency: 100 racing enrolls into capacity 5; concurrent and repeated drops; mixed enroll, drop and withdraw checking invariants at every observation | `EnrollmentServiceTest` |
| HTTP status codes, JSON error shape, framework errors | `RegistrationControllerTest` |

Run with `./mvnw test`. The app was also exercised live with curl (see `AI_USAGE.md`).

---

## 10. Limitations and follow-up risks
- **In-memory state:** all data is lost on restart, and it works in a single JVM only. Multiple instances need a database with row locking or optimistic versioning.
- **One offering, one prerequisite:** fixed by configuration, by design (no policy engine). Supporting several offerings would need per-offering state and per-offering locks.
- **Skip-and-remove:** a learner removed for ineligibility loses their place and is not notified. They must re-enroll.
- **No authentication or authorization:** anyone can enroll or drop any learner id, and learner records (including completed courses) are self-declared through `PUT /learners`. That is effectively a prerequisite bypass, acceptable only for a prototype.
- **No input limits:** learner ids have no length or character validation.
- **Coarse lock:** fine at this scale. Long operations under it would block all requests.
