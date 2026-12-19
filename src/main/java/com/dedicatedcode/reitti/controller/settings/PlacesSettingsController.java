package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.service.statistics.StatisticsDataVersionService;
import com.dedicatedcode.reitti.dto.PlaceInfo;
import com.dedicatedcode.reitti.dto.SuppressedVisitInfo;
import com.dedicatedcode.reitti.model.*;
import com.dedicatedcode.reitti.model.geo.*;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.model.geocoding.GeocodingResponse;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.*;
import com.dedicatedcode.reitti.service.*;
import com.dedicatedcode.reitti.service.geocoding.BulkReverseGeocodingJob;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import com.dedicatedcode.reitti.service.jobs.JobSchedulingService;
import com.dedicatedcode.reitti.service.jobs.JobType;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.quartz.JobDetail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/settings/places")
public class PlacesSettingsController {
    private static final Logger log = LoggerFactory.getLogger(PlacesSettingsController.class);
    private final PlaceService placeService;
    private final SignificantPlaceJdbcService placeJdbcService;
    private final SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    private final GeocodingResponseJdbcService geocodingResponseJdbcService;
    private final GeocodeServiceManager geocodeServiceManager;
    private final GeometryFactory geometryFactory;
    private final I18nService i18nService;
    private final PlaceChangeDetectionService placeChangeDetectionService;
    private final JobSchedulingService jobSchedulingService;
    private final JobDetail locationDataCleanupTask;
    private final JobDetail bulkReverseGeocodingTask;
    private final boolean dataManagementEnabled;
    private final ObjectMapper objectMapper;
    private final SuppressedVisitJdbcService suppressedVisitJdbcService;
    private final SuppressedVisitService suppressedVisitService;
    private final NoVisitZoneJdbcService noVisitZoneJdbcService;
    private final NoVisitZoneService noVisitZoneService;
    private final StatisticsDataVersionService statisticsDataVersionService;
    private final PlaceHistoryJdbcService placeHistoryJdbcService;
    private final PlaceHistoryService placeHistoryService;
    private final PlaceNameResolver placeNameResolver;

    public PlacesSettingsController(PlaceService placeService,
                                    SignificantPlaceJdbcService placeJdbcService,
                                    SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService,
                                    GeocodingResponseJdbcService geocodingResponseJdbcService,
                                    GeocodeServiceManager geocodeServiceManager,
                                    GeometryFactory geometryFactory,
                                    I18nService i18nService,
                                    PlaceChangeDetectionService placeChangeDetectionService, JobSchedulingService jobSchedulingService,
                                    @Qualifier("polygonUpdateJob") JobDetail locationDataCleanupTask,
                                    @Qualifier("bulkReverseGeocodingJobDetail") JobDetail bulkReverseGeocodingTask,
                                    @Value("${reitti.data-management.enabled:false}") boolean dataManagementEnabled,
                                    ObjectMapper objectMapper,
                                    SuppressedVisitJdbcService suppressedVisitJdbcService,
                                    SuppressedVisitService suppressedVisitService,
                                    NoVisitZoneJdbcService noVisitZoneJdbcService,
                                    NoVisitZoneService noVisitZoneService,
                                    StatisticsDataVersionService statisticsDataVersionService,
                                    PlaceHistoryJdbcService placeHistoryJdbcService,
                                    PlaceHistoryService placeHistoryService,
                                    PlaceNameResolver placeNameResolver) {
        this.placeService = placeService;
        this.placeJdbcService = placeJdbcService;
        this.significantPlaceOverrideJdbcService = significantPlaceOverrideJdbcService;
        this.geocodingResponseJdbcService = geocodingResponseJdbcService;
        this.geocodeServiceManager = geocodeServiceManager;
        this.geometryFactory = geometryFactory;
        this.i18nService = i18nService;
        this.placeChangeDetectionService = placeChangeDetectionService;
        this.jobSchedulingService = jobSchedulingService;
        this.locationDataCleanupTask = locationDataCleanupTask;
        this.bulkReverseGeocodingTask = bulkReverseGeocodingTask;
        this.dataManagementEnabled = dataManagementEnabled;
        this.objectMapper = objectMapper;
        this.suppressedVisitJdbcService = suppressedVisitJdbcService;
        this.suppressedVisitService = suppressedVisitService;
        this.noVisitZoneJdbcService = noVisitZoneJdbcService;
        this.noVisitZoneService = noVisitZoneService;
        this.statisticsDataVersionService = statisticsDataVersionService;
        this.placeHistoryJdbcService = placeHistoryJdbcService;
        this.placeHistoryService = placeHistoryService;
        this.placeNameResolver = placeNameResolver;
    }

    @GetMapping
    public String getPage(@AuthenticationPrincipal User user,
                          Model model,
                          @RequestParam(defaultValue = "0") int page,
                          @RequestParam(defaultValue = "") String search) {
        if (user.getUserType() == UserType.LIVE_DATA_ONLY) {
            model.addAttribute("activeSection", "places");
            model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
            model.addAttribute("dataManagementEnabled", dataManagementEnabled);
            return "settings/unavailable";
        }
        model.addAttribute("activeSection", "places");
        model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
        model.addAttribute("dataManagementEnabled", dataManagementEnabled);

        getPlacesContent(user, page, search, model);
        return "settings/places";
    }

    @GetMapping("/places-content")
    public String getPlacesContent(@AuthenticationPrincipal User user,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "") String search,
                                   Model model) {
        Page<SignificantPlace> placesPage = placeService.getPlacesForUser(user, PageRequest.of(page, 20), search);

        // Convert to PlaceInfo objects
        List<PlaceInfo> places = placesPage.getContent().stream()
                .map(PlacesSettingsController::convertToPlaceInfo)
                .collect(Collectors.toList());

        model.addAttribute("currentPage", placesPage.getNumber());
        model.addAttribute("totalPages", placesPage.getTotalPages());
        model.addAttribute("places", places);
        model.addAttribute("isEmpty", places.isEmpty());
        model.addAttribute("placeTypes", SignificantPlace.PlaceType.values());
        model.addAttribute("search", search);
        model.addAttribute("returnUrl", "/settings/places?search=" + search + "&page=" + page);

        return "settings/places :: places-content";
    }

    @GetMapping("/{placeId}/edit-form")
    public String getEditForm(@PathVariable Long placeId,
                              @RequestParam(required = false) String returnUrl,
                              @AuthenticationPrincipal User user,
                              Model model) {
        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        SignificantPlace place = placeJdbcService.findById(placeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("place", resolvePlaceInfo(place));
        model.addAttribute("placeTypes", SignificantPlace.PlaceType.values());
        model.addAttribute("availableCountries", AvailableCountry.values());
        model.addAttribute("returnUrl", returnUrl);
        model.addAttribute("historyEntryCount", placeHistoryJdbcService.countByPlace(placeId));
        return "settings/edit-place :: edit-form";
    }

    @GetMapping("/search-fragment")
    public String searchPlacesFragment(@AuthenticationPrincipal User user,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "") String search,
                                       Model model) {
        Page<SignificantPlace> placesPage = placeService.getPlacesForUser(user, PageRequest.of(page, 10), search);
        List<PlaceInfo> places = placesPage.getContent().stream()
                .map(PlacesSettingsController::convertToPlaceInfo)
                .toList();
        model.addAttribute("places", places);
        model.addAttribute("search", search);
        model.addAttribute("currentPage", placesPage.getNumber());
        model.addAttribute("isLast", placesPage.getNumber() >= placesPage.getTotalPages() - 1);
        return "fragments/place-search :: search-results";
    }

    @GetMapping("/suppressed-fragment")
    public String getSuppressedFragment(@AuthenticationPrincipal User user,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "UTC") String timezone,
                                        Model model) {
        populateSuppressedModel(user, page, timezone, model);
        return "fragments/suppressed-visits :: suppressed-list";
    }

    @GetMapping("/suppressed-locations")
    @ResponseBody
    public List<SuppressedVisitInfo> getSuppressedLocations(@AuthenticationPrincipal User user) {
        return suppressedVisitJdbcService.findAllInfosByUser(user);
    }

    @GetMapping("/zones-fragment")
    public String getZonesFragment(@AuthenticationPrincipal User user, Model model) {
        model.addAttribute("zones", noVisitZoneJdbcService.findByUser(user));
        return "fragments/no-visit-zones :: zones-list";
    }

    @GetMapping("/zones-locations")
    @ResponseBody
    public List<NoVisitZone> getZoneLocations(@AuthenticationPrincipal User user) {
        return noVisitZoneJdbcService.findByUser(user);
    }

    @PostMapping("/zones")
    public String createZone(@AuthenticationPrincipal User user,
                             @RequestParam String name,
                             @RequestParam String polygonData,
                             Model model) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Zone name must not be empty");
        }
        List<GeoPoint> polygon;
        try {
            polygon = parsePolygonData(polygonData);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        noVisitZoneService.create(user, new NoVisitZone(name.trim(), polygon));
        model.addAttribute("zones", noVisitZoneJdbcService.findByUser(user));
        return "fragments/no-visit-zones :: zones-list";
    }

    @PostMapping("/zones/{id}/update")
    public String updateZone(@AuthenticationPrincipal User user,
                             @PathVariable Long id,
                             @RequestParam String polygonData,
                             Model model) {
        NoVisitZone zone = noVisitZoneJdbcService.findById(user, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<GeoPoint> polygon;
        try {
            polygon = parsePolygonData(polygonData);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        noVisitZoneService.updateGeometry(user, zone, polygon);
        model.addAttribute("zones", noVisitZoneJdbcService.findByUser(user));
        return "fragments/no-visit-zones :: zones-list";
    }

    @PostMapping("/zones/{id}/delete")
    public String deleteZone(@AuthenticationPrincipal User user,
                             @PathVariable Long id,
                             Model model) {
        NoVisitZone zone = noVisitZoneJdbcService.findById(user, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        noVisitZoneService.delete(user, zone);
        model.addAttribute("zones", noVisitZoneJdbcService.findByUser(user));
        return "fragments/no-visit-zones :: zones-list";
    }

    @PostMapping("/suppressed/{id}/restore")
    public String restoreSuppressedVisit(@AuthenticationPrincipal User user,
                                         @PathVariable Long id,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "UTC") String timezone,
                                         Model model) {
        SuppressedVisit suppressedVisit = suppressedVisitJdbcService.findById(user, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        suppressedVisitService.restore(user, suppressedVisit);
        populateSuppressedModel(user, page, timezone, model);
        return "fragments/suppressed-visits :: suppressed-list";
    }

    private void populateSuppressedModel(User user, int page, String timezoneParam, Model model) {
        ZoneId timezone = parseTimezone(timezoneParam);
        Page<SuppressedVisitInfo> suppressedPage = suppressedVisitJdbcService.findInfosByUser(user, PageRequest.of(Math.max(0, page), 10));
        List<SuppressedVisitView> items = suppressedPage.getContent().stream()
                .map(info -> new SuppressedVisitView(
                        info.id(),
                        info.placeId(),
                        info.placeName(),
                        info.latitudeCentroid(),
                        info.longitudeCentroid(),
                        TimeUtil.adjustInstant(info.startTime(), timezone),
                        TimeUtil.adjustInstant(info.endTime(), timezone)))
                .toList();
        model.addAttribute("items", items);
        model.addAttribute("currentPage", suppressedPage.getNumber());
        model.addAttribute("totalPages", suppressedPage.getTotalPages());
        model.addAttribute("timezone", timezone.getId());
    }

    private ZoneId parseTimezone(String timezoneParam) {
        try {
            return ZoneId.of(timezoneParam);
        } catch (Exception e) {
            return ZoneId.of("UTC");
        }
    }

    @PostMapping("/{placeId}/check-update")
    @ResponseBody
    public CheckUpdateResponse checkUpdate(@PathVariable Long placeId,
                                           @RequestParam(required = false) String polygonData,
                                           @AuthenticationPrincipal User user) {
        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        PlaceChangeDetectionService.PlaceChangeAnalysis analysis = 
            placeChangeDetectionService.analyzeChanges(user, placeId, polygonData);
        
        return new CheckUpdateResponse(analysis.canProceed(), analysis.warnings());
    }

    @PostMapping("/{placeId}/update")
    public String updatePlace(@PathVariable Long placeId,
                              @RequestParam String name,
                              @RequestParam(required = false) String address,
                              @RequestParam(required = false) String city,
                              @RequestParam(required = false) String countryCode,
                              @RequestParam(required = false) String type,
                              @RequestParam(required = false) String polygonData,
                              @RequestParam(required = false) String returnUrl,
                              @AuthenticationPrincipal User user,
                              Model model) {
        if (this.placeJdbcService.exists(user, placeId)) {
            try {
                SignificantPlace significantPlace = placeJdbcService.findById(placeId).orElseThrow();
                SignificantPlace updatedPlace = significantPlace;

                if (type != null && !type.isEmpty()) {
                    try {
                        SignificantPlace.PlaceType placeType = SignificantPlace.PlaceType.valueOf(type);
                        updatedPlace = updatedPlace.withType(placeType);
                    } catch (IllegalArgumentException e) {
                        model.addAttribute("errorMessage", i18nService.translate("message.error.place.update", "Invalid place type"));
                        return returnUrl != null && !returnUrl.isBlank()
                                ? editPolygon(placeId, returnUrl, user, model)
                                : getEditForm(placeId, null, user, model);
                    }
                }

                // Parse polygon data if provided
                if (polygonData != null && !polygonData.trim().isEmpty()) {
                    try {
                        List<GeoPoint> polygon = parsePolygonData(polygonData);
                        updatedPlace = updatedPlace.withPolygon(polygon);
                        
                        // Calculate and update the centroid
                        GeoPoint centroid = GeoUtils.calculatePolygonCentroid(polygon);
                        updatedPlace = updatedPlace.withLatitudeCentroid(centroid.latitude())
                                                   .withLongitudeCentroid(centroid.longitude());
                    } catch (Exception e) {
                        model.addAttribute("errorMessage", i18nService.translate("message.error.place.update", "Invalid polygon data: " + e.getMessage()));
                        return returnUrl != null && !returnUrl.isBlank()
                                ? editPolygon(placeId, returnUrl, user, model)
                                : getEditForm(placeId, null, user, model);
                    }
                } else {
                    updatedPlace = updatedPlace.withPolygon(null);
                }

                if (!this.placeChangeDetectionService.analyzeChanges(user, placeId, polygonData).canProceed()) {
                    placeJdbcService.updatePlaceSettings(user, updatedPlace);
                    log.info("Significant change detected for place [{}]. Will issue a recalculation of all affected dates", significantPlace);
                    this.jobSchedulingService.enqueueTask(locationDataCleanupTask, new DataCleanupService.TaskData(user.getId(), updatedPlace.getId()),
                                                          JobSchedulingService.Metadata.builder()
                                                                  .user(user)
                                                                  .friendlyName("Update Polygon of " + significantPlace.getName())
                                                                  .jobType(JobType.DATA_RECALCULATION)
                                                                  .build());

                } else {
                    placeJdbcService.updatePlaceSettings(user, updatedPlace);
                }
                significantPlaceOverrideJdbcService.insertOverride(user, updatedPlace
                        .withName(blankToNull(name))
                        .withAddress(blankToNull(address))
                        .withCity(blankToNull(city))
                        .withCountryCode(blankToNull(countryCode)));
                placeHistoryService.materializeCurrent(updatedPlace, blankToNull(name), updatedPlace.getType(),
                                                       blankToNull(address), blankToNull(city), blankToNull(countryCode));
                statisticsDataVersionService.bump(user.getId());

                if (returnUrl != null && !returnUrl.isBlank()) {
                    return "redirect:" + returnUrl;
                }
                return getEditForm(placeId, returnUrl, user, model);
            } catch (Exception e) {
                model.addAttribute("errorMessage", i18nService.translate("message.error.place.update", e.getMessage()));
                return returnUrl != null && !returnUrl.isBlank()
                        ? editPolygon(placeId, returnUrl, user, model)
                        : getEditForm(placeId, null, user, model);
            }
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @PostMapping("/{placeId}/geocode")
    public String geocodePlace(@PathVariable Long placeId,
                               @RequestParam(required = false) String returnUrl,
                               @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "") String search,
                               @AuthenticationPrincipal User user,
                               Model model) {

        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        try {
            SignificantPlace significantPlace = placeJdbcService.findById(placeId).orElseThrow();
            Map<GeocoderType, List<GeocodeResult>> results = geocodeServiceManager.reverseGeocodeAll(significantPlace);
            Map<GeocoderType, List<GeocodeResultView>> resultViews = results.entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> entry.getValue().stream()
                                    .map(result -> new GeocodeResultView(result, serializeHistory(result.history())))
                                    .toList()));

            model.addAttribute("place", convertToPlaceInfo(significantPlace));
            model.addAttribute("geocodingResults", resultViews);
            model.addAttribute("returnUrl", returnUrl);
            model.addAttribute("page", page);
            model.addAttribute("search", search);

            return "settings/geocode-results :: content";
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18nService.translate("places.geocode.error", e.getMessage()));
            return "redirect:/settings/places";
        }
    }

    @PostMapping("/{placeId}/apply-geocode-result")
    public String applyGeocodeResult(@PathVariable Long placeId,
                                     @RequestParam String name,
                                     @RequestParam(required = false) String address,
                                     @RequestParam(required = false) String city,
                                     @RequestParam(required = false) String countryCode,
                                     @RequestParam(required = false) String type,
                                     @RequestParam(required = false) String osmType,
                                     @RequestParam(required = false) Long osmId,
                                     @RequestParam(required = false) Long osmVersion,
                                     @RequestParam(defaultValue = "false") boolean historySupported,
                                     @RequestParam(defaultValue = "false") boolean historyTruncated,
                                     @RequestParam(required = false) String historyJson,
                                     @RequestParam(required = false) String returnUrl,
                                     @AuthenticationPrincipal User user,
                                     Model model) {
        SignificantPlace place = requirePlace(user, placeId);
        if (type != null && !type.isBlank()) {
            try {
                place = place.withType(SignificantPlace.PlaceType.valueOf(type));
            } catch (IllegalArgumentException ignored) {
                // keep the existing type when the submitted value is unknown
            }
        }
        SignificantPlace.PlaceIdentity identity = osmId != null && osmType != null && !osmType.isBlank()
                ? new SignificantPlace.PlaceIdentity(osmType, osmId, osmVersion)
                : null;
        List<PlaceHistoryEntry> history = deserializeHistory(historyJson);

        place = placeHistoryService.applyResult(user, place.withGeocoded(true), identity,
                blankToNull(name), blankToNull(address), blankToNull(city), blankToNull(countryCode),
                history, historySupported, historyTruncated);
        placeHistoryJdbcService.deleteUserEntries(place.getId());
        if (place.getPolygon() != null && !place.getPolygon().isEmpty()) {
            significantPlaceOverrideJdbcService.insertPolygonOverride(user, place);
        } else {
            significantPlaceOverrideJdbcService.clear(user, place);
        }
        statisticsDataVersionService.bump(user.getId());

        return getEditForm(placeId, returnUrl, user, model);
    }

    @PostMapping("/load-history")
    public String loadPlaceHistory(@AuthenticationPrincipal User user,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "") String search,
                                   Model model) {
        try {
            List<SignificantPlace> placesWithoutHistory = placeJdbcService.findWithoutHistory(user);
            if (placesWithoutHistory.isEmpty()) {
                model.addAttribute("successMessage", i18nService.translate("places.history.load.none"));
            } else {
                this.jobSchedulingService.enqueueTask(bulkReverseGeocodingTask, BulkReverseGeocodingJob.TaskData.historyOnly(user.getUsername()),
                                                      JobSchedulingService.Metadata.builder()
                                                              .user(user)
                                                              .friendlyName("Load place history")
                                                              .jobType(JobType.REVERSE_GEOCODE).build());
                model.addAttribute("successMessage", i18nService.translate("places.history.load.success", placesWithoutHistory.size()));
            }
        } catch (Exception e) {
            log.warn("Could not start loading place history for user {}", user.getUsername(), e);
            model.addAttribute("errorMessage", i18nService.translate("places.history.load.error", e.getMessage()));
        }
        getPlacesContent(user, page, search, model);
        return "settings/places :: places-content";
    }

    @GetMapping("/clear-and-rerun-dialog")
    public String getClearAndRerunDialog(@AuthenticationPrincipal User user,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "") String search,
                                         Model model) {
        List<SignificantPlace> allPlaces = placeJdbcService.findAllByUser(user);
        model.addAttribute("placeCount", allPlaces.size());
        model.addAttribute("page", page);
        model.addAttribute("search", search);
        return "settings/fragments/geocoding :: clear-and-rerun-dialog";
    }

    @PostMapping("/run-geocoding")
    public String runGeocoding(@AuthenticationPrincipal User user,
                               @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "") String search,
                               Model model) {
        try {
            List<SignificantPlace> nonGeocodedPlaces = placeJdbcService.findNonGeocodedByUser(user);

            if (nonGeocodedPlaces.isEmpty()) {
                model.addAttribute("successMessage", i18nService.translate("geocoding.no.places"));
            } else {
                BulkReverseGeocodingJob.TaskData event = new BulkReverseGeocodingJob.TaskData(user.getUsername(), false);
                this.jobSchedulingService.enqueueTask(bulkReverseGeocodingTask, event,
                                                      JobSchedulingService.Metadata.builder()
                                                              .user(user)
                                                              .friendlyName("Manual reverse geocoding")
                                                              .jobType(JobType.REVERSE_GEOCODE).build());

                model.addAttribute("successMessage", i18nService.translate("geocoding.run.success", nonGeocodedPlaces.size()));
            }
        } catch (Exception e) {
            log.warn("Could not start manual reverse geocoding for user {}", user.getUsername(), e);
            model.addAttribute("errorMessage", i18nService.translate("geocoding.run.error", e.getMessage()));
        }

        getPlacesContent(user, page, search, model);
        return "settings/places :: places-content";
    }

    @PostMapping("/clear-and-rerun")
    public String clearAndRerunGeocoding(@AuthenticationPrincipal User user,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "") String search,
                                          Model model) {
        try {
            List<SignificantPlace> allPlaces = placeJdbcService.findAllByUser(user);

            if (allPlaces.isEmpty()) {
                model.addAttribute("successMessage", i18nService.translate("geocoding.no.places"));
            } else {
                BulkReverseGeocodingJob.TaskData event = new BulkReverseGeocodingJob.TaskData(user.getUsername(), true);
                this.jobSchedulingService.enqueueTask(bulkReverseGeocodingTask, event,
                                                      JobSchedulingService.Metadata.builder()
                                                              .user(user)
                                                              .friendlyName("Re-geocode all places")
                                                              .jobType(JobType.REVERSE_GEOCODE).build());

                model.addAttribute("successMessage", i18nService.translate("geocoding.clear.success", allPlaces.size()));
            }
        } catch (Exception e) {
            log.warn("Could not clear and re-run geocoding for user {}", user.getUsername(), e);
            model.addAttribute("errorMessage", i18nService.translate("geocoding.clear.error", e.getMessage()));
        }

        getPlacesContent(user, page, search, model);
        return "settings/places :: places-content";
    }


    @GetMapping("/nearby")
    @ResponseBody
    public List<PlaceInfo> getNearbyPlaces(@AuthenticationPrincipal User user,
                                           @RequestParam double lat,
                                           @RequestParam double lng,
                                           @RequestParam(defaultValue = "5000") double radius) {
        double clampedRadius = Math.clamp(radius, 500, 200_000);
        Point point = geometryFactory.createPoint(new Coordinate(lng, lat));
        return placeJdbcService.findNearbyPlaces(user.getId(), point, clampedRadius).stream()
                .map(PlacesSettingsController::convertToPlaceInfo)
                .sorted(Comparator.comparingDouble(p -> GeoUtils.distanceInMeters(lat, lng, p.lat(), p.lng())))
                .toList();
    }

    @GetMapping("/{placeId}/geocoding-response")
    public String getGeocodingResponse(@PathVariable Long placeId,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "") String search,
                                       @RequestParam(defaultValue = "places") String context,
                                       @AuthenticationPrincipal User user,
                                       Model model) {

        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        try {
            SignificantPlace place = placeJdbcService.findById(placeId).orElseThrow();

            PlaceInfo placeInfo = convertToPlaceInfo(place);

            // Get all geocoding responses for this place
            List<GeocodingResponse> geocodingResponses = geocodingResponseJdbcService.findBySignificantPlace(user, place);

            model.addAttribute("place", placeInfo);
            model.addAttribute("currentPage", page);
            model.addAttribute("search", search);
            model.addAttribute("context", context);
            model.addAttribute("geocodingResponses", geocodingResponses);

        } catch (Exception e) {
            model.addAttribute("errorMessage", i18nService.translate("message.error.place.update", e.getMessage()));
            return getPlacesContent(user, page, search, model);
        }

        return "fragments/places :: geocoding-response-content";
    }

    @GetMapping("/editor")
    public String editor(@AuthenticationPrincipal User user, Model model) {
        if (user.getUserType() == UserType.LIVE_DATA_ONLY) {
            model.addAttribute("activeSection", "places");
            model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
            model.addAttribute("dataManagementEnabled", dataManagementEnabled);
            return "settings/unavailable";
        }
        model.addAttribute("nearbyPlaces", List.of());
        return "settings/edit-place";
    }

    @GetMapping("/{placeId}/edit")
    public String editPolygon(@PathVariable Long placeId,
                              @RequestParam(required = false) String returnUrl,
                              @AuthenticationPrincipal User user,
                              Model model) {

        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        try {
            SignificantPlace place = placeJdbcService.findById(placeId).orElseThrow();

            PlaceInfo placeInfo = resolvePlaceInfo(place);

            model.addAttribute("place", placeInfo);
            model.addAttribute("placeTypes", SignificantPlace.PlaceType.values());
            
            model.addAttribute("returnUrl", returnUrl);

            Point point = geometryFactory.createPoint(new Coordinate(place.getLongitudeCentroid(), place.getLatitudeCentroid()));

            List<PlaceInfo> nearbyPlaces = this.placeJdbcService.findNearbyPlaces(user.getId(), point, 5000.0).stream().map(PlacesSettingsController::convertToPlaceInfo).toList();
            model.addAttribute("availableCountries", AvailableCountry.values());
            model.addAttribute("nearbyPlaces", nearbyPlaces);
            model.addAttribute("historyEntryCount", placeHistoryJdbcService.countByPlace(placeId));

        } catch (Exception e) {
            model.addAttribute("errorMessage", i18nService.translate("message.error.place.update", e.getMessage()));
            return "redirect:/settings/places";
        }

        return "settings/edit-place";
    }


    @GetMapping("/{placeId}/history-fragment")
    public String getHistoryFragment(@PathVariable Long placeId,
                                     @RequestParam(defaultValue = "UTC") String timezone,
                                     @AuthenticationPrincipal User user,
                                     Model model) {
        SignificantPlace place = requirePlace(user, placeId);
        populateHistoryModel(place, parseTimezone(timezone), model);
        return "fragments/place-history :: history-list";
    }

    @PostMapping("/{placeId}/history/customize")
    public String customizeHistoryEntry(@PathVariable Long placeId,
                                        @RequestParam(required = false) String validFrom,
                                        @RequestParam(required = false) String validTo,
                                        @RequestParam(required = false) String name,
                                        @RequestParam(required = false) String address,
                                        @RequestParam(required = false) String city,
                                        @RequestParam(required = false) String countryCode,
                                        @RequestParam(required = false) String type,
                                        @RequestParam(defaultValue = "UTC") String timezone,
                                        @AuthenticationPrincipal User user,
                                        Model model,
                                        jakarta.servlet.http.HttpServletResponse response) {
        SignificantPlace place = requirePlace(user, placeId);
        storeUserEntry(place, null, validFrom, validTo, name, address, city, countryCode, type, model);
        statisticsDataVersionService.bump(user.getId());
        return historyResponse(response, model, user, placeId, timezone);
    }

    @PostMapping("/{placeId}/history/{entryId}/update")
    public String updateHistoryEntry(@PathVariable Long placeId,
                                     @PathVariable Long entryId,
                                     @RequestParam(required = false) String name,
                                     @RequestParam(required = false) String address,
                                     @RequestParam(required = false) String city,
                                     @RequestParam(required = false) String countryCode,
                                     @RequestParam(required = false) String type,
                                     @RequestParam(defaultValue = "UTC") String timezone,
                                     @AuthenticationPrincipal User user,
                                     Model model,
                                     jakarta.servlet.http.HttpServletResponse response) {
        SignificantPlace place = requirePlace(user, placeId);
        PlaceHistoryEntry entry = placeHistoryJdbcService.findByPlace(placeId).stream()
                .filter(e -> e.id().equals(entryId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!entry.isUserEntry()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        placeHistoryJdbcService.updateUserEntry(entry.withValues(blankToNull(name), parsePlaceType(type),
                blankToNull(address), blankToNull(city), blankToNull(countryCode), entry.osmSubtype()));
        statisticsDataVersionService.bump(user.getId());
        return historyResponse(response, model, user, placeId, timezone);
    }

    @PostMapping("/{placeId}/history/{entryId}/reset")
    public String resetHistoryEntry(@PathVariable Long placeId,
                                    @PathVariable Long entryId,
                                    @RequestParam(defaultValue = "UTC") String timezone,
                                    @AuthenticationPrincipal User user,
                                    Model model,
                                    jakarta.servlet.http.HttpServletResponse response) {
        SignificantPlace place = requirePlace(user, placeId);
        placeHistoryJdbcService.deleteUserEntry(entryId, place.getId());
        statisticsDataVersionService.bump(user.getId());
        return historyResponse(response, model, user, placeId, timezone);
    }

    private String historyResponse(jakarta.servlet.http.HttpServletResponse response, Model model,
                                   User user, Long placeId, String timezone) {
        populateHistoryModel(requirePlace(user, placeId), parseTimezone(timezone), model);
        if (model.containsAttribute("errorMessage")) {
            response.setHeader("HX-Retarget", "#history-panel");
            response.setHeader("HX-Reswap", "innerHTML");
            return "fragments/place-history :: history-list";
        }
        return getEditForm(placeId, null, user, model);
    }

    private SignificantPlace requirePlace(User user, Long placeId) {
        if (!this.placeJdbcService.exists(user, placeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return this.placeJdbcService.findById(placeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void storeUserEntry(SignificantPlace place, Long entryId, String validFrom, String validTo,
                                String name, String address, String city, String countryCode, String type,
                                Model model) {
        Instant from = parseInstant(validFrom);
        Instant to = parseInstant(validTo);
        if (placeHistoryJdbcService.hasUserEntryOverlapping(place.getId(), from, to, entryId)) {
            model.addAttribute("errorMessage", i18nService.translate("places.history.error.overlap"));
            return;
        }
        placeHistoryJdbcService.insert(new PlaceHistoryEntry(null, place.getId(), from, to,
                blankToNull(name), parsePlaceType(type), blankToNull(address), blankToNull(city),
                blankToNull(countryCode), null, PlaceHistoryEntry.Source.USER, null, 1L));
    }

    private void populateHistoryModel(SignificantPlace place, ZoneId timezone, Model model) {
        List<PlaceHistoryEntry> entries = placeHistoryJdbcService.findByPlace(place.getId());
        DateTimeFormatter display = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(timezone);

        model.addAttribute("placeTypes", SignificantPlace.PlaceType.values());
        model.addAttribute("availableCountries", AvailableCountry.values());

        List<PlaceHistoryEntry> userEntries = entries.stream().filter(PlaceHistoryEntry::isUserEntry).toList();
        List<HistoryEntryView> views = entries.stream()
                .sorted(Comparator
                        .comparing(PlaceHistoryEntry::validFrom, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(PlaceHistoryEntry::isUserEntry)
                        .thenComparing(PlaceHistoryEntry::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(entry -> new HistoryEntryView(
                        entry.id(),
                        entry.source().name(),
                        entry.name(),
                        entry.type(),
                        entry.address(),
                        entry.city(),
                        entry.countryCode(),
                        entry.validFrom() != null ? DateTimeFormatter.ISO_INSTANT.format(entry.validFrom()) : "",
                        entry.validTo() != null ? DateTimeFormatter.ISO_INSTANT.format(entry.validTo()) : "",
                        periodLabel(entry, display),
                        entry.isUserEntry(),
                        !entry.isUserEntry() && overlapsAny(entry, userEntries)))
                .toList();

        model.addAttribute("historyEntries", views);
        model.addAttribute("place", convertToPlaceInfo(place));
        model.addAttribute("historyStatus", place.getHistoryStatus());
        model.addAttribute("historyTruncated", place.isHistoryTruncated());
        model.addAttribute("timezone", timezone.getId());
    }

    private static boolean overlapsAny(PlaceHistoryEntry entry, List<PlaceHistoryEntry> others) {
        for (PlaceHistoryEntry other : others) {
            if (overlaps(entry.validFrom(), entry.validTo(), other.validFrom(), other.validTo())) {
                return true;
            }
        }
        return false;
    }

    private static boolean overlaps(Instant leftFrom, Instant leftTo, Instant rightFrom, Instant rightTo) {
        Instant leftStart = leftFrom != null ? leftFrom : Instant.MIN;
        Instant leftEnd = leftTo != null ? leftTo : Instant.MAX;
        Instant rightStart = rightFrom != null ? rightFrom : Instant.MIN;
        Instant rightEnd = rightTo != null ? rightTo : Instant.MAX;
        return leftStart.isBefore(rightEnd) && rightStart.isBefore(leftEnd);
    }

    private String periodLabel(PlaceHistoryEntry entry, DateTimeFormatter display) {
        if (entry.validFrom() == null && entry.validTo() == null) {
            return i18nService.translate("places.history.period.all");
        }
        if (entry.validFrom() == null) {
            return i18nService.translate("places.history.period.until", display.format(entry.validTo()));
        }
        if (entry.validTo() == null) {
            return i18nService.translate("places.history.period.since", display.format(entry.validFrom()));
        }
        return i18nService.translate("places.history.period.range",
                display.format(entry.validFrom()), display.format(entry.validTo()));
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static SignificantPlace.PlaceType parsePlaceType(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return SignificantPlace.PlaceType.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static PlaceInfo convertToPlaceInfo(SignificantPlace place) {
        return new PlaceInfo(
                place.getId(),
                place.getName(),
                place.getAddress(),
                place.getCity(),
                place.getCountryCode(),
                place.getLatitudeCentroid(),
                place.getLongitudeCentroid(),
                place.getType(),
                place.getPolygon()
        );
    }

    private PlaceInfo resolvePlaceInfo(SignificantPlace place) {
        return new PlaceInfo(
                place.getId(),
                placeNameResolver.displayName(place, Instant.now()),
                placeNameResolver.displayAddress(place, Instant.now()),
                placeNameResolver.displayCity(place, Instant.now()),
                placeNameResolver.displayCountryCode(place, Instant.now()),
                place.getLatitudeCentroid(),
                place.getLongitudeCentroid(),
                placeNameResolver.displayType(place, Instant.now()),
                place.getPolygon()
        );
    }

    private List<GeoPoint> parsePolygonData(String polygonData) {
        JsonNode jsonNode = objectMapper.readTree(polygonData);
        List<GeoPoint> geoPoints = new ArrayList<>();
        
        if (jsonNode.isArray()) {
            for (JsonNode pointNode : jsonNode) {
                if (pointNode.has("lat") && pointNode.has("lng")) {
                    double lat = pointNode.get("lat").asDouble();
                    double lng = pointNode.get("lng").asDouble();
                    geoPoints.add(new GeoPoint(lat, lng));
                } else {
                    throw new IllegalArgumentException("Each point must have 'lat' and 'lng' properties");
                }
            }
        } else {
            throw new IllegalArgumentException("Polygon data must be an array of coordinate objects");
        }
        
        if (geoPoints.size() < 3) {
            throw new IllegalArgumentException("Polygon must have at least 3 points");
        }
        
        return geoPoints;
    }

    public record CheckUpdateResponse(boolean canProceed, List<String> warnings) {
    }

    public record SuppressedVisitView(long id, Long placeId, String placeName, double lat, double lng,
                                      LocalDateTime start, LocalDateTime end) {
    }

    public record HistoryEntryView(Long id, String source, String name, SignificantPlace.PlaceType type,
                                   String address, String city, String countryCode, String validFrom,
                                   String validTo, String periodLabel, boolean editable, boolean overridden) {
    }

    public record GeocodeResultView(GeocodeResult result, String historyJson) {
    }

    private String serializeHistory(List<PlaceHistoryEntry> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        return objectMapper.writeValueAsString(history);
    }

    private List<PlaceHistoryEntry> deserializeHistory(String historyJson) {
        if (historyJson == null || historyJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(historyJson,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, PlaceHistoryEntry.class));
        } catch (Exception e) {
            log.warn("Could not deserialize place history JSON, falling back to flat values: {}", e.getMessage());
            return List.of();
        }
    }

}
