package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.Optional;

@Service
public class PlaceNameResolver {

    private final PlaceHistoryJdbcService placeHistoryJdbcService;

    public PlaceNameResolver(PlaceHistoryJdbcService placeHistoryJdbcService) {
        this.placeHistoryJdbcService = placeHistoryJdbcService;
    }

    public Optional<PlaceHistoryEntry> effectiveEntry(SignificantPlace place, Instant at) {
        if (place == null || place.getId() == null || at == null) {
            return Optional.empty();
        }
        return placeHistoryJdbcService.findEffectiveAt(place.getId(), at);
    }

    public String displayName(SignificantPlace place, Instant at) {
        if (place == null) {
            return "";
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::name)
                .filter(StringUtils::hasText)
                .orElseGet(() -> fallbackName(place));
    }

    public SignificantPlace.PlaceType displayType(SignificantPlace place, Instant at) {
        if (place == null) {
            return SignificantPlace.PlaceType.OTHER;
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::type)
                .orElse(place.getType());
    }

    public String displayAddress(SignificantPlace place, Instant at) {
        if (place == null) {
            return "";
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::address)
                .filter(StringUtils::hasText)
                .orElse(place.getAddress());
    }

    public String displayCity(SignificantPlace place, Instant at) {
        if (place == null) {
            return "";
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::city)
                .filter(StringUtils::hasText)
                .orElse(place.getCity());
    }

    public String displayCountryCode(SignificantPlace place, Instant at) {
        if (place == null) {
            return "";
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::countryCode)
                .filter(StringUtils::hasText)
                .orElse(place.getCountryCode());
    }

    public String fallbackName(SignificantPlace place) {
        if (StringUtils.hasText(place.getName())) {
            return place.getName();
        }
        if (StringUtils.hasText(place.getAddress())) {
            return place.getAddress();
        }
        if (StringUtils.hasText(place.getCity())) {
            return place.getCity();
        }
        if (place.getLatitudeCentroid() == null || place.getLongitudeCentroid() == null) {
            return "";
        }
        return String.format(java.util.Locale.ROOT, "%.4f, %.4f", place.getLatitudeCentroid(), place.getLongitudeCentroid());
    }
}
