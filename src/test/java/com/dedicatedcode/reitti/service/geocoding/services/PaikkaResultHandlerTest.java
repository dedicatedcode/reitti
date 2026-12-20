package com.dedicatedcode.reitti.service.geocoding.services;

import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PaikkaResultHandlerTest {

    private final PaikkaResultHandler handler = new PaikkaResultHandler();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void testCanHandle() {
        assertTrue(handler.canHandle(GeocoderType.PAIKKA));
    }

    @Test
    void testHandleSuccess() throws Exception {
        String json = """
                {
                  "results": [
                    {
                      "display_name": "Test Location",
                      "type": "building",
                      "distance_km": 0.1,
                      "address": {
                        "street": "Main Street",
                        "house_number": "10",
                        "postcode": "00100",
                        "city": "Helsinki"
                      },
                      "hierarchy": [
                        {"level": 10, "name": "Keskusta"},
                        {"level": 2, "country_code": "FI"}
                      ]
                    }
                  ]
                }
                """;

        List<GeocodeResult> result = handler.handle(mapper.readTree(json));

        assertFalse(result.isEmpty());
        assertEquals("Test Location", result.getFirst().label());
        assertEquals("Main Street", result.getFirst().street());
        assertEquals("Helsinki", result.getFirst().city());
        assertEquals("fi", result.getFirst().countryCode());
    }
    @Test
    void testHandleShopFirst() throws Exception {
        InputStream is = getClass().getResourceAsStream("/data/geocoding/paikka/shop_first.json");
        assertNotNull(is, "Test resource not found");

        List<GeocodeResult> result = handler.handle(mapper.readTree(is));

        assertFalse(result.isEmpty(), "Expected a result");
        String label = result.getFirst().label();
        assertEquals("Sofia Spa", label, "Expected a shop, but got: " + label);
        assertEquals(SignificantPlace.PlaceType.OTHER, result.getFirst().placeType());
        assertNull(result.getFirst().boundary(), "Sofia Spa has no boundary");
    }

    @Test
    void extractsBoundaryAsOpenRing() throws Exception {
        InputStream is = getClass().getResourceAsStream("/data/geocoding/paikka/shop_first.json");
        assertNotNull(is, "Test resource not found");

        List<GeocodeResult> results = handler.handle(mapper.readTree(is));

        GeocodeResult withBoundary = results.stream()
                .filter(r -> r.boundary() != null && !r.boundary().isEmpty())
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected at least one result with a boundary"));

        assertTrue(withBoundary.boundary().size() >= 3);
        GeoPoint first = withBoundary.boundary().get(0);
        GeoPoint last = withBoundary.boundary().get(withBoundary.boundary().size() - 1);
        assertFalse(first.latitude() == last.latitude() && first.longitude() == last.longitude(),
                "Boundary should be an open ring without a duplicated closing point");
        assertNotNull(withBoundary.latitude());
        assertNotNull(withBoundary.longitude());
    }

    @Test
    void parsesHistoryTimelineAndIdentity() throws Exception {
        InputStream is = getClass().getResourceAsStream("/data/geocoding/paikka/history_merged.json");
        assertNotNull(is, "Test resource not found");

        List<GeocodeResult> results = handler.handle(mapper.readTree(is));

        assertFalse(results.isEmpty());
        GeocodeResult result = results.getFirst();
        assertNotNull(result.identity());
        assertEquals("node", result.identity().osmType());
        assertEquals(1731268880L, result.identity().osmId());
        assertEquals(11L, result.identity().osmVersion());
        assertTrue(result.historySupported());
        assertFalse(result.historyTruncated());

        assertEquals(4, result.history().size());
        assertEquals("Jazz Club Sclot", result.history().getFirst().name());
        assertEquals(java.time.Instant.parse("2012-04-25T23:46:46Z"), result.history().getFirst().validFrom());
        assertEquals("Kunstfabrik Schlot", result.history().getLast().name());
        assertNull(result.history().getLast().validTo());
        assertEquals("Schlegelstraße 26, 10115 Berlin", result.history().getFirst().address());
    }

    @Test
    void keepsTheCountryCodeWhenAnotherLevelTwoNodeHasNone() throws Exception {
        String json = """
                {
                  "results": [
                    {
                      "display_name": "Test Location",
                      "type": "amenity",
                      "distance_km": 0.1,
                      "address": {"city": "Berlin", "country": "DE", "postcode": "10437"},
                      "hierarchy": [
                        {"level": 1, "name": "European Union", "country_code": ""},
                        {"level": 2, "name": "Deutschland", "country_code": "DE"},
                        {"level": 2, "name": "Germany (Landmass)", "country_code": ""},
                        {"level": 10, "name": "Prenzlauer Berg"}
                      ]
                    }
                  ]
                }
                """;

        List<GeocodeResult> result = handler.handle(mapper.readTree(json));

        assertFalse(result.isEmpty());
        assertEquals("de", result.getFirst().countryCode());
    }

    @Test
    void readsLowercasedCountryFromTheHistoryAddress() throws Exception {
        String json = """
                {
                  "metadata": {"historyEnabled": true},
                  "results": [
                    {
                      "display_name": "Cem Grill",
                      "type": "amenity",
                      "subtype": "fast_food",
                      "distance_km": 0.1,
                      "address": {"city": "Berlin", "country": "DE", "postcode": "10437", "house_number": "1"},
                      "hierarchy": [{"level": 2, "name": "Deutschland", "country_code": "DE"}],
                      "history": [
                        {"valid_from": "2020-06-19T18:45:30Z", "valid_to": null, "version": 13,
                         "type": "amenity", "subtype": "fast_food",
                         "names": {"default": "Cem Grill"},
                         "address": {"city": "Berlin", "country": "DE", "postcode": "10437", "house_number": "1"}}
                      ]
                    }
                  ]
                }
                """;

        List<GeocodeResult> results = handler.handle(mapper.readTree(json));

        assertFalse(results.isEmpty());
        assertEquals("de", results.getFirst().history().getFirst().countryCode());
    }

    @Test
    void doesNotFailWithoutHistorySupport() throws Exception {
        String json = """
                {
                  "metadata": {"historyEnabled": false},
                  "results": [
                    {"display_name": "Plain", "type": "shop", "distance_km": 0.1}
                  ]
                }
                """;

        List<GeocodeResult> results = handler.handle(mapper.readTree(json));

        assertFalse(results.isEmpty());
        assertFalse(results.getFirst().historySupported());
        assertNull(results.getFirst().identity());
        assertTrue(results.getFirst().history().isEmpty());
    }

    @Test
    void fallsBackToStreetAddressWhenHistoryEntryHasNoNames() throws Exception {
        String json = """
                {
                  "metadata": {"historyEnabled": true},
                  "results": [
                    {
                      "id": 42,
                      "osm_type": "way",
                      "display_name": "Moltkestraße 27",
                      "type": "building",
                      "distance_km": 0.01,
                      "address": {"street": "Moltkestraße", "house_number": "27", "postcode": "23564", "city": "Lübeck", "country": "DE"},
                      "hierarchy": [{"level": 2, "name": "Deutschland", "country_code": "DE"}],
                      "history": [
                        {"valid_from": "2018-01-01T00:00:00Z", "valid_to": null, "version": 2,
                         "type": "building",
                         "names": {},
                         "address": {"street": "Moltkestraße", "house_number": "27", "postcode": "23564", "city": "Lübeck", "country": "DE"}}
                      ]
                    }
                  ]
                }
                """;

        List<GeocodeResult> results = handler.handle(mapper.readTree(json));

        assertFalse(results.isEmpty());
        assertEquals("Moltkestraße 27", results.getFirst().label());
        assertEquals(1, results.getFirst().history().size());
        assertEquals("Moltkestraße 27", results.getFirst().history().getFirst().name());
        assertEquals("Lübeck", results.getFirst().history().getFirst().city());
    }

    @Test
    void prefersCloserBuildingOverDistantAmenity() throws Exception {
        String json = """
                {
                  "query": {"lat": 39.56642069550868, "lon": -104.98566104611733},
                  "results": [
                    {
                      "id": 329402423,
                      "osm_type": "way",
                      "display_name": "Waffle House",
                      "type": "building",
                      "subtype": "restaurant",
                      "distance_km": 0.01,
                      "address": {"street": "East County Line Road", "house_number": "201", "city": "Littleton"},
                      "boundary": {
                        "type": "Polygon",
                        "coordinates": [[
                          [-104.9856803, 39.5665287],
                          [-104.9855356, 39.5665287],
                          [-104.9855402, 39.5663991],
                          [-104.9856126, 39.5664045],
                          [-104.9856149, 39.5663865],
                          [-104.9856873, 39.5663865],
                          [-104.9856803, 39.5665287]
                        ]]
                      }
                    },
                    {
                      "id": 12077677423,
                      "osm_type": "node",
                      "display_name": "Haveli Indian Cuisine",
                      "type": "amenity",
                      "subtype": "restaurant",
                      "distance_km": 0.13,
                      "address": {"street": "East County Line Road", "house_number": "301"}
                    }
                  ]
                }
                """;

        List<GeocodeResult> results = handler.handle(mapper.readTree(json));

        assertEquals(2, results.size());
        assertEquals("Waffle House", results.getFirst().label());
        assertEquals(SignificantPlace.PlaceType.RESTAURANT, results.getFirst().placeType());
    }

    @Test
    void prefersContainingPolygonAndPoiTypeWithinSameDistanceBucket() throws Exception {
        String json = """
                {
                  "query": {"lat": 39.56645, "lon": -104.98561},
                  "results": [
                    {
                      "display_name": "East County Line Road 201",
                      "type": "building",
                      "subtype": "yes",
                      "distance_km": 0.01,
                      "address": {"street": "East County Line Road", "house_number": "201"},
                      "boundary": {
                        "type": "Polygon",
                        "coordinates": [[
                          [-104.98570, 39.56655],
                          [-104.98550, 39.56655],
                          [-104.98550, 39.56635],
                          [-104.98570, 39.56635],
                          [-104.98570, 39.56655]
                        ]]
                      }
                    },
                    {
                      "display_name": "Nearby Bus Stop",
                      "type": "public_transport",
                      "subtype": "platform",
                      "distance_km": 0.01,
                      "address": {"street": "East County Line Road"}
                    },
                    {
                      "display_name": "Waffle House",
                      "type": "amenity",
                      "subtype": "restaurant",
                      "distance_km": 0.01,
                      "address": {"street": "East County Line Road", "house_number": "201"},
                      "boundary": {
                        "type": "Polygon",
                        "coordinates": [[
                          [-104.98570, 39.56655],
                          [-104.98550, 39.56655],
                          [-104.98550, 39.56635],
                          [-104.98570, 39.56635],
                          [-104.98570, 39.56655]
                        ]]
                      }
                    }
                  ]
                }
                """;

        List<GeocodeResult> results = handler.handle(mapper.readTree(json));

        assertEquals(3, results.size());
        assertEquals("Waffle House", results.get(0).label());
        assertEquals("East County Line Road 201", results.get(1).label());
        assertEquals("Nearby Bus Stop", results.get(2).label());
    }
}
