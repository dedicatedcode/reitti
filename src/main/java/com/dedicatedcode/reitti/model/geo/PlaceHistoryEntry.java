package com.dedicatedcode.reitti.model.geo;

import java.time.Instant;
import java.util.Objects;

public record PlaceHistoryEntry(Long id,
                                Long placeId,
                                Instant validFrom,
                                Instant validTo,
                                String name,
                                SignificantPlace.PlaceType type,
                                String address,
                                String city,
                                String countryCode,
                                String osmSubtype,
                                Source source,
                                Long osmVersion,
                                Long version) {

    public enum Source {
        OSM,
        USER
    }

    public boolean isUserEntry() {
        return source == Source.USER;
    }

    public boolean covers(Instant instant) {
        if (instant == null) {
            return false;
        }
        boolean afterStart = validFrom == null || !validFrom.isAfter(instant);
        boolean beforeEnd = validTo == null || validTo.isAfter(instant);
        return afterStart && beforeEnd;
    }

    public PlaceHistoryEntry withId(Long id) {
        return new PlaceHistoryEntry(id, placeId, validFrom, validTo, name, type, address, city, countryCode, osmSubtype, source, osmVersion, version);
    }

    public PlaceHistoryEntry withPlaceId(Long placeId) {
        return new PlaceHistoryEntry(id, placeId, validFrom, validTo, name, type, address, city, countryCode, osmSubtype, source, osmVersion, version);
    }

    public PlaceHistoryEntry withValues(String name, SignificantPlace.PlaceType type, String address, String city,
                                        String countryCode, String osmSubtype) {
        return new PlaceHistoryEntry(id, placeId, validFrom, validTo, name, type, address, city, countryCode, osmSubtype, source, osmVersion, version);
    }

    public static PlaceHistoryEntry openEnded(Long placeId, String name, String address, String city, String countryCode, Source source) {
        return new PlaceHistoryEntry(null, placeId, null, null, name, null, address, city, countryCode, null, source, null, 1L);
    }

    public static PlaceHistoryEntry of(Long placeId, Instant validFrom, Instant validTo, String name, String address,
                                       String city, String countryCode, String osmSubtype, Source source, Long osmVersion) {
        return new PlaceHistoryEntry(null, placeId, validFrom, validTo, name, null, address, city, countryCode, osmSubtype, source, osmVersion, 1L);
    }

    public static PlaceHistoryEntry of(Long placeId, Instant validFrom, Instant validTo, String name,
                                       SignificantPlace.PlaceType type, String address, String city,
                                       String countryCode, String osmSubtype, Source source, Long osmVersion) {
        return new PlaceHistoryEntry(null, placeId, validFrom, validTo, name, type, address, city, countryCode, osmSubtype, source, osmVersion, 1L);
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        PlaceHistoryEntry that = (PlaceHistoryEntry) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }
}
