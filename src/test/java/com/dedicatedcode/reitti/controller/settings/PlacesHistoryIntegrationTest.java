package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class PlacesHistoryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService significantPlaceJdbcService;

    private User user;
    private SignificantPlace place;

    @BeforeEach
    void setUp() {
        this.user = testingService.randomUser();
        this.place = testingService.newSignificantPlace(user, 52.53, 13.385, "Kunstfabrik Schlot");
        this.placeHistoryJdbcService.replaceOsmEntries(this.place.getId(), List.of(
                PlaceHistoryEntry.of(this.place.getId(), Instant.parse("2012-01-01T00:00:00Z"), Instant.parse("2014-01-01T00:00:00Z"),
                        "Jazz Club Schlot", "Schlegelstraße 26, 10115 Berlin", "Berlin", "DE", null,
                        PlaceHistoryEntry.Source.OSM, 5L),
                PlaceHistoryEntry.of(this.place.getId(), Instant.parse("2014-01-01T00:00:00Z"), null,
                        "Kunstfabrik Schlot", "Invalidenstraße 117, 10115 Berlin", "Berlin", "DE", null,
                        PlaceHistoryEntry.Source.OSM, 11L)));
    }

    @Test
    void rendersHistoryFragment() throws Exception {
        mockMvc.perform(get("/settings/places/{id}/history-fragment", place.getId()).with(user(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Jazz Club Schlot")))
                .andExpect(content().string(containsString("Kunstfabrik Schlot")))
                .andExpect(content().string(containsString("2012-01-01")))
                .andExpect(content().string(containsString("2014-01-01")))
                .andExpect(content().string(containsString("custom")))
                .andExpect(content().string(containsString("History")))
                .andExpect(content().string(containsString("name=\"countryCode\"")));
    }

    @Test
    void forbidsHistoryOfForeignPlace() throws Exception {
        User other = testingService.randomUser();

        mockMvc.perform(get("/settings/places/{id}/history-fragment", place.getId()).with(user(other)))
                .andExpect(status().isForbidden());
    }

    @Test
    void ignoresForeignPlaceWhenCustomizing() throws Exception {
        User other = testingService.randomUser();

        mockMvc.perform(post("/settings/places/{id}/history/customize", place.getId()).with(csrf()).with(user(other))
                        .param("validFrom", "2012-01-01T00:00:00Z")
                        .param("validTo", "2014-01-01T00:00:00Z")
                        .param("name", "Hijacked"))
                .andExpect(status().isForbidden());
    }

    @Test
    void createsCustomEntryForOnePeriod() throws Exception {
        mockMvc.perform(post("/settings/places/{id}/history/customize", place.getId()).with(csrf()).with(user(user))
                        .param("validFrom", "2012-01-01T00:00:00Z")
                        .param("validTo", "2014-01-01T00:00:00Z")
                        .param("name", "Jazzkeller")
                        .param("timezone", "Europe/Berlin"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("place-edit-root")));

        List<PlaceHistoryEntry> userEntries = placeHistoryJdbcService.findByPlace(place.getId()).stream()
                .filter(PlaceHistoryEntry::isUserEntry)
                .toList();
        assertThat(userEntries).hasSize(1);
        assertThat(userEntries.getFirst().name()).isEqualTo("Jazzkeller");
        assertThat(userEntries.getFirst().validFrom()).isEqualTo(Instant.parse("2012-01-01T00:00:00Z"));
        assertThat(userEntries.getFirst().validTo()).isEqualTo(Instant.parse("2014-01-01T00:00:00Z"));
    }

    @Test
    void rejectsOverlappingCustomEntry() throws Exception {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                Instant.parse("2012-01-01T00:00:00Z"), Instant.parse("2014-01-01T00:00:00Z"),
                "Jazzkeller", null, null, null, null, PlaceHistoryEntry.Source.USER, null));

        mockMvc.perform(post("/settings/places/{id}/history/customize", place.getId()).with(csrf()).with(user(user))
                        .param("validFrom", "2013-01-01T00:00:00Z")
                        .param("validTo", "2015-01-01T00:00:00Z")
                        .param("name", "Overlap")
                        .param("timezone", "Europe/Berlin"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("overlaps")));

        assertThat(placeHistoryJdbcService.findByPlace(place.getId()).stream()
                .filter(PlaceHistoryEntry::isUserEntry).count()).isEqualTo(1);
    }

    @Test
    void updatesAndResetsCustomEntry() throws Exception {
        PlaceHistoryEntry created = placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                Instant.parse("2012-01-01T00:00:00Z"), Instant.parse("2014-01-01T00:00:00Z"),
                "Jazzkeller", null, null, null, null, PlaceHistoryEntry.Source.USER, null));

        mockMvc.perform(post("/settings/places/{id}/history/{entryId}/update", place.getId(), created.id())
                        .with(csrf()).with(user(user))
                        .param("name", "Schlot Jazzclub")
                        .param("timezone", "Europe/Berlin"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("place-edit-root")));

        mockMvc.perform(post("/settings/places/{id}/history/{entryId}/reset", place.getId(), created.id())
                        .with(csrf()).with(user(user))
                        .param("timezone", "Europe/Berlin"))
                .andExpect(status().isOk());

        assertThat(placeHistoryJdbcService.findByPlace(place.getId()))
                .noneMatch(PlaceHistoryEntry::isUserEntry);
    }

    @Test
    void cannotEditOsmEntry() throws Exception {
        PlaceHistoryEntry osmEntry = placeHistoryJdbcService.findByPlace(place.getId()).stream()
                .filter(entry -> !entry.isUserEntry())
                .findFirst()
                .orElseThrow();

        mockMvc.perform(post("/settings/places/{id}/history/{entryId}/update", place.getId(), osmEntry.id())
                        .with(csrf()).with(user(user))
                        .param("name", "Hijacked"))
                .andExpect(status().isForbidden());
    }

    @Test
    void loadsMissingHistoryForAllPlaces() throws Exception {
        mockMvc.perform(post("/settings/places/load-history").with(csrf()).with(user(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Loading place history")));

        testingService.awaitExpected(db -> db.queryForObject(
                "SELECT COUNT(*) FROM job_meta_data WHERE user_id = ? AND friendly_name = ? AND status = ?",
                Integer.class, user.getId(), "Load place history", "COMPLETED") == 1, 30);
    }

    @Test
    void savingThePlaceFormUpdatesTheCurrentEntry() throws Exception {
        mockMvc.perform(post("/settings/places/{id}/update", place.getId()).with(csrf()).with(user(user))
                        .param("name", "Renamed Diner")
                        .param("polygonData", ""))
                .andExpect(status().isOk());

        PlaceHistoryEntry current = placeHistoryJdbcService.findByPlace(place.getId()).stream()
                .filter(PlaceHistoryEntry::isUserEntry)
                .filter(entry -> entry.covers(Instant.now()))
                .findFirst()
                .orElseThrow();

        assertThat(current.name()).isEqualTo("Renamed Diner");
        assertThat(significantPlaceJdbcService.findById(place.getId()).orElseThrow().getName())
                .isEqualTo("Renamed Diner");
    }

    @Test
    void savingAnUnchangedGeocodedPlaceDoesNotMaterializeACustomEntry() throws Exception {
        significantPlaceJdbcService.updatePlaceSettings(user,
                significantPlaceJdbcService.findById(place.getId()).orElseThrow()
                        .withType(SignificantPlace.PlaceType.CAFE));
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                PlaceHistoryEntry.of(place.getId(), Instant.parse("2012-01-01T00:00:00Z"),
                        Instant.parse("2014-01-01T00:00:00Z"), "Jazz Club Schlot",
                        "Schlegelstraße 26, 10115 Berlin", "Berlin", "DE", null,
                        PlaceHistoryEntry.Source.OSM, 5L),
                new PlaceHistoryEntry(null, place.getId(), Instant.parse("2014-01-01T00:00:00Z"), null,
                        "Kunstfabrik Schlot", SignificantPlace.PlaceType.CAFE, "Invalidenstraße 117",
                        "Berlin", "DE", null, PlaceHistoryEntry.Source.OSM, 11L, 1L)));

        mockMvc.perform(post("/settings/places/{id}/update", place.getId()).with(csrf()).with(user(user))
                        .param("name", "Kunstfabrik Schlot")
                        .param("address", "Invalidenstraße 117")
                        .param("city", "Berlin")
                        .param("countryCode", "DE")
                        .param("polygonData", ""))
                .andExpect(status().isOk());

        assertThat(placeHistoryJdbcService.findByPlace(place.getId()))
                .noneMatch(PlaceHistoryEntry::isUserEntry);
        assertThat(placeHistoryJdbcService.findByPlace(place.getId())).hasSize(2);
    }

    @Test
    void overriddenPeriodsAreReadOnly() throws Exception {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                Instant.parse("2014-01-01T00:00:00Z"), null, "Custom Diner", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        String body = mockMvc.perform(get("/settings/places/{id}/history-fragment", place.getId()).with(user(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("overridden")))
                .andReturn().getResponse().getContentAsString();

        assertThat(body.split("history-entry-form", -1)).hasSize(3);
    }

    @Test
    void overriddenPeriodsAreListedBeforeTheirOverride() throws Exception {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                Instant.parse("2014-01-01T00:00:00Z"), null, "Custom Diner", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        String body = mockMvc.perform(get("/settings/places/{id}/history-fragment", place.getId()).with(user(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body.indexOf("overridden")).isGreaterThanOrEqualTo(0);
        assertThat(body.indexOf("overridden")).isLessThan(body.indexOf(">custom<"));
    }

    @Test
    void editingTheCurrentPeriodChangesTheCategoryOfThePlace() throws Exception {
        PlaceHistoryEntry osmEntry = placeHistoryJdbcService.findCurrentOsmEntry(place.getId()).orElseThrow();
        PlaceHistoryEntry userEntry = placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                osmEntry.validFrom(), null, "Kunstfabrik Schlot", SignificantPlace.PlaceType.HOTEL,
                "Invalidenstraße 117", "Berlin", "de", null, PlaceHistoryEntry.Source.USER, null));

        mockMvc.perform(post("/settings/places/{id}/history/{entryId}/update", place.getId(), userEntry.id())
                        .with(csrf()).with(user(user))
                        .param("name", "Kunstfabrik Schlot")
                        .param("type", SignificantPlace.PlaceType.RESTAURANT.name())
                        .param("countryCode", "de")
                        .param("timezone", "Europe/Berlin"))
                .andExpect(status().isOk());

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.getType()).isEqualTo(SignificantPlace.PlaceType.RESTAURANT);
        assertThat(reloaded.getCountryCode()).isEqualTo("de");
    }
}
