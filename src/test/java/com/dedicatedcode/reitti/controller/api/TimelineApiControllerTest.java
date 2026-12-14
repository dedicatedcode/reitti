package com.dedicatedcode.reitti.controller.api;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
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
class TimelineApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    @Test
    void timelineUsesTheNameValidAtTheEndOfTheSelectedRange() throws Exception {
        User user = testingService.randomUser();
        SignificantPlace place = testingService.newSignificantPlace(user, 52.5, 13.4, "New Name");
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                PlaceHistoryEntry.of(place.getId(), at("2012-01-01T00:00:00Z"), at("2014-06-01T09:00:00Z"),
                        "Old Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(place.getId(), at("2014-06-01T09:00:00Z"), null,
                        "New Name", SignificantPlace.PlaceType.HOTEL, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null)));
        testingService.createVisit(user, place, at("2014-06-01T08:00:00Z"), at("2014-06-01T10:00:00Z"));

        mockMvc.perform(get("/api/v1/timeline")
                        .param("date", "2014-06-01")
                        .param("timezone", "UTC")
                        .with(user(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].displayName").value("New Name"))
                .andExpect(jsonPath("$[0].place.name").value("New Name"));
    }
}
