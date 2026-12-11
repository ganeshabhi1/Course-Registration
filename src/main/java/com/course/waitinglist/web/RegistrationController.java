package com.course.waitinglist.web;

import com.course.waitinglist.domain.Learner;
import com.course.waitinglist.service.EnrollmentService;
import com.course.waitinglist.service.LearnerRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

/**
 * Thin HTTP layer: maps requests to {@link EnrollmentService} calls. It holds no business rules;
 * validation and policy live in the service, and errors are shaped by {@link ApiExceptionHandler}.
 */
@RestController
public class RegistrationController {

    /** Body for PUT /learners/{id}. A missing list means "no completed courses". */
    public record LearnerRequest(Set<String> completedCourses) {}

    /** Body for POST /enrollments. */
    public record EnrollRequest(String learnerId) {}

    private final EnrollmentService service;
    private final LearnerRegistry learners;

    public RegistrationController(EnrollmentService service, LearnerRegistry learners) {
        this.service = service;
        this.learners = learners;
    }

    /** Creates or replaces a learner record (stand-in for an external records system). */
    @PutMapping("/learners/{id}")
    public Learner upsertLearner(@PathVariable String id, @RequestBody(required = false) LearnerRequest body) {
        return learners.upsert(id, body == null ? null : body.completedCourses());
    }

    /** 201 with ENROLLED or WAITLISTED. The body is optional so an empty request yields our 400, not a framework one. */
    @PostMapping("/enrollments")
    @ResponseStatus(HttpStatus.CREATED)
    public EnrollmentService.EnrollResult enroll(@RequestBody(required = false) EnrollRequest body) {
        return service.enroll(body == null ? null : body.learnerId());
    }

    /** Drops an enrolled learner and promotes the next eligible waitlisted learner (if any). */
    @DeleteMapping("/enrollments/{learnerId}")
    public EnrollmentService.DropResult drop(@PathVariable String learnerId) {
        return service.drop(learnerId);
    }

    /** A waitlisted learner withdraws; 204 on success. No promotion happens. */
    @DeleteMapping("/waitlist/{learnerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leaveWaitlist(@PathVariable String learnerId) {
        service.leaveWaitlist(learnerId);
    }

    /** Read-only view: enrolled learners, waitlist in FIFO order, and seats left. */
    @GetMapping("/offering")
    public EnrollmentService.Snapshot offering() {
        return service.snapshot();
    }
}
