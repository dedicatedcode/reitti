package com.dedicatedcode.reitti.controller.api;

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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class ProcessedVisitApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;

    private User user;
    private SignificantPlace place;

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    @BeforeEach
    void setUp() {
        this.user = testingService.randomUser();
        this.place = testingService.newSignificantPlace(user, 52.5, 13.4, "New Name");
        this.placeHistoryJdbcService.replaceOsmEntries(this.place.getId(), List.of(
                PlaceHistoryEntry.of(this.place.getId(), at("2012-01-01T00:00:00Z"), at("2015-01-01T00:00:00Z"),
                        "Old Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(this.place.getId(), at("2015-01-01T00:00:00Z"), null,
                        "New Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null)));
        this.testingService.createVisit(user, place, at("2014-06-01T08:00:00Z"), at("2014-06-01T10:00:00Z"));
    }

    @Test
    void returnsTheNameValidAtTheEndOfTheRange() throws Exception {
        mockMvc.perform(get("/api/v1/visits/{id}", user.getId())
                        .param("startDate", "2014-06-01T00:00:00")
                        .param("endDate", "2014-06-01T23:59:59")
                        .param("timezone", "UTC")
                        .with(user(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places[0].place.name").value("Old Name"));
    }

    @Test
    void returnsTheRenamedNameWhenTheRangeEndsAfterTheRename() throws Exception {
        mockMvc.perform(get("/api/v1/visits/{id}", user.getId())
                        .param("startDate", "2014-06-01T00:00:00")
                        .param("endDate", "2016-06-01T00:00:00")
                        .param("timezone", "UTC")
                        .with(user(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places[0].place.name").value("New Name"));
    }

    @Test
    void singleDateModeUsesTheEndOfTheDay() throws Exception {
        this.placeHistoryJdbcService.replaceOsmEntries(this.place.getId(), List.of(
                PlaceHistoryEntry.of(this.place.getId(), at("2012-01-01T00:00:00Z"), at("2014-06-01T09:00:00Z"),
                        "Old Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(this.place.getId(), at("2014-06-01T09:00:00Z"), null,
                        "New Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null)));

        mockMvc.perform(get("/api/v1/visits/{id}", user.getId())
                        .param("date", "2014-06-01")
                        .param("timezone", "UTC")
                        .with(user(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places[0].place.name").value("New Name"));
    }

    @Test
    void customPeriodAtTheRangeEndWins() throws Exception {
        this.placeHistoryJdbcService.insert(PlaceHistoryEntry.of(this.place.getId(),
                at("2014-01-01T00:00:00Z"), at("2014-12-31T23:59:59Z"),
                "Custom Name", SignificantPlace.PlaceType.HOTEL, null, "Berlin", "de", null,
                PlaceHistoryEntry.Source.USER, null));

        mockMvc.perform(get("/api/v1/visits/{id}", user.getId())
                        .param("startDate", "2014-06-01T00:00:00")
                        .param("endDate", "2014-06-01T23:59:59")
                        .param("timezone", "UTC")
                        .with(user(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places[0].place.name").value("Custom Name"));
    }
}
