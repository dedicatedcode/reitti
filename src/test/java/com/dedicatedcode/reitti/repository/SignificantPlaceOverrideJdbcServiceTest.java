package com.dedicatedcode.reitti.repository;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.PlaceInformationOverride;
import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geo.SignificantPlace.PlaceType;
import com.dedicatedcode.reitti.model.security.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@IntegrationTest
class SignificantPlaceOverrideJdbcServiceTest {

    @Autowired
    private SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;

    @Autowired
    private TestingService testingService;

    /**
     * Builds a {@link SignificantPlace} that is actually persisted, so that its
     * generated {@code id} satisfies the {@code significant_places_overrides.place_id}
     * foreign key. Hardcoding a place id like {@code 1L} is order/state dependent:
     * the referenced {@code significant_places} row may or may not exist in the
     * shared test container database, causing flaky FK violations.
     */
    private SignificantPlace persistedPlace(User user, String name, String address, String city, String countryCode,
                                            double latitude, double longitude, List<GeoPoint> polygon,
                                            PlaceType type, ZoneId timezone) {
        SignificantPlace created = testingService.newSignificantPlace(user, latitude, longitude, null);
        return created.withName(name)
                .withAddress(address)
                .withCity(city)
                .withCountryCode(countryCode)
                .withPolygon(polygon)
                .withType(type)
                .withTimezone(timezone);
    }

    @Test
    void testFindByUserAndPoint_ExistingOverride() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a GeoPoint
        GeoPoint point = new GeoPoint(40.7128, -74.0060); // Example: New York coordinates

        // Create a SignificantPlace with the override details
        SignificantPlace place = persistedPlace(user, "Home Override", "123 Main St", "New York", "US",
                40.7128, -74.0060, null, PlaceType.HOME, ZoneId.of("America/New_York"));

        // Insert the override using the service
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // Now test the find method
        Optional<PlaceInformationOverride> result = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point);

        assertTrue(result.isPresent());
        assertEquals("Home Override", result.get().name());
        assertEquals(PlaceType.HOME, result.get().category());
        assertEquals(ZoneId.of("America/New_York"), result.get().timezone());
    }

    @Test
    void testFindByUserAndPoint_NoOverride() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a GeoPoint that doesn't have an override
        GeoPoint point = new GeoPoint(51.5074, -0.1278); // Example: London coordinates

        // Test the find method
        Optional<PlaceInformationOverride> result = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point);

        assertFalse(result.isPresent());
    }

    @Test
    void testInsertOverride() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a SignificantPlace
        SignificantPlace place = persistedPlace(user, "Test Place", "123 Test St", "Test City", "US",
                40.7128, -74.0060, null, PlaceType.HOME, ZoneId.of("America/New_York"));

        // Insert the override
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // Verify by finding it
        GeoPoint point = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        Optional<PlaceInformationOverride> result = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point);

        assertTrue(result.isPresent());
        assertEquals("Test Place", result.get().name());
        assertEquals(PlaceType.HOME, result.get().category());
        assertEquals(ZoneId.of("America/New_York"), result.get().timezone());
    }

    @Test
    void testClearOverride() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a SignificantPlace
        SignificantPlace place = persistedPlace(user, "Test Place", "123 Test St", "Test City", "US",
                40.7128, -74.0060, null, PlaceType.HOME, ZoneId.of("America/New_York"));

        // Insert the override
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // Verify it exists
        GeoPoint point = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        Optional<PlaceInformationOverride> resultBeforeClear = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point);
        assertTrue(resultBeforeClear.isPresent());

        // Clear the override
        significantPlaceOverrideJdbcService.clear(user, place);

        // Verify it no longer exists
        Optional<PlaceInformationOverride> resultAfterClear = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point);
        assertFalse(resultAfterClear.isPresent());
    }

    @Test
    void testFindByUserAndPoint_Within5mRadius() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a SignificantPlace at a specific location
        SignificantPlace place = persistedPlace(user, "Nearby Override", "456 Nearby St", "Nearby City", "US",
                40.7128, -74.0060, null, PlaceType.WORK, ZoneId.of("America/New_York"));
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // Create a GeoPoint very close (within 5m) to the place
        GeoPoint closePoint = new GeoPoint(40.71281, -74.006056); // Approximately 5m away

        // Test that the override is found from the close point
        Optional<PlaceInformationOverride> result = significantPlaceOverrideJdbcService.findByUserAndPoint(user, closePoint);
        assertTrue(result.isPresent());
        assertEquals("Nearby Override", result.get().name());
    }

    @Test
    void testInsertOverride_DropsNearbyOverrides() {
        // Create a test user
        User user = testingService.randomUser();

        // Insert first override
        SignificantPlace place1 = persistedPlace(user, "First Override", "123 First St", "First City", "US",
                40.7128, -74.0060, null, PlaceType.HOME, ZoneId.of("America/New_York"));
        significantPlaceOverrideJdbcService.insertOverride(user, place1);

        // Verify first override exists
        GeoPoint point1 = new GeoPoint(place1.getLatitudeCentroid(), place1.getLongitudeCentroid());
        Optional<PlaceInformationOverride> result1 = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point1);
        assertTrue(result1.isPresent());

        // Insert second override very close (within 5m)
        SignificantPlace place2 = persistedPlace(user, "Second Override", "456 Second St", "Second City", "US",
                40.7128442, -74.0060, null, PlaceType.WORK, ZoneId.of("America/New_York"));
        significantPlaceOverrideJdbcService.insertOverride(user, place2);

        // Verify second override exists
        GeoPoint point2 = new GeoPoint(place2.getLatitudeCentroid(), place2.getLongitudeCentroid());
        Optional<PlaceInformationOverride> result2 = significantPlaceOverrideJdbcService.findByUserAndPoint(user, point2);
        assertTrue(result2.isPresent());
        assertEquals("Second Override", result2.get().name());
    }

    @Test
    void findByUserAndPoint_MatchesAPlaceRecreatedSomeMetersOffButNotANeighbour() {
        User user = testingService.randomUser();
        SignificantPlace place = persistedPlace(user, "Renamed", null, null, null,
                40.7128, -74.0060, null, PlaceType.SHOP, ZoneId.of("America/New_York"));
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // ~17m north: GPS jitter of a recreated place
        assertEquals("Renamed", significantPlaceOverrideJdbcService.findByUserAndPoint(user, new GeoPoint(40.71295, -74.0060)).map(PlaceInformationOverride::name).orElse(null));
        // ~45m north: a different place
        assertFalse(significantPlaceOverrideJdbcService.findByUserAndPoint(user, new GeoPoint(40.7132, -74.0060)).isPresent());
    }

    @Test
    void clear_RemovesTheOverrideOfThePlaceEvenIfItWasRecreatedSomeMetersOff() {
        User user = testingService.randomUser();
        significantPlaceOverrideJdbcService.insertOverride(user, persistedPlace(user, "Renamed", null, null, null,
                40.7128, -74.0060, null, PlaceType.SHOP, ZoneId.of("America/New_York")));

        SignificantPlace recreated = persistedPlace(user, "Renamed", null, null, null,
                40.71289, -74.0060, null, PlaceType.SHOP, ZoneId.of("America/New_York"));
        significantPlaceOverrideJdbcService.clear(user, recreated);

        assertFalse(significantPlaceOverrideJdbcService.findByUserAndPoint(user, recreated).isPresent());
    }

    @Test
    void testPolygonHandling() {
        // Create a test user
        User user = testingService.randomUser();

        // Create a polygon for the place (a simple rectangle around the center point)
        List<GeoPoint> polygon = List.of(
                new GeoPoint(40.7120, -74.0070), // Southwest corner
                new GeoPoint(40.7120, -74.0050), // Southeast corner
                new GeoPoint(40.7136, -74.0050), // Northeast corner
                new GeoPoint(40.7136, -74.0070), // Northwest corner
                new GeoPoint(40.7120, -74.0070)  // Close the polygon
        );

        // Create a SignificantPlace with a polygon
        SignificantPlace place = persistedPlace(user, "Polygon Place", "123 Polygon St", "Polygon City", "US",
                40.7128, -74.0060, polygon, PlaceType.WORK, ZoneId.of("America/New_York"));

        // Insert the override
        significantPlaceOverrideJdbcService.insertOverride(user, place);

        // Test finding by center point
        GeoPoint centerPoint = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        Optional<PlaceInformationOverride> result = significantPlaceOverrideJdbcService.findByUserAndPoint(user, centerPoint);

        assertTrue(result.isPresent());
        assertEquals("Polygon Place", result.get().name());
        assertEquals(PlaceType.WORK, result.get().category());
        assertEquals(ZoneId.of("America/New_York"), result.get().timezone());

        // Verify the polygon is returned correctly
        assertNotNull(result.get().polygon());
        assertEquals(5, result.get().polygon().size()); // Should have 5 points (including closing point)

        // Verify the polygon points match what we inserted
        List<GeoPoint> returnedPolygon = result.get().polygon();
        for (int i = 0; i < polygon.size(); i++) {
            assertEquals(polygon.get(i).latitude(), returnedPolygon.get(i).latitude(), 0.0001);
            assertEquals(polygon.get(i).longitude(), returnedPolygon.get(i).longitude(), 0.0001);
        }

        // Test finding by a point inside the polygon
        GeoPoint insidePoint = new GeoPoint(40.7128, -74.0060); // Should be inside the polygon
        Optional<PlaceInformationOverride> resultInside = significantPlaceOverrideJdbcService.findByUserAndPoint(user, insidePoint);
        assertTrue(resultInside.isPresent());
        assertEquals("Polygon Place", resultInside.get().name());

        // Test finding by a point outside the polygon but within 5m of center should still find it
        GeoPoint nearbyPoint = new GeoPoint(40.71281, -74.006056); // Close to center but outside polygon
        Optional<PlaceInformationOverride> resultNearby = significantPlaceOverrideJdbcService.findByUserAndPoint(user, nearbyPoint);
        assertTrue(resultNearby.isPresent());
        assertEquals("Polygon Place", resultNearby.get().name());
    }
}