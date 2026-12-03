package com.dedicatedcode.reitti.controller.api;

import com.dedicatedcode.reitti.controller.error.ForbiddenException;
import com.dedicatedcode.reitti.dto.PlaceInfo;
import com.dedicatedcode.reitti.dto.ProcessedVisitResponse;
import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.MagicLinkAccessLevel;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.ProcessedVisitJdbcService;
import com.dedicatedcode.reitti.service.PlaceNameResolver;
import com.dedicatedcode.reitti.service.security.DataAccessGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1")
public class ProcessedVisitApiController {
    
    private static final Logger logger = LoggerFactory.getLogger(ProcessedVisitApiController.class);
    
    private final ProcessedVisitJdbcService processedVisitJdbcService;
    private final DataAccessGuard dataAccessGuard;
    private final PlaceNameResolver placeNameResolver;

    @Autowired
    public ProcessedVisitApiController(ProcessedVisitJdbcService processedVisitJdbcService,
                                       DataAccessGuard dataAccessGuard,
                                       PlaceNameResolver placeNameResolver) {
        this.processedVisitJdbcService = processedVisitJdbcService;
        this.dataAccessGuard = dataAccessGuard;
        this.placeNameResolver = placeNameResolver;
    }

    @GetMapping("/visits")
    public ResponseEntity<?> getProcessedVisitsForCurrentUser(@AuthenticationPrincipal User user,
                                                              @RequestParam(required = false) String date,
                                                              @RequestParam(required = false) String startDate,
                                                              @RequestParam(required = false) String endDate,
                                                              @RequestParam(required = false, defaultValue = "UTC") String timezone) {
        return this.getProcessedVisits(user, user.getId(), date, startDate, endDate, timezone);
    }

    @GetMapping("/visits/{userId}")
    public ResponseEntity<?> getProcessedVisits(@AuthenticationPrincipal User user,
                                                @PathVariable Long userId,
                                                @RequestParam(required = false) String date,
                                                @RequestParam(required = false) String startDate,
                                                @RequestParam(required = false) String endDate,
                                                @RequestParam(required = false, defaultValue = "UTC") String timezone) {
        try {
            ZoneId userTimezone = ZoneId.of(timezone);
            Instant startOfRange = null;
            Instant endOfRange = null;

            // Support both single date and date range
            if (startDate != null && endDate != null) {
                // First try to parse them as date time
                try {
                    LocalDateTime startTimestamp = LocalDateTime.parse(startDate);
                    LocalDateTime endTimestamp = LocalDateTime.parse(endDate);
                    startOfRange = startTimestamp.atZone(userTimezone).toInstant();
                    endOfRange = endTimestamp.atZone(userTimezone).toInstant();
                } catch (DateTimeParseException ignored) {
                }

                if (startOfRange == null && endOfRange == null) {
                    LocalDate selectedStartDate = LocalDate.parse(startDate);
                    LocalDate selectedEndDate = LocalDate.parse(endDate);
                    startOfRange = selectedStartDate.atStartOfDay(userTimezone).toInstant();
                    endOfRange = selectedEndDate.plusDays(1).atStartOfDay(userTimezone).toInstant().minusMillis(1);
                }
            } else if (date != null) {
                // Single date mode (backward compatibility)
                LocalDate selectedDate = LocalDate.parse(date);
                startOfRange = selectedDate.atStartOfDay(userTimezone).toInstant();
                endOfRange = selectedDate.plusDays(1).atStartOfDay(userTimezone).toInstant().minusMillis(1);
            } else {
                return ResponseEntity.badRequest().body(Map.of(
                    "error", "Either 'date' or both 'startDate' and 'endDate' must be provided"
                ));
            }

            // Check access permissions
            User userToFetchDataFrom = this.dataAccessGuard.loadUserToFetchDataFrom(user, userId);
            this.dataAccessGuard.hasAccessLevel(user, userToFetchDataFrom,
                                                MagicLinkAccessLevel.FULL_ACCESS,
                                                MagicLinkAccessLevel.ONLY_LIVE,
                                                MagicLinkAccessLevel.ONLY_LIVE_WITH_PHOTOS);
            String rangeStartInput = startDate != null ? startDate : date;
            String rangeEndInput = endDate != null ? endDate : date;
            this.dataAccessGuard.loadTimeRange(user, rangeStartInput, rangeEndInput, userTimezone);

            // Fetch processed visits in the time range
            List<ProcessedVisit> visits = processedVisitJdbcService.findByUserAndTimeOverlap(
                userToFetchDataFrom, startOfRange, endOfRange);
            Instant nameAt = endOfRange;

            // Group visits by place and create response
            Map<SignificantPlace, List<ProcessedVisit>> visitsByPlace = visits.stream()
                .collect(Collectors.groupingBy(ProcessedVisit::getPlace));

            List<ProcessedVisitResponse.PlaceVisitSummary> placeSummaries = visitsByPlace.entrySet().stream()
                .map(entry -> {
                    SignificantPlace place = entry.getKey();
                    List<ProcessedVisit> placeVisits = entry.getValue();
                    
                    // Create PlaceInfo DTO
                    PlaceInfo placeInfo = new PlaceInfo(
                        place.getId(),
                        placeNameResolver.displayName(place, nameAt),
                        place.getAddress(),
                        place.getCity(),
                        place.getCountryCode(),
                        place.getLatitudeCentroid(),
                        place.getLongitudeCentroid(),
                        place.getType(),
                        place.getPolygon()
                    );
                    
                    // Create VisitDetail DTOs
                    List<ProcessedVisitResponse.VisitDetail> visitDetails = placeVisits.stream()
                        .map(visit -> new ProcessedVisitResponse.VisitDetail(
                            visit.getId(),
                            visit.getStartTime().toString(),
                            visit.getEndTime().toString(),
                            visit.getDurationSeconds()
                        ))
                        .collect(Collectors.toList());
                    
                    long totalDurationMs = placeVisits.stream()
                        .mapToLong(ProcessedVisit::getDurationSeconds)
                        .sum() * 1000; // Convert to milliseconds
                    
                    String color = generateColorForPlace(place);
                    
                    return new ProcessedVisitResponse.PlaceVisitSummary(
                        placeInfo, visitDetails, totalDurationMs, placeVisits.size(), color);
                })
                .sorted((a, b) -> Long.compare(b.getTotalDurationMs(), a.getTotalDurationMs()))
                .collect(Collectors.toList());

            return ResponseEntity.ok(new ProcessedVisitResponse(placeSummaries));
            
        } catch (DateTimeParseException e) {
            return ResponseEntity.badRequest().body(Map.of(
                "error", "Invalid date format. Expected format: YYYY-MM-DD or YYYY-MM-DDTHH:MM:SS"
            ));
        } catch (ForbiddenException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Error fetching processed visits", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Error fetching processed visits: " + e.getMessage()));
        }
    }

    private String generateColorForPlace(SignificantPlace place) {
        if (place.getId() == null) {
            return "#3388ff";
        }
        
        // Generate a color based on the place ID
        int hash = place.getId().hashCode();
        int r = (hash & 0xFF0000) >> 16;
        int g = (hash & 0x00FF00) >> 8;
        int b = hash & 0x0000FF;
        
        // Ensure colors are not too dark
        r = Math.max(r, 100);
        g = Math.max(g, 100);
        b = Math.max(b, 100);
        
        return String.format("#%02x%02x%02x", r, g, b);
    }
}
