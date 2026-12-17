package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocodingResponse;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.GeocodingResponseJdbcService;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceOverrideJdbcService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@IntegrationTest
@TestPropertySource(properties = "reitti.data-management.enabled=true")
class ManageDataControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private SignificantPlaceJdbcService placeJdbcService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    @Autowired
    private GeocodingResponseJdbcService geocodingResponseJdbcService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private GeocodeServiceManager geocodeServiceManager;

    @Test
    void clearGeocodingDialog_ShouldOnlyCountOwnPlacesAndWarnAboutOverrides() throws Exception {
        User testUser = testingService.randomUser();
        testingService.newSignificantPlace(testUser, 53.1, 9.2, "Own Place 1");
        testingService.newSignificantPlace(testUser, 53.2, 9.3, "Own Place 2");
        testingService.newSignificantPlace(testingService.randomUser(), 48.1, 11.2, "Other Place");

        mockMvc.perform(get("/settings/manage-data/clear-geocoding-dialog").with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/fragments/geocoding :: clear-geocoding-dialog"))
                .andExpect(model().attribute("placeCount", 2))
                .andExpect(content().string(containsString("2 places")))
                .andExpect(content().string(containsString("custom overrides")));
    }

    @Test
    void clearAndRegeocode_ShouldClearOwnGeocodingDataAndOverridesAndScheduleBulkJob() throws Exception {
        when(geocodeServiceManager.reverseGeocode(any(), anyBoolean())).thenReturn(Optional.empty());

        User testUser = testingService.randomUser();
        User otherUser = testingService.randomUser();

        SignificantPlace ownPlace = testingService.newSignificantPlace(testUser, 53.3, 9.4, "Own Place");
        placeHistoryJdbcService.replaceCurrentOsmValues(ownPlace.getId(), "Own Place", "Own Address", "Hamburg", "DE");
        placeHistoryJdbcService.insert(new PlaceHistoryEntry(
                null, ownPlace.getId(), null, null, "Custom Name", SignificantPlace.PlaceType.RESTAURANT,
                "Custom Address", "Hamburg", "DE", null, PlaceHistoryEntry.Source.USER, null, 1L));
        placeJdbcService.updatePlaceSettings(testUser, ownPlace
                .withType(SignificantPlace.PlaceType.RESTAURANT)
                .withIdentity(new SignificantPlace.PlaceIdentity("node", 123L, 1L))
                .withHistoryStatus(SignificantPlace.HistoryStatus.OK)
                .withHistoryTruncated(true)
                .withHistorySyncedAt(Instant.now())
                .withGeocoded(true));
        significantPlaceOverrideJdbcService.insertOverride(testUser, ownPlace.withName("Custom Name"));
        geocodingResponseJdbcService.insert(new GeocodingResponse(
                ownPlace.getId(), "{}", "test-provider", Instant.now(), GeocodingResponse.GeocodingStatus.SUCCESS, null));

        SignificantPlace otherPlace = testingService.newSignificantPlace(otherUser, 48.5, 11.5, "Other Place");
        placeHistoryJdbcService.replaceCurrentOsmValues(otherPlace.getId(), "Other Place", "Other Address", "Munich", "DE");
        placeJdbcService.updatePlaceSettings(otherUser, otherPlace
                .withType(SignificantPlace.PlaceType.CAFE)
                .withGeocoded(true));
        significantPlaceOverrideJdbcService.insertOverride(otherUser, otherPlace.withName("Other Custom"));
        geocodingResponseJdbcService.insert(new GeocodingResponse(
                otherPlace.getId(), "{}", "test-provider", Instant.now(), GeocodingResponse.GeocodingStatus.SUCCESS, null));

        mockMvc.perform(post("/settings/manage-data/clear-and-regeocode").with(csrf()).with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/manage-data :: manage-data-content"))
                .andExpect(model().attribute("successMessage", containsString("1 places")))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        testingService.awaitExpected(db -> db.queryForObject(
                "SELECT COUNT(*) FROM job_meta_data WHERE user_id = ? AND friendly_name = ? AND status = ?",
                Integer.class, testUser.getId(), "Clear and re-geocode all places", "COMPLETED") == 1, 30);

        SignificantPlace reloadedOwn = placeJdbcService.findById(ownPlace.getId()).orElseThrow();
        assertThat(reloadedOwn.isGeocoded()).isFalse();
        assertThat(reloadedOwn.getType()).isEqualTo(SignificantPlace.PlaceType.OTHER);
        assertThat(reloadedOwn.getName()).isNull();
        assertThat(reloadedOwn.getAddress()).isNull();
        assertThat(reloadedOwn.getIdentity()).isNull();
        assertThat(reloadedOwn.getHistoryStatus()).isEqualTo(SignificantPlace.HistoryStatus.NONE);
        assertThat(reloadedOwn.isHistoryTruncated()).isFalse();
        assertThat(reloadedOwn.getHistorySyncedAt()).isNull();
        assertThat(placeHistoryJdbcService.countByPlace(ownPlace.getId())).isZero();
        assertThat(significantPlaceOverrideJdbcService.findByUserAndPoint(testUser, reloadedOwn)).isEmpty();
        assertThat(geocodingResponseJdbcService.findBySignificantPlace(testUser, reloadedOwn)).isEmpty();

        // Other user's data must remain completely untouched
        SignificantPlace reloadedOther = placeJdbcService.findById(otherPlace.getId()).orElseThrow();
        assertThat(reloadedOther.isGeocoded()).isTrue();
        assertThat(reloadedOther.getAddress()).isEqualTo("Other Address");
        assertThat(reloadedOther.getType()).isEqualTo(SignificantPlace.PlaceType.CAFE);
        assertThat(placeHistoryJdbcService.countByPlace(otherPlace.getId())).isEqualTo(1);
        assertThat(significantPlaceOverrideJdbcService.findByUserAndPoint(otherUser, reloadedOther)).isPresent();
        assertThat(geocodingResponseJdbcService.findBySignificantPlace(otherUser, reloadedOther)).hasSize(1);
    }

    @Test
    void clearAndRegeocode_WithoutPlaces_ShouldReportNoPlacesAndNotScheduleJob() throws Exception {
        User testUser = testingService.randomUser();

        mockMvc.perform(post("/settings/manage-data/clear-and-regeocode").with(csrf()).with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("settings/manage-data :: manage-data-content"))
                .andExpect(model().attribute("successMessage", containsString("No places found to geocode")))
                .andExpect(model().attributeDoesNotExist("errorMessage"));

        Integer bulkJobs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM job_meta_data WHERE user_id = ? AND friendly_name = ?",
                Integer.class, testUser.getId(), "Clear and re-geocode all places");
        assertThat(bulkJobs).isZero();
    }
}
