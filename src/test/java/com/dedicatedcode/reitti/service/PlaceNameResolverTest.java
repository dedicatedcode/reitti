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
    private PlaceHistoryService placeHistoryService;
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
    void materializedCurrentValuesWinForTheCurrentPeriodOnly() {
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Always This Name"));
        placeHistoryService.materializeCurrent(user, place, "Always This Name", place.getType(), null, null, null);

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(reloaded.getName()).isEqualTo("Always This Name");
        assertThat(placeNameResolver.displayName(reloaded, java.time.Instant.now())).isEqualTo("Always This Name");
        assertThat(placeNameResolver.displayName(reloaded, at("2013-06-01T00:00:00Z"))).isEqualTo("Old Name");
    }

    @Test
    void currentNameFollowsTheStoredTimeline() {
        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(reloaded.getName()).isEqualTo("Current Name");
    }

    @Test
    void resolvesTheCategoryValidAtTheGivenInstant() {
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                new PlaceHistoryEntry(null, place.getId(), at("2012-01-01T00:00:00Z"), at("2016-01-01T00:00:00Z"),
                        "Cem's Diner", SignificantPlace.PlaceType.RESTAURANT, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L),
                new PlaceHistoryEntry(null, place.getId(), at("2016-01-01T00:00:00Z"), null,
                        "Cem's Diner", SignificantPlace.PlaceType.HOTEL, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L)));
        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(placeNameResolver.displayType(reloaded, at("2014-01-01T00:00:00Z")))
                .isEqualTo(SignificantPlace.PlaceType.RESTAURANT);
        assertThat(placeNameResolver.displayType(reloaded, at("2020-01-01T00:00:00Z")))
                .isEqualTo(SignificantPlace.PlaceType.HOTEL);
    }

    @Test
    void materializedCategoryWinsForTheCurrentPeriodOnly() {
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                new PlaceHistoryEntry(null, place.getId(), at("2012-01-01T00:00:00Z"), at("2020-01-01T00:00:00Z"),
                        "Cem's Diner", SignificantPlace.PlaceType.RESTAURANT, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L),
                new PlaceHistoryEntry(null, place.getId(), at("2020-01-01T00:00:00Z"), null,
                        "Cem's Diner", SignificantPlace.PlaceType.RESTAURANT, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L)));
        SignificantPlace hotel = significantPlaceJdbcService.updatePlaceSettings(user,
                significantPlaceJdbcService.findById(place.getId()).orElseThrow()
                        .withType(SignificantPlace.PlaceType.HOTEL));
        placeHistoryService.materializeCurrent(user, hotel, hotel.getName(), SignificantPlace.PlaceType.HOTEL, null, null, null);

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        assertThat(placeNameResolver.displayType(reloaded, java.time.Instant.now()))
                .isEqualTo(SignificantPlace.PlaceType.HOTEL);
        assertThat(placeNameResolver.displayType(reloaded, at("2013-06-01T00:00:00Z")))
                .isEqualTo(SignificantPlace.PlaceType.RESTAURANT);
    }

    @Test
    void endOfDayParsesDatesAndFallsBackOnGarbage() {
        Instant fallback = at("2013-06-01T00:00:00Z");

        assertThat(PlaceNameResolver.endOfDay(null, java.time.ZoneOffset.UTC, fallback)).isEqualTo(fallback);
        assertThat(PlaceNameResolver.endOfDay("  ", java.time.ZoneOffset.UTC, fallback)).isEqualTo(fallback);
        assertThat(PlaceNameResolver.endOfDay("not-a-date", java.time.ZoneOffset.UTC, fallback)).isEqualTo(fallback);
        assertThat(PlaceNameResolver.endOfDay("2025-01-01", java.time.ZoneOffset.UTC, fallback))
                .isEqualTo(at("2025-01-01T23:59:59Z"));
        assertThat(PlaceNameResolver.endOfDay("2025-01-01", java.time.ZoneId.of("Europe/Berlin"), fallback))
                .isEqualTo(at("2025-01-01T22:59:59Z"));
    }
}
