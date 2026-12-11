package com.course.waitinglist.domain;

import java.util.Set;

/** A learner and the course codes they have completed. */
public record Learner(String id, Set<String> completedCourses) {
    public Learner {
        completedCourses = completedCourses == null ? Set.of() : Set.copyOf(completedCourses);
    }
}
