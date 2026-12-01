package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.GeocodeServiceJdbcService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@IntegrationTest
class GeoCodingSettingsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestingService testingService;

    @Autowired
    private GeocodeServiceJdbcService geocodeServiceJdbcService;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = testingService.admin();
    }

    @Test
    void updateService_WithTypeSwitch_ShouldUpdateExistingService() throws Exception {
        // Given an existing PHOTON service
        GeocodeService existing = geocodeServiceJdbcService.save(new GeocodeService(
                "UpdateTest_" + UUID.randomUUID(),
                "https://photon.example.com",
                true, 0, null, null,
                GeocoderType.PHOTON, 1, Map.of()
        ));
        long countBefore = geocodeServiceJdbcService.count();

        // When switching the type and submitting the update with the id
        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("id", existing.getId().toString())
                        .param("name", existing.getName())
                        .param("url", "https://nominatim.openstreetmap.org")
                        .param("type", GeocoderType.NOMINATIM.name())
                        .param("priority", "2")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/geocode-services :: geocode-services-content"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        // Then the existing row is updated, not duplicated
        assertThat(geocodeServiceJdbcService.count()).isEqualTo(countBefore);
        GeocodeService updated = geocodeServiceJdbcService.findById(existing.getId()).orElseThrow();
        assertThat(updated.getType()).isEqualTo(GeocoderType.NOMINATIM);
        assertThat(updated.getName()).isEqualTo(existing.getName());
        assertThat(updated.getPriority()).isEqualTo(2);
    }

    @Test
    void saveService_WithLangParam_ShouldStoreLanguageInAdditionalParameters() throws Exception {
        String name = "LangTest_" + UUID.randomUUID();
        long countBefore = geocodeServiceJdbcService.count();

        // When creating a service with the lang form field
        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("name", name)
                        .param("url", "https://api.paikka.example.com")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("lang", "de")
                        .param("priority", "3")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/geocode-services :: geocode-services-content"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        // Then the lang value is persisted under the "language" key and used in the url template
        assertThat(geocodeServiceJdbcService.count()).isEqualTo(countBefore + 1);
        GeocodeService created = geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc().stream()
                .filter(service -> service.getName().equals(name))
                .findFirst()
                .orElseThrow();
        assertThat(created.getAdditionalParameters()).containsEntry("language", "de");
        assertThat(created.getUrlTemplate()).contains("lang=de");
    }

    @Test
    void updateService_WithLangParam_ShouldReplaceStoredLanguage() throws Exception {
        // Given an existing service with a language set
        GeocodeService existing = geocodeServiceJdbcService.save(new GeocodeService(
                "LangUpdateTest_" + UUID.randomUUID(),
                "https://api.paikka.example.com",
                true, 0, null, null,
                GeocoderType.PAIKKA, 4, Map.of("language", "en")
        ));

        // When updating it with a different lang value
        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("id", existing.getId().toString())
                        .param("name", existing.getName())
                        .param("url", "https://api.paikka.example.com")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("lang", "de")
                        .param("priority", "4")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/geocode-services :: geocode-services-content"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        // Then the language is replaced on the existing row
        GeocodeService updated = geocodeServiceJdbcService.findById(existing.getId()).orElseThrow();
        assertThat(updated.getAdditionalParameters()).containsEntry("language", "de");
    }

    @Test
    void updateService_WithoutLangParam_ShouldReplaceStoredLanguage() throws Exception {
        // Given an existing service with a language set
        GeocodeService existing = geocodeServiceJdbcService.save(new GeocodeService(
                "LangUpdateTest_" + UUID.randomUUID(),
                "https://api.paikka.example.com",
                true, 0, null, null,
                GeocoderType.PAIKKA, 4, Map.of("language", "en")
        ));

        // When updating it with a different lang value
        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("id", existing.getId().toString())
                        .param("name", existing.getName())
                        .param("url", "https://api.paikka.example.com")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("priority", "4")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/geocode-services :: geocode-services-content"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        // Then the language is replaced on the existing row
        GeocodeService updated = geocodeServiceJdbcService.findById(existing.getId()).orElseThrow();
        assertThat(updated.getAdditionalParameters()).doesNotContainKey("language");
    }

    @Test
    void typeFields_WhenEditingService_ShouldPreserveHiddenId() throws Exception {
        // Given an existing service
        GeocodeService existing = geocodeServiceJdbcService.save(new GeocodeService(
                "TypeFieldsTest_" + UUID.randomUUID(),
                "https://photon.example.com",
                true, 0, null, null,
                GeocoderType.PHOTON, 1, Map.of()
        ));

        // When re-fetching the type-specific fields after switching the type
        mockMvc.perform(get("/settings/geocode-services/type-fields")
                        .param("type", GeocoderType.NOMINATIM.name())
                        .param("id", existing.getId().toString())
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/fragments/geocoding :: type-fields"))
                .andExpect(content().string(containsString("name=\"id\"")))
                .andExpect(content().string(containsString(existing.getId().toString())));
    }

    @Test
    void getPage_AsRegularUser_ShouldBeForbidden() throws Exception {
        mockMvc.perform(get("/settings/geocode-services").with(user(testingService.randomUser())))
                .andExpect(status().isForbidden());
    }

    @Test
    void saveService_AsRegularUser_ShouldBeForbidden() throws Exception {
        // geocode_services is a server wide table, so regular users must not be able to mutate it
        long countBefore = geocodeServiceJdbcService.count();

        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("name", "Sneaky_" + UUID.randomUUID())
                        .param("url", "https://photon.example.com")
                        .param("type", GeocoderType.PHOTON.name())
                        .param("priority", "1")
                        .with(user(testingService.randomUser())))
                .andExpect(status().isForbidden());

        assertThat(geocodeServiceJdbcService.count()).isEqualTo(countBefore);
    }

    @Test
    void saveService_WithHistoryEnabled_ShouldRequestHistoryFromPaikka() throws Exception {
        String name = "HistoryOn_" + UUID.randomUUID();

        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("name", name)
                        .param("url", "https://api.paikka.example.com")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("history", "true")
                        .param("priority", "3")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("successMessage"));

        GeocodeService created = geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc().stream()
                .filter(service -> service.getName().equals(name))
                .findFirst()
                .orElseThrow();
        assertThat(created.getAdditionalParameters()).containsEntry("history", "true");
        assertThat(created.isHistoryEnabled()).isTrue();
        assertThat(created.getUrlTemplate()).endsWith("&history=merged");
    }

    @Test
    void saveService_WithoutHistory_ShouldNotRequestHistoryFromPaikka() throws Exception {
        String name = "HistoryOff_" + UUID.randomUUID();

        mockMvc.perform(post("/settings/geocode-services").with(csrf())
                        .param("name", name)
                        .param("url", "https://api.paikka.example.com")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("priority", "3")
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("successMessage"));

        GeocodeService created = geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc().stream()
                .filter(service -> service.getName().equals(name))
                .findFirst()
                .orElseThrow();
        assertThat(created.getAdditionalParameters()).containsEntry("history", "false");
        assertThat(created.isHistoryEnabled()).isFalse();
        assertThat(created.getUrlTemplate()).doesNotContain("history");
    }

    @Test
    void editForm_ShouldOfferHistoryCheckboxCheckedByDefault() throws Exception {
        GeocodeService existing = geocodeServiceJdbcService.save(new GeocodeService(
                "HistoryDefault_" + UUID.randomUUID(),
                "https://api.paikka.example.com",
                true, 0, null, null,
                GeocoderType.PAIKKA, 1, Map.of("limit", "5")
        ));

        mockMvc.perform(get("/settings/geocode-services/type-fields")
                        .param("type", GeocoderType.PAIKKA.name())
                        .param("id", existing.getId().toString())
                        .with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"history\"")))
                .andExpect(content().string(containsString("checked=\"checked\"")));
    }
}
