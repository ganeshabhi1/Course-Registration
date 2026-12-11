package com.course.waitinglist.service;

import com.course.waitinglist.service.EnrollmentService.Status;
import com.course.waitinglist.service.RegistrationException.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.*;

class EnrollmentServiceTest {

    LearnerRegistry learners;
    EnrollmentService service; // capacity 2, prerequisite CS101

    @BeforeEach
    void setUp() {
        learners = new LearnerRegistry();
        service = new EnrollmentService("CS201", 2, "CS101", learners);
    }

    void eligible(String... ids) { for (String id : ids) learners.upsert(id, Set.of("CS101")); }

    void ineligible(String... ids) { for (String id : ids) learners.upsert(id, Set.of()); }

    Type failureOf(Runnable r) {
        return assertThrows(RegistrationException.class, r::run).type();
    }

    @Test
    void enrollsWhenCapacityAvailable() {
        eligible("a");
        var r = service.enroll("a");
        assertEquals(Status.ENROLLED, r.status());
        assertEquals(List.of("a"), service.snapshot().enrolled());
        assertEquals(1, service.snapshot().seatsLeft());
    }

    @Test
    void waitlistsWhenFull() {
        eligible("a", "b", "c", "d");
        service.enroll("a");
        service.enroll("b");
        var c = service.enroll("c");
        var d = service.enroll("d");
        assertEquals(Status.WAITLISTED, c.status());
        assertEquals(1, c.waitlistPosition());
        assertEquals(2, d.waitlistPosition());
        assertEquals(List.of("c", "d"), service.snapshot().waitlist());
    }

    @Test
    void duplicateEnrollmentRejectedWithoutDuplicateRecords() {
        eligible("a", "b", "c");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        assertEquals(Type.CONFLICT, failureOf(() -> service.enroll("a")));
        assertEquals(Type.CONFLICT, failureOf(() -> service.enroll("c")));
        var s = service.snapshot();
        assertEquals(List.of("a", "b"), s.enrolled());
        assertEquals(List.of("c"), s.waitlist());
    }

    @Test
    void prerequisiteFailureIsNotEnrolledNorWaitlisted() {
        ineligible("x");
        assertEquals(Type.INELIGIBLE, failureOf(() -> service.enroll("x")));
        eligible("a", "b");
        service.enroll("a");
        service.enroll("b");
        assertEquals(Type.INELIGIBLE, failureOf(() -> service.enroll("x")));
        var s = service.snapshot();
        assertTrue(s.waitlist().isEmpty());
        assertFalse(s.enrolled().contains("x"));
    }

    @Test
    void invalidEnrollRequests() {
        assertEquals(Type.INVALID_REQUEST, failureOf(() -> service.enroll(null)));
        assertEquals(Type.INVALID_REQUEST, failureOf(() -> service.enroll("  ")));
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.enroll("ghost")));
        assertTrue(service.snapshot().enrolled().isEmpty());
    }

    @Test
    void dropPromotesEarliestWaitlistedLearnerFifo() {
        eligible("a", "b", "c", "d");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        service.enroll("d");
        var r = service.drop("a");
        assertEquals("c", r.promotedLearnerId());
        var s = service.snapshot();
        assertEquals(List.of("b", "c"), s.enrolled());
        assertEquals(List.of("d"), s.waitlist());
        assertEquals("d", service.drop("b").promotedLearnerId());
    }

    @Test
    void dropWithEmptyWaitlistJustOpensSeat() {
        eligible("a");
        service.enroll("a");
        var r = service.drop("a");
        assertNull(r.promotedLearnerId());
        assertEquals(2, service.snapshot().seatsLeft());
    }

    @Test
    void ineligibleWaitlistedLearnerIsSkippedAndRemoved() {
        eligible("a", "b", "c", "d");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        service.enroll("d");
        learners.upsert("c", Set.of()); // c lost the prerequisite while waiting
        var r = service.drop("a");
        assertEquals("d", r.promotedLearnerId());
        assertEquals(List.of("c"), r.skippedIneligible());
        var s = service.snapshot();
        assertEquals(List.of("b", "d"), s.enrolled());
        assertTrue(s.waitlist().isEmpty());
    }

    @Test
    void allWaitlistedIneligibleLeavesSeatOpenAndQueueEmpty() {
        eligible("a", "b", "c");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        learners.upsert("c", Set.of());
        var r = service.drop("a");
        assertNull(r.promotedLearnerId());
        assertEquals(1, service.snapshot().seatsLeft());
        assertTrue(service.snapshot().waitlist().isEmpty());
    }

    @Test
    void invalidAndRepeatedDropsDoNotCorruptState() {
        eligible("a", "b", "c");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.drop("ghost")));
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.drop("c"))); // waitlisted, not enrolled
        assertEquals(Type.INVALID_REQUEST, failureOf(() -> service.drop(" ")));
        service.drop("a");
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.drop("a"))); // repeated drop
        var s = service.snapshot();
        assertEquals(List.of("b", "c"), s.enrolled()); // c promoted exactly once
        assertTrue(s.waitlist().isEmpty());
    }

    @Test
    void concurrentEnrollmentsNeverExceedCapacityOrDuplicate() throws Exception {
        int n = 100;
        service = new EnrollmentService("CS201", 5, "CS101", learners);
        for (int i = 0; i < n; i++) eligible("l" + i);
        runConcurrently(n, i -> {
            service.enroll("l" + i);
            try {
                service.enroll("l" + i);
            } catch (RegistrationException expected) { /* duplicate */ }
        });
        var s = service.snapshot();
        assertEquals(5, s.enrolled().size());
        assertEquals(n - 5, s.waitlist().size());
        Set<String> all = new HashSet<>(s.enrolled());
        all.addAll(s.waitlist());
        assertEquals(n, all.size());
    }

    @Test
    void concurrentDropsPromoteEachWaitlistedLearnerOnce() throws Exception {
        service = new EnrollmentService("CS201", 5, "CS101", learners);
        for (int i = 0; i < 20; i++) eligible("l" + i);
        for (int i = 0; i < 20; i++) service.enroll("l" + i);
        List<String> initial = service.snapshot().enrolled();
        runConcurrently(5, i -> {
            service.drop(initial.get(i));
            try {
                service.drop(initial.get(i));
            } catch (RegistrationException expected) { /* repeated */ }
        });
        var s = service.snapshot();
        assertEquals(5, s.enrolled().size());
        assertEquals(10, s.waitlist().size());
        assertTrue(Collections.disjoint(s.enrolled(), initial));
        assertEquals(List.of("l5", "l6", "l7", "l8", "l9"), s.enrolled().stream().sorted().toList());
    }

    @Test
    void capacityBelowOneIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EnrollmentService("CS201", 0, "CS101", learners));
    }

    @Test
    void skippedLearnerCanReEnrollButGoesToBackOfQueue() {
        eligible("a", "b", "c", "d");
        service.enroll("a");
        service.enroll("b");
        service.enroll("c");
        learners.upsert("c", Set.of());
        service.drop("a"); // c skipped and removed, nobody to promote
        learners.upsert("c", Set.of("CS101")); // c regains eligibility
        assertEquals(Status.ENROLLED, service.enroll("c").status()); // seat is free
        assertEquals(Status.WAITLISTED, service.enroll("d").status());
        assertEquals(List.of("b", "c"), service.snapshot().enrolled());
    }

    @Test
    void waitlistedLearnerWithNoLearnerRecordIsSkipped() {
        var ghosting = new LearnerRegistry() {
            boolean vanish;

            @Override
            public java.util.Optional<com.course.waitinglist.domain.Learner> find(String id) {
                return vanish && id.equals("c") ? java.util.Optional.empty() : super.find(id);
            }
        };
        service = new EnrollmentService("CS201", 2, "CS101", ghosting);
        for (String id : List.of("a", "b", "c", "d")) ghosting.upsert(id, Set.of("CS101"));
        for (String id : List.of("a", "b", "c", "d")) service.enroll(id);
        ghosting.vanish = true;
        var r = service.drop("a");
        assertEquals("d", r.promotedLearnerId());
        assertEquals(List.of("c"), r.skippedIneligible());
    }

    @Test
    void leavingWaitlistKeepsOrderOfOthersAndRejectsInvalidLeaves() {
        eligible("a", "b", "c", "d", "e");
        for (String id : List.of("a", "b", "c", "d", "e")) service.enroll(id);
        service.leaveWaitlist("d");
        assertEquals(List.of("c", "e"), service.snapshot().waitlist());
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.leaveWaitlist("d")));  // repeated
        assertEquals(Type.NOT_FOUND, failureOf(() -> service.leaveWaitlist("a")));  // enrolled, not waitlisted
        assertEquals(Type.INVALID_REQUEST, failureOf(() -> service.leaveWaitlist(" ")));
        assertEquals("c", service.drop("a").promotedLearnerId());
        assertEquals(List.of("b", "c"), service.snapshot().enrolled());
    }

    @Test
    void mixedConcurrentEnrollDropAndLeaveKeepInvariants() throws Exception {
        int n = 60;
        service = new EnrollmentService("CS201", 5, "CS101", learners);
        for (int i = 0; i < n; i++) eligible("l" + i);
        runConcurrently(n, i -> {
            String id = "l" + i;
            service.enroll(id);
            try {
                if (i % 3 == 0) service.drop(id);            // fails if still waitlisted
                else if (i % 3 == 1) service.leaveWaitlist(id); // fails if enrolled
            } catch (RegistrationException expected) { /* depends on interleaving */ }
            var s = service.snapshot(); // invariants must hold at every observation
            assertTrue(s.enrolled().size() <= 5);
            assertTrue(Collections.disjoint(s.enrolled(), s.waitlist()));
        });
        var s = service.snapshot();
        assertTrue(s.enrolled().size() <= 5);
        assertTrue(Collections.disjoint(s.enrolled(), s.waitlist()));
        assertEquals(s.enrolled().size(), new HashSet<>(s.enrolled()).size());
        if (!s.waitlist().isEmpty()) assertEquals(0, s.seatsLeft()); // no idle seat while people wait
    }

    private void runConcurrently(int n, IntConsumer task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                task.accept(idx);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) f.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();
    }
}
