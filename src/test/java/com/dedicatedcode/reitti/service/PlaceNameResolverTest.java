package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceOverrideJdbcService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class PlaceNameResolverTest {

    @Autowired
    private PlaceNameResolver placeNameResolver;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private SignificantPlaceJdbcService significantPlaceJdbcService;
    @Autowired
    private SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    @Autowired
    private TestingService testingService;

    private User user;
    private SignificantPlace place;

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    @BeforeEach
    void setUp() {
        this.user = testingService.randomUser();
        this.place = testingService.newSignificantPlace(user, 52.53, 13.385, "Current Name");
        this.placeHistoryJdbcService.replaceOsmEntries(this.place.getId(), List.of(
                PlaceHistoryEntry.of(this.place.getId(), at("2012-01-01T00:00:00Z"), at("2014-01-01T00:00:00Z"),
                        "Old Name", null, null, null, null, PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(this.place.getId(), at("2014-01-01T00:00:00Z"), null,
                        "Current Name", null, null, null, null, PlaceHistoryEntry.Source.OSM, null)));
    }

    @Test
    void resolvesTheNameValidAtTheGivenInstant() {
        assertThat(placeNameResolver.displayName(place, at("2013-06-01T00:00:00Z"))).isEqualTo("Old Name");
        assertThat(placeNameResolver.displayName(place, at("2015-06-01T00:00:00Z"))).isEqualTo("Current Name");
    }

    @Test
    void fallsBackToThePlaceNameWhenNothingMatches() {
        assertThat(placeNameResolver.displayName(place, at("2010-01-01T00:00:00Z"))).isEqualTo("Current Name");
    }

    @Test
    void customEntryWinsForItsPeriod() {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                at("2013-01-01T00:00:00Z"), at("2013-06-01T00:00:00Z"),
                "Custom Name", null, null, null, null, PlaceHistoryEntry.Source.USER, null));

        assertThat(placeNameResolver.displayName(place, at("2013-03-01T00:00:00Z"))).isEqualTo("Custom Name");
        assertThat(placeNameResolver.displayName(place, at("2013-08-01T00:00:00Z"))).isEqualTo("Old Name");
    }

    @Test
    void placeOverrideWinsForEveryInstant() {
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Always This Name"));

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(reloaded.isNameOverridden()).isTrue();
        assertThat(reloaded.getName()).isEqualTo("Always This Name");
        assertThat(placeNameResolver.displayName(reloaded, at("2013-06-01T00:00:00Z"))).isEqualTo("Always This Name");
        assertThat(placeNameResolver.displayName(reloaded, at("2030-06-01T00:00:00Z"))).isEqualTo("Always This Name");
    }

    @Test
    void currentNameFollowsTheStoredTimeline() {
        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(reloaded.getName()).isEqualTo("Current Name");
        assertThat(reloaded.isNameOverridden()).isFalse();
    }
}
