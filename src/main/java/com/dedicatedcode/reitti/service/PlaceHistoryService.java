package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

@Service
public class PlaceHistoryService {

    private static final Logger log = LoggerFactory.getLogger(PlaceHistoryService.class);

    private final PlaceHistoryJdbcService placeHistoryJdbcService;
    private final SignificantPlaceJdbcService significantPlaceJdbcService;
    private final GeocodeServiceManager geocodeServiceManager;

    public PlaceHistoryService(PlaceHistoryJdbcService placeHistoryJdbcService,
                               SignificantPlaceJdbcService significantPlaceJdbcService,
                               GeocodeServiceManager geocodeServiceManager) {
        this.placeHistoryJdbcService = placeHistoryJdbcService;
        this.significantPlaceJdbcService = significantPlaceJdbcService;
        this.geocodeServiceManager = geocodeServiceManager;
    }

    @Transactional
    public void replaceOsmHistory(Long placeId, GeocodeResult result) {
        if (placeId == null) {
            return;
        }
        List<PlaceHistoryEntry> entries = result.history();
        if (entries.isEmpty()) {
            entries = List.of(new PlaceHistoryEntry(null, placeId, null, null,
                    result.label(), result.placeType(), formattedAddress(result), result.city(), result.countryCode(),
                    null, PlaceHistoryEntry.Source.OSM, null, 1L));
        }
        placeHistoryJdbcService.replaceOsmEntries(placeId, entries);
    }

    @Transactional
    public boolean refresh(User user, SignificantPlace place) {
        Optional<GeocodeResult> candidate = resolveCandidate(place);
        if (candidate.isEmpty()) {
            return false;
        }
        replaceOsmHistory(place.getId(), candidate.get());
        significantPlaceJdbcService.updatePlaceSettings(user, withHistoryState(place, candidate.get()));
        log.info("Refreshed place history for place [{}]", place.getId());
        return true;
    }

    @Transactional
    public SignificantPlace applyResult(User user, SignificantPlace place,
                                        SignificantPlace.PlaceIdentity identity,
                                        String name, String address, String city, String countryCode,
                                        List<PlaceHistoryEntry> history,
                                        boolean historySupported, boolean historyTruncated) {
        List<PlaceHistoryEntry> entries;
        if (history != null && !history.isEmpty()) {
            entries = history.stream()
                    .map(entry -> new PlaceHistoryEntry(null, place.getId(),
                            entry.validFrom(), entry.validTo(),
                            entry.name(), entry.type(), entry.address(), entry.city(), entry.countryCode(),
                            entry.osmSubtype(), PlaceHistoryEntry.Source.OSM, entry.osmVersion(), 1L))
                    .toList();
        } else {
            entries = List.of(new PlaceHistoryEntry(null, place.getId(), null, null,
                    name, place.getType(), address, city, countryCode,
                    null, PlaceHistoryEntry.Source.OSM, null, 1L));
        }
        placeHistoryJdbcService.replaceOsmEntries(place.getId(), entries);

        SignificantPlace updated = place
                .withIdentity(identity)
                .withHistoryStatus(historySupported
                        ? SignificantPlace.HistoryStatus.OK
                        : SignificantPlace.HistoryStatus.UNSUPPORTED)
                .withHistoryTruncated(historyTruncated)
                .withHistorySyncedAt(Instant.now());
        return significantPlaceJdbcService.updatePlaceSettings(user, updated);
    }

    Optional<GeocodeResult> resolveCandidate(SignificantPlace place) {
        List<GeocodeResult> candidates = geocodeServiceManager.reverseHistoryCandidates(place);
        return selectCandidate(candidates, place.getIdentity(), place.getName());
    }

    static Optional<GeocodeResult> selectCandidate(List<GeocodeResult> candidates,
                                                   SignificantPlace.PlaceIdentity identity,
                                                   String placeName) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        if (identity != null) {
            for (GeocodeResult candidate : candidates) {
                if (sameEntity(identity, candidate.identity())) {
                    return Optional.of(candidate);
                }
            }
        }
        String wanted = normalize(placeName);
        if (wanted != null) {
            for (GeocodeResult candidate : candidates) {
                if (wanted.equals(normalize(candidate.label()))) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.of(candidates.getFirst());
    }

    private static boolean sameEntity(SignificantPlace.PlaceIdentity left, SignificantPlace.PlaceIdentity right) {
        return left != null && right != null
                && Objects.equals(left.osmType(), right.osmType())
                && Objects.equals(left.osmId(), right.osmId());
    }

    static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    @Transactional
    public void materializeCurrent(SignificantPlace place, String name,
                                   SignificantPlace.PlaceType type, String address, String city, String countryCode) {
        if (place == null || place.getId() == null) {
            return;
        }
        Instant now = Instant.now();
        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());

        Optional<PlaceHistoryEntry> currentUserEntry = entries.stream()
                .filter(PlaceHistoryEntry::isUserEntry)
                .filter(entry -> entry.covers(now))
                .findFirst();
        if (currentUserEntry.isPresent()) {
            PlaceHistoryEntry entry = currentUserEntry.get();
            placeHistoryJdbcService.updateUserEntry(entry.withValues(
                    valueOr(name, entry.name()),
                    type != null ? type : entry.type(),
                    valueOr(address, entry.address()),
                    valueOr(city, entry.city()),
                    valueOr(countryCode, entry.countryCode()),
                    entry.osmSubtype()));
            return;
        }

        PlaceHistoryEntry current = entries.stream()
                .filter(entry -> entry.covers(now))
                .findFirst()
                .orElse(null);
        String newName = valueOr(name, current != null ? current.name() : place.getName());
        SignificantPlace.PlaceType newType = type != null ? type : (current != null ? current.type() : place.getType());
        String newAddress = valueOr(address, current != null ? current.address() : place.getAddress());
        String newCity = valueOr(city, current != null ? current.city() : place.getCity());
        String newCountryCode = valueOr(countryCode, current != null ? current.countryCode() : place.getCountryCode());
        if (current != null
                && Objects.equals(newName, current.name())
                && Objects.equals(newType, current.type())
                && Objects.equals(newAddress, current.address())
                && Objects.equals(newCity, current.city())
                && Objects.equals(newCountryCode, current.countryCode())) {
            return;
        }
        placeHistoryJdbcService.insert(new PlaceHistoryEntry(null, place.getId(),
                current != null ? current.validFrom() : null,
                current != null ? current.validTo() : null,
                newName, newType, newAddress, newCity, newCountryCode,
                null, PlaceHistoryEntry.Source.USER, null, 1L));
    }

    private static String valueOr(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }

    public SignificantPlace.HistoryStatus historyStatus(GeocodeResult result) {
        return result.historySupported()
                ? SignificantPlace.HistoryStatus.OK
                : SignificantPlace.HistoryStatus.UNSUPPORTED;
    }

    public SignificantPlace withHistoryState(SignificantPlace place, GeocodeResult result) {
        return place
                .withIdentity(result.identity())
                .withHistoryStatus(historyStatus(result))
                .withHistoryTruncated(result.historyTruncated())
                .withHistorySyncedAt(Instant.now());
    }

    public String formattedAddress(GeocodeResult result) {
        String streetLine = ((result.street() != null ? result.street() : "") + " "
                + (result.houseNumber() != null ? result.houseNumber() : "")).trim();
        String cityLine = ((result.postcode() != null ? result.postcode() : "") + " "
                + (result.city() != null ? result.city() : "")).trim();
        if (streetLine.isEmpty() && cityLine.isEmpty()) {
            return null;
        }
        if (cityLine.isEmpty()) {
            return streetLine;
        }
        if (streetLine.isEmpty()) {
            return cityLine;
        }
        return streetLine + ", " + cityLine;
    }
}
