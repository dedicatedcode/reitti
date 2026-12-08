package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.ProcessedVisitJdbcService;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
@TestPropertySource(properties = "reitti.data-management.enabled=true")
class ManageDataRecalculateUserTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class DedicatedContext {
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestingService testingService;

    @Autowired
    private ProcessedVisitJdbcService processedVisitJdbcService;

    private User admin;
    private User target;

    @BeforeEach
    void setUp() {
        testingService.clearData();
        admin = testingService.randomAdmin();
        target = testingService.randomUser();
    }

    @Test
    void adminCanTriggerRecalculationForTargetUser() throws Exception {
        ProcessedVisit visit = createVisitFor(target);

        mockMvc.perform(post("/settings/manage-data/recalculate-user")
                                .with(csrf())
                                .with(user(admin))
                                .param("username", target.getUsername()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Recalculation started for user " + target.getUsername())));

        Assertions.assertThat(processedVisitJdbcService.findById(target, visit.getId())).isEmpty();
    }

    @Test
    void nonAdminCannotTriggerRecalculationForAnotherUser() throws Exception {
        ProcessedVisit visit = createVisitFor(target);
        User nonAdmin = testingService.randomUser();

        mockMvc.perform(post("/settings/manage-data/recalculate-user")
                                .with(csrf())
                                .with(user(nonAdmin))
                                .param("username", target.getUsername()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Only administrators can recalculate another user's data.")));

        Assertions.assertThat(processedVisitJdbcService.findById(target, visit.getId())).isPresent();
    }

    @Test
    void unknownUsernameReportsNotFound() throws Exception {
        mockMvc.perform(post("/settings/manage-data/recalculate-user")
                                .with(csrf())
                                .with(user(admin))
                                .param("username", "does-not-exist"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("No user found with username does-not-exist")));
    }

    private ProcessedVisit createVisitFor(User user) {
        SignificantPlace place = testingService.newSignificantPlace(user, "Target Place");
        Instant start = Instant.now().minus(2, ChronoUnit.HOURS);
        return testingService.createVisit(user, place, start, start.plus(1, ChronoUnit.HOURS));
    }
}