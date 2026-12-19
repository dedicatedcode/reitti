package com.dedicatedcode.reitti.service.geocoding;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceOverrideJdbcService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;

@IntegrationTest
class BulkReverseGeocodingJobTest {

    @Autowired
    private TestingService testingService;
    @Autowired
    private SignificantPlaceJdbcService significantPlaceJdbcService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    @Autowired
    private BulkReverseGeocodingJob bulkReverseGeocodingJob;

    @MockitoBean
    private GeocodeServiceManager geocodeServiceManager;

    private User user;

    @BeforeEach
    void setUp() {
        user = testingService.randomUser();
    }

    @Test
    void reGeocodeAll_WithoutGeocoderResult_KeepsAllExistingInformation() {
        SignificantPlace place = testingService.newSignificantPlace(user, 53.3, 9.4, "Own Place");
        placeHistoryJdbcService.replaceCurrentOsmValues(place.getId(), place.getName(), "Existing Address", "City", "DE");
        significantPlaceJdbcService.updatePlaceSettings(user, place.withGeocoded(true));
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Custom Name"));
        place = significantPlaceJdbcService.findById(place.getId()).orElseThrow();

        when(geocodeServiceManager.reverseGeocode(any(), anyBoolean())).thenReturn(Optional.empty());

        bulkReverseGeocodingJob.execute(new BulkReverseGeocodingJob.TaskData(user.getUsername(), true));

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.isGeocoded()).isTrue();
        assertThat(reloaded.getAddress()).isEqualTo("Existing Address");
        assertThat(significantPlaceOverrideJdbcService.findByUserAndPoint(user, reloaded)).isPresent();
        assertThat(placeHistoryJdbcService.countByPlace(place.getId())).isEqualTo(1);
    }

    @Test
    void scheduleGeocoding_WithoutGeocoderResult_KeepsAllExistingInformation() {
        SignificantPlace place = testingService.newSignificantPlace(user, 53.3, 9.4, "Own Place");
        placeHistoryJdbcService.replaceCurrentOsmValues(place.getId(), place.getName(), "Existing Address", "City", "DE");

        // newly created place has geocoded = false, history entry is untouched so far
        place = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(place.isGeocoded()).isFalse();

        when(geocodeServiceManager.reverseGeocode(any(), anyBoolean())).thenReturn(Optional.empty());

        bulkReverseGeocodingJob.execute(new BulkReverseGeocodingJob.TaskData(user.getUsername(), false));

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.isGeocoded()).isFalse();
        assertThat(reloaded.getAddress()).isEqualTo("Existing Address");
        assertThat(placeHistoryJdbcService.countByPlace(place.getId())).isEqualTo(1);
    }

    @Test
    void reGeocodeAll_WithGeocoderResult_KeepsCustomOverrides() {
        SignificantPlace place = testingService.newSignificantPlace(user, 53.3, 9.4, "Own Place");
        placeHistoryJdbcService.replaceCurrentOsmValues(place.getId(), place.getName(), "Old Address", "City", "DE");
        significantPlaceJdbcService.updatePlaceSettings(user, place.withGeocoded(true));
        significantPlaceOverrideJdbcService.insertOverride(user, place.withName("Custom Name"));

        when(geocodeServiceManager.reverseGeocode(any(), anyBoolean())).thenReturn(Optional.of(
                new GeocodeResult("Test Street 1", "Test Street", "1", "Test City", "12345",
                        "Test District", "DE", SignificantPlace.PlaceType.OTHER)));

        bulkReverseGeocodingJob.execute(new BulkReverseGeocodingJob.TaskData(user.getUsername(), true));

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.isGeocoded()).isTrue();
        assertThat(reloaded.getAddress()).isEqualTo("Test Street 1, 12345 Test City");
        // custom overrides are preserved (Option A): the override row still exists
        assertThat(significantPlaceOverrideJdbcService.findByUserAndPoint(user, reloaded)).isPresent();
    }

    @Test
    void reGeocodeAll_WithGeocoderResult_PreservesTypeOnlyOverride() {
        SignificantPlace place = testingService.newSignificantPlace(user, 53.3, 9.4, "Own Place");
        significantPlaceJdbcService.updatePlaceSettings(user, place.withType(SignificantPlace.PlaceType.HOME).withGeocoded(true));
        significantPlaceOverrideJdbcService.insertTypeOverride(user, place.withType(SignificantPlace.PlaceType.HOME));

        when(geocodeServiceManager.reverseGeocode(any(), anyBoolean())).thenReturn(Optional.of(
                new GeocodeResult("Test Street 1", "Test Street", "1", "Test City", "12345",
                        "Test District", "DE", SignificantPlace.PlaceType.RESTAURANT)));

        bulkReverseGeocodingJob.execute(new BulkReverseGeocodingJob.TaskData(user.getUsername(), true));

        SignificantPlace reloaded = significantPlaceJdbcService.findById(place.getId()).orElseThrow();
        assertThat(reloaded.isGeocoded()).isTrue();
        assertThat(reloaded.getName()).isEqualTo("Test Street 1");
        assertThat(reloaded.getAddress()).isEqualTo("Test Street 1, 12345 Test City");
        assertThat(reloaded.getType()).isEqualTo(SignificantPlace.PlaceType.HOME);
    }
}