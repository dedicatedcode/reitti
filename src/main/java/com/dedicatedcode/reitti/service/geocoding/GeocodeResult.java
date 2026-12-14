package com.dedicatedcode.reitti.service.geocoding;

import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;

import java.util.List;

public record GeocodeResult(String label, String street, String houseNumber, String city, String postcode,
                            String district, String countryCode, SignificantPlace.PlaceType placeType,
                            SignificantPlace.PlaceIdentity identity,
                            List<PlaceHistoryEntry> history,
                            boolean historySupported,
                            boolean historyTruncated,
                            Double latitude,
                            Double longitude,
                            List<GeoPoint> boundary) {

    public GeocodeResult(String label, String street, String houseNumber, String city, String postcode,
                         String district, String countryCode, SignificantPlace.PlaceType placeType) {
        this(label, street, houseNumber, city, postcode, district, countryCode, placeType, null, List.of(), false, false, null, null, null);
    }

    public GeocodeResult withHistory(SignificantPlace.PlaceIdentity identity, List<PlaceHistoryEntry> history,
                                     boolean historySupported, boolean historyTruncated) {
        return new GeocodeResult(label, street, houseNumber, city, postcode, district, countryCode, placeType,
                identity, history, historySupported, historyTruncated, latitude, longitude, boundary);
    }

    public GeocodeResult withLocation(Double latitude, Double longitude) {
        return new GeocodeResult(label, street, houseNumber, city, postcode, district, countryCode, placeType,
                identity, history, historySupported, historyTruncated, latitude, longitude, boundary);
    }

    public GeocodeResult withBoundary(List<GeoPoint> boundary) {
        return new GeocodeResult(label, street, houseNumber, city, postcode, district, countryCode, placeType,
                identity, history, historySupported, historyTruncated, latitude, longitude, boundary);
    }
}