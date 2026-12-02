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
        if (place.isNameOverridden()) {
            return fallbackName(place);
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
        if (place.isCategoryOverridden()) {
            return place.getType();
        }
        return effectiveEntry(place, at)
                .map(PlaceHistoryEntry::type)
                .orElse(place.getType());
    }

    public String fallbackName(SignificantPlace place) {
        if (StringUtils.hasText(place.getName())) {
            return place.getName();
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
