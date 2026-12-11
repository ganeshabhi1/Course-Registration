package com.course.waitinglist.service;

import com.course.waitinglist.domain.Learner;
import com.course.waitinglist.service.RegistrationException.Type;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Enrollment, drop and FIFO waitlist promotion for ONE course offering.
 * All state changes happen under a single lock so check-then-act is atomic.
 */
@Service
public class EnrollmentService {

    public enum Status { ENROLLED, WAITLISTED }

    /** Outcome of an enroll request. {@code waitlistPosition} is 1-based, and 0 when enrolled directly. */
    public record EnrollResult(String learnerId, Status status, int waitlistPosition) {}

    /**
     * Outcome of a drop.
     * @param promotedLearnerId   learner who took the freed seat, or null if nobody eligible was waiting
     * @param skippedIneligible   waitlisted learners passed over (and removed) because they were no longer eligible
     */
    public record DropResult(String droppedLearnerId, String promotedLearnerId, List<String> skippedIneligible) {}

    /** Immutable point-in-time view of the offering. */
    public record Snapshot(String courseCode, int capacity, List<String> enrolled, List<String> waitlist, int seatsLeft) {}

    private final String courseCode;
    private final int capacity;
    private final String prerequisite;
    private final LearnerRegistry learners;

    // Guards BOTH collections below. Every read-modify-write must hold it, otherwise the
    // capacity check and the add (or the promotion) could interleave across threads.
    private final Object lock = new Object();
    private final Set<String> enrolled = new LinkedHashSet<>();
    // A LinkedHashSet gives FIFO order (insertion order) and rejects duplicates for free.
    private final Set<String> waitlist = new LinkedHashSet<>();

    public EnrollmentService(@Value("${course.code}") String courseCode,
                             @Value("${course.capacity}") int capacity,
                             @Value("${course.prerequisite}") String prerequisite,
                             LearnerRegistry learners) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be >= 1");
        this.courseCode = courseCode;
        this.capacity = capacity;
        this.prerequisite = prerequisite;
        this.learners = learners;
    }

    /**
     * Enrolls the learner if a seat is free, otherwise appends them to the waitlist.
     * Ineligible learners are rejected outright and never join the waitlist.
     *
     * @throws RegistrationException INVALID_REQUEST (blank id), NOT_FOUND (unknown learner),
     *                               CONFLICT (already enrolled/waitlisted), INELIGIBLE (prerequisite missing)
     */
    public EnrollResult enroll(String learnerId) {
        String id = requireId(learnerId);
        // The lookup is outside the lock on purpose: the Learner record is immutable, so the
        // eligibility decision below uses a consistent snapshot of it.
        Learner learner = learners.find(id).orElseThrow(() ->
                new RegistrationException(Type.NOT_FOUND, "Unknown learner: " + id));
        synchronized (lock) {
            // Duplicate checks come first so a repeated request never creates a second record.
            if (enrolled.contains(id)) {
                throw new RegistrationException(Type.CONFLICT, "Learner " + id + " is already enrolled");
            }
            if (waitlist.contains(id)) {
                throw new RegistrationException(Type.CONFLICT, "Learner " + id + " is already on the waitlist");
            }
            if (!isEligible(learner)) {
                throw new RegistrationException(Type.INELIGIBLE,
                        "Learner " + id + " has not completed prerequisite " + prerequisite);
            }
            if (enrolled.size() < capacity) {
                enrolled.add(id);
                return new EnrollResult(id, Status.ENROLLED, 0);
            }
            // Full: join the back of the queue. Position is 1-based.
            waitlist.add(id);
            return new EnrollResult(id, Status.WAITLISTED, waitlist.size());
        }
    }

    /**
     * Drops an enrolled learner and fills the freed seat with the earliest eligible waitlisted learner.
     * Policy: waitlisted learners are examined in FIFO order; one who is no longer eligible is
     * skipped AND removed from the waitlist (not retained). Stops at the first eligible learner.
     * Waitlisted learners withdraw via {@link #leaveWaitlist(String)} instead.
     *
     * @throws RegistrationException INVALID_REQUEST (blank id) or NOT_FOUND (not enrolled, which also
     *                               covers a repeated drop). State is unchanged on failure.
     */
    public DropResult drop(String learnerId) {
        String id = requireId(learnerId);
        synchronized (lock) {
            // remove() doubles as the "is enrolled" check, so the failure path mutates nothing.
            if (!enrolled.remove(id)) {
                throw new RegistrationException(Type.NOT_FOUND,
                        "Learner " + id + " is not enrolled (unknown or already dropped)");
            }
            List<String> skipped = new ArrayList<>();
            String promoted = null;
            Iterator<String> it = waitlist.iterator();
            while (it.hasNext() && promoted == null) {
                String candidate = it.next();
                it.remove(); // the front of the queue leaves the waitlist either way
                // Eligibility is re-evaluated now, against the current learner record.
                // A missing record counts as ineligible.
                if (learners.find(candidate).map(this::isEligible).orElse(false)) {
                    enrolled.add(candidate);
                    promoted = candidate;
                } else {
                    skipped.add(candidate); // policy: ineligible learners are skipped and removed
                }
            }
            return new DropResult(id, promoted, skipped);
        }
    }

    /**
     * A waitlisted learner withdraws. No seat changes, so nobody is promoted, and the others
     * keep their relative order.
     *
     * @throws RegistrationException INVALID_REQUEST (blank id) or NOT_FOUND (not on the waitlist)
     */
    public void leaveWaitlist(String learnerId) {
        String id = requireId(learnerId);
        synchronized (lock) {
            if (!waitlist.remove(id)) {
                throw new RegistrationException(Type.NOT_FOUND, "Learner " + id + " is not on the waitlist");
            }
        }
    }

    /** Consistent view of the offering; copies are taken under the lock so callers cannot mutate state. */
    public Snapshot snapshot() {
        synchronized (lock) {
            return new Snapshot(courseCode, capacity, List.copyOf(enrolled), List.copyOf(waitlist),
                    capacity - enrolled.size());
        }
    }

    /** Prerequisite rule: the learner must have completed the offering's single prerequisite course. */
    private boolean isEligible(Learner learner) {
        return learner.completedCourses().contains(prerequisite);
    }

    /** Rejects null/blank ids and normalises by trimming, so " a " and "a" are the same learner. */
    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new RegistrationException(Type.INVALID_REQUEST, "learnerId must not be blank");
        }
        return id.trim();
    }
}
