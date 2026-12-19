package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceOverrideJdbcService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class PlaceHistoryApplyIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private SignificantPlaceJdbcService significantPlaceJdbcService;
    @Autowired
    private SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private GeocodeServiceManager geocodeServiceManager;

    private User user;
    private SignificantPlace place;

    private static final SignificantPlace.PlaceIdentity FLIP = new SignificantPlace.PlaceIdentity("node", 1L, 1L);
    private static final SignificantPlace.PlaceIdentity DINER = new SignificantPlace.PlaceIdentity("node", 2L, 5L);

    @BeforeEach
    void setUp() {
        this.user = testingService.randomUser();
        this.place = testingService.newSignificantPlace(user, 52.499618, 13.417714, "Cem’s Diner Burgerhouse");
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Custom Name"));
    }

    private GeocodeResult result(String label, SignificantPlace.PlaceIdentity identity, double lat, double lon, int periods) {
        List<PlaceHistoryEntry> history = new java.util.ArrayList<>();
        for (int i = 0; i < periods; i++) {
            history.add(PlaceHistoryEntry.of(null,
                    Instant.parse("201" + i + "-01-01T00:00:00Z"),
                    i + 1 < periods ? Instant.parse("201" + (i + 1) + "-01-01T00:00:00Z") : null,
                    i + 1 < periods ? label + " v" + i : label,
                    SignificantPlace.PlaceType.RESTAURANT,
                    "Reichenberger Straße 174", "Berlin", "DE", null, PlaceHistoryEntry.Source.OSM, (long) i));
        }
        return new GeocodeResult(label, "Reichenberger Straße", "174", "Berlin", "10999", "Friedrichshain",
                "DE", SignificantPlace.PlaceType.RESTAURANT)
                .withLocation(lat, lon)
                .withHistory(identity, history, true, false);
    }

    @Test
    void applyingAResultStoresTheHistoryOfThePickedEntityWithoutRefetching() throws Exception {
        GeocodeResult picked = result("Cem’s Diner Burgerhouse", DINER, 52.49972, 13.41765, 3);

        mockMvc.perform(post("/settings/places/{id}/apply-geocode-result", place.getId()).with(csrf()).with(user(user))
                        .param("name", "Cem’s Diner Burgerhouse")
                        .param("address", "Reichenberger Straße 174")
                        .param("city", "Berlin")
                        .param("countryCode", "DE")
                        .param("type", SignificantPlace.PlaceType.RESTAURANT.name())
                        .param("osmType", "node")
                        .param("osmId", "2")
                        .param("osmVersion", "5")
                        .param("historySupported", "true")
                        .param("historyTruncated", "false")
                        .param("historyJson", objectMapper.writeValueAsString(picked.history())))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("place-edit-root")))
                .andExpect(content().string(containsString("History (3 entries)")));

        verifyNoInteractions(geocodeServiceManager);

        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());
        assertThat(entries).hasSize(3);
        assertThat(entries.getLast().name()).isEqualTo("Cem’s Diner Burgerhouse");

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.getIdentity()).isEqualTo(DINER);
        assertThat(reloaded.getHistoryStatus()).isEqualTo(SignificantPlace.HistoryStatus.OK);
        assertThat(reloaded.getType()).isEqualTo(SignificantPlace.PlaceType.RESTAURANT);
    }

    @Test
    void applyingAResultWithoutOsmIdentityPersistsSubmittedValuesDirectly() throws Exception {
        mockMvc.perform(post("/settings/places/{id}/apply-geocode-result", place.getId()).with(csrf()).with(user(user))
                        .param("name", "Selected Photon Cafe")
                        .param("address", "Oranienstraße 42")
                        .param("city", "Berlin")
                        .param("countryCode", "de")
                        .param("type", SignificantPlace.PlaceType.CAFE.name()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("place-edit-root")))
                .andExpect(content().string(containsString("Selected Photon Cafe")));

        verifyNoInteractions(geocodeServiceManager);

        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().name()).isEqualTo("Selected Photon Cafe");
        assertThat(entries.getFirst().address()).isEqualTo("Oranienstraße 42");
        assertThat(entries.getFirst().city()).isEqualTo("Berlin");
        assertThat(entries.getFirst().countryCode()).isEqualTo("de");
        assertThat(entries.getFirst().type()).isEqualTo(SignificantPlace.PlaceType.CAFE);

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.getName()).isEqualTo("Selected Photon Cafe");
        assertThat(reloaded.getAddress()).isEqualTo("Oranienstraße 42");
        assertThat(reloaded.getType()).isEqualTo(SignificantPlace.PlaceType.CAFE);
        assertThat(reloaded.getIdentity()).isNull();
        assertThat(reloaded.getHistoryStatus()).isEqualTo(SignificantPlace.HistoryStatus.UNSUPPORTED);
    }

    @Test
    void applyingAResultClearsExistingUserHistoryEntriesAndKeepsPolygon() throws Exception {
        List<GeoPoint> polygon = List.of(
                new GeoPoint(52.4995, 13.4175),
                new GeoPoint(52.4995, 13.4179),
                new GeoPoint(52.4998, 13.4179),
                new GeoPoint(52.4998, 13.4175));
        significantPlaceJdbcService.updatePlaceSettings(user, place.withPolygon(polygon));
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Manual User Name").withPolygon(polygon));
        placeHistoryJdbcService.insert(PlaceHistoryEntry.openEnded(
                place.getId(), "Manual User Name", "Old Address", "Lübeck", "de", PlaceHistoryEntry.Source.USER));

        mockMvc.perform(post("/settings/places/{id}/apply-geocode-result", place.getId()).with(csrf()).with(user(user))
                        .param("name", "Moltkestraße 27")
                        .param("address", "Moltkestraße 27")
                        .param("city", "Lübeck")
                        .param("countryCode", "de")
                        .param("type", SignificantPlace.PlaceType.OTHER.name()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Moltkestraße 27")));

        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().source()).isEqualTo(PlaceHistoryEntry.Source.OSM);
        assertThat(entries.getFirst().name()).isEqualTo("Moltkestraße 27");

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.getName()).isEqualTo("Moltkestraße 27");
        assertThat(reloaded.getPolygon()).hasSize(5);
        assertThat(significantPlaceOverrideJdbcService.findByUserAndPoint(user, reloaded))
                .isPresent()
                .get()
                .satisfies(override -> {
                    assertThat(override.name()).isNull();
                    assertThat(override.polygon()).hasSize(5);
                });
    }

    @Test
    void geocodingDrawerMarksResultsWithHistory() throws Exception {
        when(geocodeServiceManager.reverseGeocodeAll(any())).thenReturn(Map.of(
                GeocoderType.PAIKKA, List.of(result("Cem’s Diner Burgerhouse", DINER, 52.49972, 13.41765, 3))));

        mockMvc.perform(post("/settings/places/{id}/geocode", place.getId()).with(csrf()).with(user(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("3 historical versions")))
                .andExpect(content().string(containsString("apply-geocode-result")));
    }

    @Test
    void geocodingDrawerShowsLoadBoundaryOnlyWhenBoundaryPresent() throws Exception {
        GeocodeResult withBoundary = result("Cem’s Diner Burgerhouse", DINER, 52.49972, 13.41765, 3).withBoundary(
                List.of(new GeoPoint(52.4996, 13.4176),
                        new GeoPoint(52.4997, 13.4177),
                        new GeoPoint(52.4998, 13.4175)));
        when(geocodeServiceManager.reverseGeocodeAll(any())).thenReturn(Map.of(
                GeocoderType.PAIKKA, List.of(withBoundary,
                        result("Flip", FLIP, 52.49957, 13.41771, 1))));

        mockMvc.perform(post("/settings/places/{id}/geocode", place.getId()).with(csrf()).with(user(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("load-boundary-btn")))
                .andExpect(content().string(containsString("Load Boundary")))
                .andExpect(content().string(containsString("__reittiGeoBoundaries")));
    }
}
