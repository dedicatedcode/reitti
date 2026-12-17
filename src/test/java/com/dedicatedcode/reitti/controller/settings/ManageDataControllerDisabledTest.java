package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.security.User;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@IntegrationTest
class ManageDataControllerDisabledTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;

    @Test
    void clearGeocodingDialog_WhenDataManagementDisabled_ShouldFail() {
        User testUser = testingService.randomUser();

        assertThatThrownBy(() -> mockMvc.perform(get("/settings/manage-data/clear-geocoding-dialog").with(user(testUser))))
                .isInstanceOf(ServletException.class)
                .hasMessageContaining("Data management is not enabled");
    }

    @Test
    void clearAndRegeocode_WhenDataManagementDisabled_ShouldFail() {
        User testUser = testingService.randomUser();

        assertThatThrownBy(() -> mockMvc.perform(post("/settings/manage-data/clear-and-regeocode").with(csrf()).with(user(testUser))))
                .isInstanceOf(ServletException.class)
                .hasMessageContaining("Data management is not enabled");
    }
}
