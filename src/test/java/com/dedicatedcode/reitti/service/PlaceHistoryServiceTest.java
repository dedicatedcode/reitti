package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class PlaceHistoryServiceTest {

    private static final SignificantPlace.PlaceIdentity FLIP_IDENTITY = new SignificantPlace.PlaceIdentity("node", 1L, 1L);
    private static final SignificantPlace.PlaceIdentity DINER_IDENTITY = new SignificantPlace.PlaceIdentity("node", 2L, 5L);

    private static GeocodeResult candidate(String label, SignificantPlace.PlaceIdentity identity) {
        return new GeocodeResult(label, null, null, null, null, null, null, SignificantPlace.PlaceType.OTHER)
                .withHistory(identity, List.of(), true, false);
    }

    @Test
    void prefersTheMatchingIdentity() {
        List<GeocodeResult> candidates = List.of(candidate("Flip", FLIP_IDENTITY), candidate("Cem’s Diner", DINER_IDENTITY));

        Optional<GeocodeResult> selected = PlaceHistoryService.selectCandidate(candidates, DINER_IDENTITY, "Flip");

        assertThat(selected).map(GeocodeResult::label).contains("Cem’s Diner");
    }

    @Test
    void fallsBackToThePlaceNameWhenNoIdentityMatches() {
        List<GeocodeResult> candidates = List.of(candidate("Flip", FLIP_IDENTITY), candidate("Cem’s Diner", DINER_IDENTITY));

        Optional<GeocodeResult> selected = PlaceHistoryService.selectCandidate(candidates, null, "cem’s   diner");

        assertThat(selected).map(GeocodeResult::label).contains("Cem’s Diner");
    }

    @Test
    void fallsBackToTheBestCandidate() {
        List<GeocodeResult> candidates = List.of(candidate("Flip", FLIP_IDENTITY), candidate("Cem’s Diner", DINER_IDENTITY));

        Optional<GeocodeResult> selected = PlaceHistoryService.selectCandidate(candidates, null, "Somewhere else");

        assertThat(selected).map(GeocodeResult::label).contains("Flip");
    }

    @Test
    void returnsEmptyWithoutCandidates() {
        assertThat(PlaceHistoryService.selectCandidate(List.of(), DINER_IDENTITY, "Cem’s Diner")).isEmpty();
        assertThat(PlaceHistoryService.selectCandidate(null, null, null)).isEmpty();
    }

    @Test
    void normalizesNamesForMatching() {
        assertThat(PlaceHistoryService.normalize("  Cem’s   Diner ")).isEqualTo("cem’s diner");
        assertThat(PlaceHistoryService.normalize("   ")).isNull();
        assertThat(PlaceHistoryService.normalize(null)).isNull();
    }
}
