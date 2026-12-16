package com.dedicatedcode.reitti.service.geocoding;

import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.repository.GeocodeServiceJdbcService;
import com.dedicatedcode.reitti.repository.GeocodingResponseJdbcService;
import com.dedicatedcode.reitti.service.I18nService;
import com.dedicatedcode.reitti.service.geocoding.services.GeoapifyResultHandler;
import com.dedicatedcode.reitti.service.geocoding.services.GeocodeJsonResultHandler;
import com.dedicatedcode.reitti.service.geocoding.services.NominatimRateLimiter;
import com.dedicatedcode.reitti.service.geocoding.services.PaikkaResultHandler;
import com.dedicatedcode.reitti.service.geocoding.services.PhotonResultHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultGeocodeServiceManagerTest {

    @Mock
    private GeocodeServiceJdbcService geocodeServiceJdbcService;

    @Mock
    private GeocodingResponseJdbcService geocodingResponseJdbcService;

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private I18nService i18nService;

    @Mock
    private NominatimRateLimiter nominatimRateLimiter;

    private DefaultGeocodeServiceManager geocodeServiceManager;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper();
        geocodeServiceManager = new DefaultGeocodeServiceManager(
                geocodeServiceJdbcService,
                geocodingResponseJdbcService,
                nominatimRateLimiter,
                restTemplate,
                objectMapper,
                Collections.singletonList(new PaikkaResultHandler()),
                i18nService,
                3
        );
    }

    @Test
    void shouldReturnEmptyWhenNoServicesAvailable() {
        // Given
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority())
                .thenReturn(Collections.emptyList());

        // When
        Optional<GeocodeResult> result = geocodeServiceManager.reverseGeocode(SignificantPlace.create(53.863149, 10.700927), true);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldHandleServiceErrorAndRecordIt() {
        // Given
        double latitude = 53.863149;
        double longitude = 10.700927;
        
        GeocodeService service = new GeocodeService(
                1L, "Failing Service", "http://fail.com?lat={lat}&lng={lng}",
                true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 1,
                1L);
        
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority())
                .thenReturn(List.of(service));
        
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new RuntimeException("Service unavailable"));

        // When
        Optional<GeocodeResult> result = geocodeServiceManager.reverseGeocode(SignificantPlace.create(latitude, longitude), true);

        // Then
        assertThat(result).isEmpty();
        verify(geocodeServiceJdbcService).save(any(GeocodeService.class));
    }

    @Test
    void shouldTryHigherPriorityServicesFirst() {
        // Given
        GeocodeService priority1 = new GeocodeService(1L, "P1", "http://p1.com?lat={lat}&lng={lng}", true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 1, 1L);
        GeocodeService priority2 = new GeocodeService(2L, "P2", "http://p2.com?lat={lat}&lng={lng}", true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 2, 1L);

        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(priority1, priority2));
        
        // Mock successful response for P1
        String successJson = "{\"results\": [{\"display_name\": \"Found\", \"type\": \"building\", \"address\": {\"street\": \"S\", \"city\": \"C\"}, \"hierarchy\": [{\"country_code\": \"FI\"}]}]}";
        when(restTemplate.exchange(startsWith("http://p1.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class))).thenReturn(ResponseEntity.ok(successJson));

        // When
        geocodeServiceManager.reverseGeocode(SignificantPlace.create(53.0, 10.0), true);

        // Then
        verify(restTemplate).exchange(startsWith("http://p1.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
        verify(restTemplate, Mockito.never()).exchange(startsWith("http://p2.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void shouldMoveToNextPriorityIfFirstGroupFails() {
        // Given
        GeocodeService priority1 = new GeocodeService(1L, "P1", "http://p1.com?lat={lat}&lng={lng}", true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 1, 1L);
        GeocodeService priority2 = new GeocodeService(2L, "P2", "http://p2.com?lat={lat}&lng={lng}", true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 2, 1L);

        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(priority1, priority2));

        // P1 fails
        when(restTemplate.exchange(startsWith("http://p1.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class))).thenThrow(new RuntimeException("P1 Down"));
        
        // P2 succeeds
        String successJson = "{\"results\": [{\"display_name\": \"Found\", \"type\": \"building\", \"address\": {\"street\": \"S\", \"city\": \"C\"}, \"hierarchy\": [{\"country_code\": \"FI\"}]}]}";
        when(restTemplate.exchange(startsWith("http://p2.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class))).thenReturn(ResponseEntity.ok(successJson));

        // When
        Optional<GeocodeResult> result = geocodeServiceManager.reverseGeocode(SignificantPlace.create(53.0, 10.0), true);

        // Then
        assertThat(result).isPresent();
        InOrder inOrder = Mockito.inOrder(restTemplate);
        inOrder.verify(restTemplate).exchange(startsWith("http://p1.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
        inOrder.verify(restTemplate).exchange(startsWith("http://p2.com"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void shouldParseNominatimReverseResponse() {
        // Given
        DefaultGeocodeServiceManager manager = new DefaultGeocodeServiceManager(
                geocodeServiceJdbcService,
                geocodingResponseJdbcService,
                nominatimRateLimiter,
                restTemplate,
                new ObjectMapper(),
                List.of(new GeoapifyResultHandler(), new GeocodeJsonResultHandler(), new PaikkaResultHandler(), new PhotonResultHandler()),
                i18nService,
                3
        );
        GeocodeService nominatim = new GeocodeService(1L, "Nominatim", "https://nominatim.openstreetmap.org", true, 0, null, null, GeocoderType.NOMINATIM, Map.of(), 3, 1L);
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(nominatim));
        when(nominatimRateLimiter.tryAcquire()).thenReturn(true);

        String nominatimJson = """
                {"type": "FeatureCollection", "geocoding": {"version": "0.1.0"}, "features": [{"type": "Feature",
                  "properties": {"geocoding": {"type": "house", "label": "Brandenburger Tor, 1, Pariser Platz, Mitte, Berlin, 10117, Deutschland",
                    "name": "Brandenburger Tor", "housenumber": "1", "postcode": "10117", "street": "Pariser Platz",
                    "district": "Mitte", "city": "Berlin", "country_code": "de"}},
                  "geometry": {"type": "Point", "coordinates": [13.3777034, 52.5162699]}}]}
                """;
        when(restTemplate.exchange(startsWith("https://nominatim.openstreetmap.org/reverse?format=geocodejson"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok(nominatimJson));

        // When
        Optional<GeocodeResult> result = manager.reverseGeocode(SignificantPlace.create(52.5163, 13.3777), true);

        // Then
        assertThat(result).isPresent();
        assertThat(result.get().label()).isEqualTo("Brandenburger Tor");
        assertThat(result.get().city()).isEqualTo("Berlin");
    }

    @Test
    void reverseHistoryCandidatesSkipsNonHistoryGeocoderAtLowerPriority() {
        DefaultGeocodeServiceManager manager = new DefaultGeocodeServiceManager(
                geocodeServiceJdbcService,
                geocodingResponseJdbcService,
                nominatimRateLimiter,
                restTemplate,
                new ObjectMapper(),
                List.of(new PaikkaResultHandler(), new GeocodeJsonResultHandler()),
                i18nService,
                3
        );
        GeocodeService nominatim = new GeocodeService(1L, "Nominatim", "http://nominatim.test",
                true, 0, null, null, GeocoderType.NOMINATIM, Map.of(), 1, 1L);
        GeocodeService paikka = new GeocodeService(2L, "Paikka", "http://paikka.test",
                true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 2, 1L);
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(nominatim, paikka));

        String paikkaJson = """
                {"results": [{"display_name": "Found", "type": "building", "address": {"street": "S", "city": "C"},
                  "hierarchy": [{"country_code": "FI"}], "id": 1, "osm_type": "node"}],
                  "metadata": {"historyEnabled": true}}
                """;
        when(restTemplate.exchange(contains("paikka.test"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok(paikkaJson));

        List<GeocodeResult> results = manager.reverseHistoryCandidates(SignificantPlace.create(52.53, 13.385));

        assertThat(results).isNotEmpty();
        verify(restTemplate, Mockito.never()).exchange(startsWith("http://nominatim.test"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
        verify(restTemplate).exchange(contains("paikka.test"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void reverseHistoryCandidatesReturnsEmptyWhenOnlyNonHistoryServicesEnabled() {
        GeocodeService nominatim = new GeocodeService(1L, "Nominatim", "http://nominatim.test",
                true, 0, null, null, GeocoderType.NOMINATIM, Map.of(), 1, 1L);
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(nominatim));

        List<GeocodeResult> results = geocodeServiceManager.reverseHistoryCandidates(SignificantPlace.create(52.53, 13.385));

        assertThat(results).isEmpty();
        verify(restTemplate, Mockito.never()).exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void addsHistoryParameterForPaikka() {
        DefaultGeocodeServiceManager manager = new DefaultGeocodeServiceManager(
                geocodeServiceJdbcService,
                geocodingResponseJdbcService,
                nominatimRateLimiter,
                restTemplate,
                new ObjectMapper(),
                List.of(new PaikkaResultHandler()),
                i18nService,
                3
        );
        GeocodeService service = new GeocodeService(9L, "Paikka", "http://paikka.test",
                true, 0, null, null, GeocoderType.PAIKKA, Map.of(), 1, 1L);
        when(geocodeServiceJdbcService.findByEnabledTrueOrderByPriority()).thenReturn(List.of(service));
        when(restTemplate.exchange(contains("history=merged"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"results\": [{\"display_name\": \"Found\"}]}"));

        manager.reverseGeocode(SignificantPlace.create(52.53, 13.385), true);

        verify(restTemplate).exchange(contains("http://paikka.test/api/v1/reverse?lat=52.53&lon=13.385&history=merged"),
                eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class));
    }
}
