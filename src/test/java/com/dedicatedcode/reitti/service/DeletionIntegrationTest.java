package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocodingResponse;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.GeocodingResponseJdbcService;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.ProcessedVisitJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceOverrideJdbcService;
import com.dedicatedcode.reitti.repository.TripJdbcService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class DeletionIntegrationTest {

    @Autowired
    private UserService userService;
    @Autowired
    private TestingService testingService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private SignificantPlaceJdbcService placeJdbcService;
    @Autowired
    private SignificantPlaceOverrideJdbcService placeOverrideJdbcService;
    @Autowired
    private GeocodingResponseJdbcService geocodingResponseJdbcService;
    @Autowired
    private ProcessedVisitJdbcService processedVisitJdbcService;
    @Autowired
    private TripJdbcService tripJdbcService;

    private static Instant at(String value) {
        return Instant.parse(value);
    }

    private SignificantPlace placeWithContent(User user) {
        SignificantPlace place = testingService.newSignificantPlace(user, 52.5, 13.4, "Current Name");
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), List.of(
                PlaceHistoryEntry.of(place.getId(), at("2012-01-01T00:00:00Z"), at("2015-01-01T00:00:00Z"),
                        "Old Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null),
                PlaceHistoryEntry.of(place.getId(), at("2015-01-01T00:00:00Z"), null,
                        "Current Name", SignificantPlace.PlaceType.RESTAURANT, null, "Berlin", "de", null,
                        PlaceHistoryEntry.Source.OSM, null)));
        placeHistoryJdbcService.insert(PlaceHistoryEntry.of(place.getId(), at("2015-01-01T00:00:00Z"), null,
                "Custom Name", SignificantPlace.PlaceType.HOTEL, null, "Berlin", "de", null,
                PlaceHistoryEntry.Source.USER, null));
        placeOverrideJdbcService.insertOverride(user, place.withName("Custom Name"));
        geocodingResponseJdbcService.insert(new GeocodingResponse(place.getId(), "{}", "Paikka", Instant.now(),
                GeocodingResponse.GeocodingStatus.SUCCESS, null));
        return place;
    }

    private void addMetadataContent(User user) {
        Long deviceId = testingService.findDefaultDevice(user).id();
        jdbcTemplate.update("INSERT INTO location_metadata (user_id, context_type, time_range, metadata) VALUES (?, 'VISIT', tstzrange(?, ?), '{}'::jsonb)",
                user.getId(), java.sql.Timestamp.from(at("2024-01-01T00:00:00Z")), java.sql.Timestamp.from(at("2024-01-01T01:00:00Z")));
        jdbcTemplate.update("INSERT INTO timeline_overrides (user_id, device_id, start_time, end_time) VALUES (?, ?, ?, ?)",
                user.getId(), deviceId, java.sql.Timestamp.from(at("2024-01-01T00:00:00Z")), java.sql.Timestamp.from(at("2024-01-01T01:00:00Z")));
        jdbcTemplate.update("INSERT INTO reitti_integrations (user_id, url, token, color, enabled, created_at, version) VALUES (?, 'http://localhost', 'token', '#fff', true, now(), 1)",
                user.getId());
        jdbcTemplate.update("INSERT INTO magic_link_tokens (user_id, name, token_hash, access_level, created_at) VALUES (?, 'link', ?, 'FULL_ACCESS', now())",
                user.getId(), "hash-" + user.getId());
    }

    @Test
    void deletingAUserRemovesAllRelatedContent() {
        User user = testingService.randomUser();
        SignificantPlace place = placeWithContent(user);
        ProcessedVisit first = testingService.createVisit(user, place, at("2024-01-01T08:00:00Z"), at("2024-01-01T09:00:00Z"));
        ProcessedVisit second = testingService.createVisit(user, place, at("2024-01-01T10:00:00Z"), at("2024-01-01T11:00:00Z"));
        testingService.createTrip(user, first, second);
        addMetadataContent(user);

        userService.deleteUser(user);

        assertThat(count("significant_places", "user_id", user.getId())).isZero();
        assertThat(count("significant_place_history", "place_id", place.getId())).isZero();
        assertThat(count("significant_places_overrides", "user_id", user.getId())).isZero();
        assertThat(count("geocoding_response", "significant_place_id", place.getId())).isZero();
        assertThat(count("processed_visits", "user_id", user.getId())).isZero();
        assertThat(count("trips", "user_id", user.getId())).isZero();
        assertThat(count("location_metadata", "user_id", user.getId())).isZero();
        assertThat(count("timeline_overrides", "user_id", user.getId())).isZero();
        assertThat(count("reitti_integrations", "user_id", user.getId())).isZero();
        assertThat(count("magic_link_tokens", "user_id", user.getId())).isZero();
        assertThat(count("users", "id", user.getId())).isZero();
    }

    @Test
    void deletingAPlaceRemovesItsHistoryAndOverrides() {
        User user = testingService.randomUser();
        SignificantPlace place = placeWithContent(user);
        ProcessedVisit first = testingService.createVisit(user, place, at("2024-01-01T08:00:00Z"), at("2024-01-01T09:00:00Z"));
        ProcessedVisit second = testingService.createVisit(user, place, at("2024-01-01T10:00:00Z"), at("2024-01-01T11:00:00Z"));
        testingService.createTrip(user, first, second);

        tripJdbcService.deleteFor(user, List.of(place));
        processedVisitJdbcService.deleteFor(user, List.of(place));
        placeJdbcService.deleteForUser(user, List.of(place));

        assertThat(placeJdbcService.findById(place.getId())).isEmpty();
        assertThat(count("significant_place_history", "place_id", place.getId())).isZero();
        assertThat(count("significant_places_overrides", "user_id", user.getId())).isZero();
        assertThat(count("geocoding_response", "significant_place_id", place.getId())).isZero();
        assertThat(count("trips", "user_id", user.getId())).isZero();
        assertThat(count("processed_visits", "user_id", user.getId())).isZero();
    }

    @Test
    void deletingAPlaceKeepsOverridesThatAreNotLinkedToAPlace() {
        User user = testingService.randomUser();
        SignificantPlace place = placeWithContent(user);
        placeOverrideJdbcService.insertOverride(user, SignificantPlace.create(52.6, 13.5).withName("Detached"));

        placeJdbcService.deleteForUser(user, List.of(place));

        assertThat(count("significant_places_overrides", "user_id", user.getId())).isEqualTo(1);
    }

    private int count(String table, String column, long value) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
        return count != null ? count : 0;
    }
}
