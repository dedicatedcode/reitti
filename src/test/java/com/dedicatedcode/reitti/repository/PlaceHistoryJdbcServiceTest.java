package com.dedicatedcode.reitti.repository;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class PlaceHistoryJdbcServiceTest {

    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private TestingService testingService;

    private User user;
    private SignificantPlace place;

    @BeforeEach
    void setUp() {
        this.user = testingService.randomUser();
        this.place = testingService.newSignificantPlace(user, 52.53, 13.385, "Initial");
    }

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    private static PlaceHistoryEntry osm(String from, String to, String name) {
        return PlaceHistoryEntry.of(null, from != null ? at(from) : null, to != null ? at(to) : null,
                name, null, null, null, null, PlaceHistoryEntry.Source.OSM, null);
    }

    @Test
    void createSeedsASingleOpenEntry() {
        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());

        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().name()).isEqualTo("Initial");
        assertThat(entries.getFirst().validFrom()).isNull();
        assertThat(entries.getFirst().validTo()).isNull();
        assertThat(entries.getFirst().source()).isEqualTo(PlaceHistoryEntry.Source.OSM);
    }

    @Test
    void replaceOsmEntriesStoresTimelineInOrder() {
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                osm("2012-01-01T00:00:00Z", "2014-01-01T00:00:00Z", "Old"),
                osm("2014-01-01T00:00:00Z", null, "New")));

        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());

        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).name()).isEqualTo("Old");
        assertThat(entries.get(1).name()).isEqualTo("New");
    }

    @Test
    void findsTheEntryValidAtAnInstant() {
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                osm("2012-01-01T00:00:00Z", "2014-01-01T00:00:00Z", "Old"),
                osm("2014-01-01T00:00:00Z", null, "New")));

        assertThat(placeHistoryJdbcService.findEffectiveAt(place.getId(), at("2013-06-01T00:00:00Z")))
                .map(PlaceHistoryEntry::name).contains("Old");
        assertThat(placeHistoryJdbcService.findEffectiveAt(place.getId(), at("2015-06-01T00:00:00Z")))
                .map(PlaceHistoryEntry::name).contains("New");
        assertThat(placeHistoryJdbcService.findEffectiveAt(place.getId(), at("2011-06-01T00:00:00Z")))
                .isEmpty();
    }

    @Test
    void userEntriesWinOverOsmEntries() {
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                osm("2012-01-01T00:00:00Z", "2014-01-01T00:00:00Z", "Old"),
                osm("2014-01-01T00:00:00Z", null, "New")));
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                at("2013-01-01T00:00:00Z"), at("2013-06-01T00:00:00Z"), "Custom", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        assertThat(placeHistoryJdbcService.findEffectiveAt(place.getId(), at("2013-03-01T00:00:00Z")))
                .map(PlaceHistoryEntry::name).contains("Custom");
        assertThat(placeHistoryJdbcService.findEffectiveAt(place.getId(), at("2013-08-01T00:00:00Z")))
                .map(PlaceHistoryEntry::name).contains("Old");
    }

    @Test
    void refreshingOsmEntriesKeepsUserEntries() {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                at("2013-01-01T00:00:00Z"), at("2013-06-01T00:00:00Z"), "Custom", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(osm("2012-01-01T00:00:00Z", null, "Fresh")));

        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());
        assertThat(entries).extracting(PlaceHistoryEntry::source)
                .containsExactlyInAnyOrder(PlaceHistoryEntry.Source.OSM, PlaceHistoryEntry.Source.USER);
        assertThat(entries).extracting(PlaceHistoryEntry::name).contains("Fresh", "Custom");
    }

    @Test
    void detectsOverlappingUserEntries() {
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                at("2013-01-01T00:00:00Z"), at("2013-06-01T00:00:00Z"), "Custom", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        assertThat(placeHistoryJdbcService.hasUserEntryOverlapping(place.getId(),
                at("2013-03-01T00:00:00Z"), at("2013-09-01T00:00:00Z"), null)).isTrue();
        assertThat(placeHistoryJdbcService.hasUserEntryOverlapping(place.getId(),
                at("2013-06-01T00:00:00Z"), at("2013-09-01T00:00:00Z"), null)).isFalse();
    }

    @Test
    void updatesAndDeletesUserEntries() {
        PlaceHistoryEntry created = placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(),
                at("2013-01-01T00:00:00Z"), at("2013-06-01T00:00:00Z"), "Custom", null, null, null, null,
                PlaceHistoryEntry.Source.USER, null));

        placeHistoryJdbcService.updateUserEntry(created.withValues("Renamed", null, null, null, null, null));

        Optional<PlaceHistoryEntry> updated = placeHistoryJdbcService.findByPlace(place.getId()).stream()
                .filter(PlaceHistoryEntry::isUserEntry)
                .findFirst();
        assertThat(updated).map(PlaceHistoryEntry::name).contains("Renamed");

        placeHistoryJdbcService.deleteUserEntry(created.id(), place.getId());

        assertThat(placeHistoryJdbcService.findByPlace(place.getId()))
                .noneMatch(PlaceHistoryEntry::isUserEntry);
    }
}
