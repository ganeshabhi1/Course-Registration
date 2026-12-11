# Course Waitlist

Enrollment, drop and FIFO waitlist promotion for one course offering. See `docs/DESIGN_SPECIFICATION_AND_LIMITATIONS.md` and `docs/AI_USAGE.md`.

## Requirements
JDK 17+. The Maven wrapper is included.

## Run the tests
```
./mvnw test          # Windows: mvnw.cmd test
```

## Run the app
```
./mvnw spring-boot:run
```
Config in `src/main/resources/application.properties` (`course.capacity`, `course.prerequisite`).

## Try it (capacity 2, prerequisite CS101)
```
curl -X PUT localhost:8080/learners/a -H "Content-Type: application/json" -d '{"completedCourses":["CS101"]}'
curl -X POST localhost:8080/enrollments -H "Content-Type: application/json" -d '{"learnerId":"a"}'
curl -X DELETE localhost:8080/enrollments/a
curl localhost:8080/offering
curl -X DELETE localhost:8080/waitlist/b      # waitlisted learner withdraws (204)
```

| Method | URL | Notes |
|---|---|---|
| PUT | `/learners/{id}` | body `{"completedCourses":["CS101"]}` |
| POST | `/enrollments` | body `{"learnerId":"a"}` -> ENROLLED or WAITLISTED |
| DELETE | `/enrollments/{learnerId}` | drop, promotes next eligible learner |
| DELETE | `/waitlist/{learnerId}` | leave the waitlist |
| GET | `/offering` | enrolled, waitlist, seats left |
