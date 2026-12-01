package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.PlaceHistoryJdbcService;
import com.dedicatedcode.reitti.repository.SignificantPlaceJdbcService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import com.dedicatedcode.reitti.service.geocoding.history.PlaceHistoryConsolidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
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
                    result.label(), formattedAddress(result), result.city(), result.countryCode(),
                    null, PlaceHistoryEntry.Source.OSM, null, 1L));
        }
        placeHistoryJdbcService.replaceOsmEntries(placeId, PlaceHistoryConsolidator.consolidate(entries));
    }

    @Transactional
    public boolean refresh(User user, SignificantPlace place) {
        Optional<GeocodeResult> resultOpt = geocodeServiceManager.reverseGeocode(place, true);
        if (resultOpt.isEmpty()) {
            return false;
        }
        GeocodeResult result = resultOpt.get();
        replaceOsmHistory(place.getId(), result);
        significantPlaceJdbcService.updatePlaceSettings(user, place
                .withIdentity(result.identity())
                .withHistoryStatus(historyStatus(result))
                .withHistoryTruncated(result.historyTruncated())
                .withHistorySyncedAt(Instant.now()));
        log.info("Refreshed place history for place [{}]", place.getId());
        return true;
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
