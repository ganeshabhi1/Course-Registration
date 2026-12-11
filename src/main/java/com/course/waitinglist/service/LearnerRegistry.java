package com.course.waitinglist.service;

import com.course.waitinglist.domain.Learner;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Minimal in-memory learner store (stands in for an identity/records system). */
@Component
public class LearnerRegistry {
    private final Map<String, Learner> learners = new ConcurrentHashMap<>();

    /** Creates or replaces a learner. Replacing is how tests and callers change eligibility mid-queue. */
    public Learner upsert(String id, Set<String> completedCourses) {
        if (id == null || id.isBlank()) {
            throw new RegistrationException(RegistrationException.Type.INVALID_REQUEST, "learnerId must not be blank");
        }
        Learner learner = new Learner(id.trim(), completedCourses);
        learners.put(learner.id(), learner);
        return learner;
    }

    /** Returns the learner, or empty if unknown (or the id is null). Trims like {@code upsert}. */
    public Optional<Learner> find(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(learners.get(id.trim()));
    }
}
