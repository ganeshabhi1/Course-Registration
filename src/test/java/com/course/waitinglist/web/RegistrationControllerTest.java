package com.course.waitinglist.web;

import com.course.waitinglist.service.EnrollmentService;
import com.course.waitinglist.service.LearnerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RegistrationControllerTest {

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        LearnerRegistry learners = new LearnerRegistry();
        var service = new EnrollmentService("CS201", 1, "CS101", learners);
        mvc = MockMvcBuilders.standaloneSetup(new RegistrationController(service, learners))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    void learner(String id, String body) throws Exception {
        mvc.perform(put("/learners/" + id).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    ResultActions enroll(String id) throws Exception {
        return mvc.perform(post("/enrollments").contentType(MediaType.APPLICATION_JSON)
                .content("{\"learnerId\":\"" + id + "\"}"));
    }

    @Test
    void skipIneligibleOverHttpAndWaitlistLeave() throws Exception {
        for (String id : new String[]{"a", "b", "c", "d"}) learner(id, "{\"completedCourses\":[\"CS101\"]}");
        enroll("a");
        enroll("b"); // waitlisted
        enroll("c"); // waitlisted
        enroll("d"); // waitlisted
        learner("b", "{\"completedCourses\":[]}"); // b loses eligibility
        mvc.perform(delete("/waitlist/d")).andExpect(status().isNoContent());
        mvc.perform(delete("/waitlist/d")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(delete("/waitlist/a")).andExpect(status().isNotFound()); // enrolled, not waitlisted
        mvc.perform(delete("/enrollments/a")).andExpect(status().isOk())
                .andExpect(jsonPath("$.promotedLearnerId").value("c"))
                .andExpect(jsonPath("$.skippedIneligible[0]").value("b"));
        mvc.perform(get("/offering")).andExpect(jsonPath("$.enrolled[0]").value("c"))
                .andExpect(jsonPath("$.waitlist").isEmpty());
    }

    @Test
    void frameworkErrorsUseTheSameJsonShape() throws Exception {
        mvc.perform(put("/enrollments")).andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message").exists());
        mvc.perform(post("/enrollments").contentType(MediaType.TEXT_PLAIN).content("a"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(post("/enrollments").contentType(MediaType.APPLICATION_JSON).content("not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("Malformed request body"));
    }

    @Test
    void fullFlowAndErrorCodes() throws Exception {
        learner("a", "{\"completedCourses\":[\"CS101\"]}");
        learner("b", "{\"completedCourses\":[\"CS101\"]}");
        learner("x", "{\"completedCourses\":[]}");

        enroll("a").andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("ENROLLED"));
        enroll("b").andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("WAITLISTED"));
        enroll("b").andExpect(status().isConflict());
        enroll("x").andExpect(status().isUnprocessableEntity());
        enroll("ghost").andExpect(status().isNotFound());
        mvc.perform(post("/enrollments").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/enrollments").contentType(MediaType.APPLICATION_JSON).content("not json"))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/enrollments/a")).andExpect(status().isOk())
                .andExpect(jsonPath("$.promotedLearnerId").value("b"));
        mvc.perform(delete("/enrollments/a")).andExpect(status().isNotFound());
        mvc.perform(get("/offering")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enrolled[0]").value("b"))
                .andExpect(jsonPath("$.seatsLeft").value(0));
    }
}
