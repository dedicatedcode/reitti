package com.dedicatedcode.reitti.service.geocoding.history;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PlaceHistoryConsolidatorTest {

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    private static PlaceHistoryEntry entry(String from, String to, String name) {
        return PlaceHistoryEntry.of(null, from != null ? at(from) : null, to != null ? at(to) : null,
                name, null, null, null, null, PlaceHistoryEntry.Source.OSM, null);
    }

    @Test
    void mergesConsecutiveEntriesWithTheSameValues() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                entry("2012-01-01T00:00:00Z", "2013-01-01T00:00:00Z", "A"),
                entry("2013-01-01T00:00:00Z", "2014-01-01T00:00:00Z", "A"),
                entry("2014-01-01T00:00:00Z", "2015-01-01T00:00:00Z", "B")));

        assertThat(consolidated).hasSize(2);
        assertThat(consolidated.getFirst().name()).isEqualTo("A");
        assertThat(consolidated.getFirst().validFrom()).isEqualTo(at("2012-01-01T00:00:00Z"));
        assertThat(consolidated.getFirst().validTo()).isEqualTo(at("2014-01-01T00:00:00Z"));
        assertThat(consolidated.getLast().name()).isEqualTo("B");
    }

    @Test
    void mergesEntriesThatOnlyDifferInAddress() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                PlaceHistoryEntry.of(null, at("2012-01-01T00:00:00Z"), at("2013-01-01T00:00:00Z"),
                        "A", "Street 1", "Berlin", "DE", null, PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(null, at("2013-01-01T00:00:00Z"), at("2014-01-01T00:00:00Z"),
                        "A", "Street 2", "Berlin", "DE", null, PlaceHistoryEntry.Source.OSM, null)));

        assertThat(consolidated).hasSize(1);
        assertThat(consolidated.getFirst().validFrom()).isEqualTo(at("2012-01-01T00:00:00Z"));
        assertThat(consolidated.getFirst().address()).isEqualTo("Street 2");
    }

    @Test
    void mergesEntriesThatOnlyDifferInCity() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                PlaceHistoryEntry.of(null, at("2012-01-01T00:00:00Z"), at("2013-01-01T00:00:00Z"),
                        "A", "Street 1", "Berlin", "DE", null, PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(null, at("2013-01-01T00:00:00Z"), at("2014-01-01T00:00:00Z"),
                        "A", "Street 1", "Potsdam", "DE", null, PlaceHistoryEntry.Source.OSM, null)));

        assertThat(consolidated).hasSize(1);
        assertThat(consolidated.getFirst().validFrom()).isEqualTo(at("2012-01-01T00:00:00Z"));
        assertThat(consolidated.getFirst().validTo()).isEqualTo(at("2014-01-01T00:00:00Z"));
        assertThat(consolidated.getFirst().city()).isEqualTo("Potsdam");
    }

    @Test
    void keepsEntriesWithADifferentType() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                new PlaceHistoryEntry(null, null, at("2012-01-01T00:00:00Z"), at("2015-01-01T00:00:00Z"),
                        "A", SignificantPlace.PlaceType.RESTAURANT, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L),
                new PlaceHistoryEntry(null, null, at("2015-01-01T00:00:00Z"), null,
                        "A", SignificantPlace.PlaceType.HOTEL, null, null, null, null,
                        PlaceHistoryEntry.Source.OSM, null, 1L)));

        assertThat(consolidated).hasSize(2);
        assertThat(consolidated.getFirst().type()).isEqualTo(SignificantPlace.PlaceType.RESTAURANT);
        assertThat(consolidated.getLast().type()).isEqualTo(SignificantPlace.PlaceType.HOTEL);
    }

    @Test
    void mergesTypographicNameVariants() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                PlaceHistoryEntry.of(null, at("2012-01-01T00:00:00Z"), at("2015-01-01T00:00:00Z"),
                        "Cem's Diner", null, null, null, null, PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(null, at("2015-01-01T00:00:00Z"), null,
                        "Cem\u2019s  Diner", null, null, null, null, PlaceHistoryEntry.Source.OSM, null)));

        assertThat(consolidated).hasSize(1);
        assertThat(consolidated.getFirst().name()).isEqualTo("Cem\u2019s  Diner");
    }

    @Test
    void sortsByValidFromAndKeepsUnknownStartFirst() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                entry("2014-01-01T00:00:00Z", null, "B"),
                entry(null, "2012-01-01T00:00:00Z", "A")));

        assertThat(consolidated).hasSize(2);
        assertThat(consolidated.getFirst().name()).isEqualTo("A");
        assertThat(consolidated.getFirst().validFrom()).isNull();
        assertThat(consolidated.getLast().name()).isEqualTo("B");
    }

    @Test
    void mergesAcrossGapsWithIdenticalValues() {
        List<PlaceHistoryEntry> consolidated = PlaceHistoryConsolidator.consolidate(List.of(
                entry("2012-01-01T00:00:00Z", "2013-01-01T00:00:00Z", "A"),
                entry("2014-01-01T00:00:00Z", null, "A")));

        assertThat(consolidated).hasSize(1);
        assertThat(consolidated.getFirst().validFrom()).isEqualTo(at("2012-01-01T00:00:00Z"));
        assertThat(consolidated.getFirst().validTo()).isNull();
    }

    @Test
    void returnsEmptyForNoEntries() {
        assertThat(PlaceHistoryConsolidator.consolidate(List.of())).isEmpty();
        assertThat(PlaceHistoryConsolidator.consolidate(null)).isEmpty();
    }
}
