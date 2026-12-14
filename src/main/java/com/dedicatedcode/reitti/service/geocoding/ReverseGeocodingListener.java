package com.dedicatedcode.reitti.service.geocoding;

import com.dedicatedcode.reitti.model.PlaceInformationOverride;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.*;
import com.dedicatedcode.reitti.service.JobContext;
import com.dedicatedcode.reitti.service.PlaceHistoryService;
import com.dedicatedcode.reitti.service.UserNotificationService;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class ReverseGeocodingListener implements Job {
    private static final Logger logger = LoggerFactory.getLogger(ReverseGeocodingListener.class);

    private final SignificantPlaceJdbcService significantPlaceJdbcService;
    private final PreviewSignificantPlaceJdbcService previewSignificantPlaceJdbcService;
    private final GeocodeServiceManager geocodeServiceManager;
    private final SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService;
    private final PlaceHistoryService placeHistoryService;
    private final UserNotificationService userNotificationService;
    private final UserJdbcService userJdbcService;
    private final JobMetadataRepository jobMetadataRepository;

    @Autowired
    public ReverseGeocodingListener(SignificantPlaceJdbcService significantPlaceJdbcService,
                                    PreviewSignificantPlaceJdbcService previewSignificantPlaceJdbcService,
                                    GeocodeServiceManager geocodeServiceManager, SignificantPlaceOverrideJdbcService significantPlaceOverrideJdbcService,
                                    PlaceHistoryService placeHistoryService,
                                    UserNotificationService userNotificationService, UserJdbcService userJdbcService,
                                    JobMetadataRepository jobMetadataRepository) {
        this.significantPlaceJdbcService = significantPlaceJdbcService;
        this.previewSignificantPlaceJdbcService = previewSignificantPlaceJdbcService;
        this.geocodeServiceManager = geocodeServiceManager;
        this.significantPlaceOverrideJdbcService = significantPlaceOverrideJdbcService;
        this.placeHistoryService = placeHistoryService;
        this.userNotificationService = userNotificationService;
        this.userJdbcService = userJdbcService;
        this.jobMetadataRepository = jobMetadataRepository;
    }

    @Override
    public void execute(JobExecutionContext context) throws JobExecutionException {
        JobDataMap dataMap = context.getMergedJobDataMap();
        execute(TaskData.fromJson((String) dataMap.get("data")));
    }

    public void execute(TaskData event) {
        logger.info("Received SignificantPlaceCreatedEvent for place ID: {}", event.placeId());

        User user = userJdbcService.findByUsername(event.username()).orElseThrow();
        Optional<SignificantPlace> placeOptional = event.previewId() == null ? significantPlaceJdbcService.findById(event.placeId()) : previewSignificantPlaceJdbcService.findById(event.placeId());
        if (placeOptional.isEmpty()) {
            logger.error("Could not find SignificantPlace with ID: {}", event.placeId());
            return;
        }

        SignificantPlace place = placeOptional.get();

        jobMetadataRepository.updateProgress(event.getJobId(), 0, 1, "Reverse geocoding place ...");
        geocodePlace(user, place, event.previewId(), event.previewId() == null);
        jobMetadataRepository.updateProgress(event.getJobId(), 1, 1, "Done");
    }

    public void geocodePlace(User user, SignificantPlace place, String previewId, boolean recordResponse) {
        try {
            Optional<GeocodeResult> resultOpt = this.geocodeServiceManager.reverseGeocode(place, recordResponse);

            if (resultOpt.isPresent()) {
                GeocodeResult result = resultOpt.get();

                if (previewId == null) {
                    this.placeHistoryService.replaceOsmHistory(place.getId(), result);
                    place = this.placeHistoryService.withHistoryState(place, result);
                } else {
                    place = place.withName(result.label())
                            .withAddress(this.placeHistoryService.formattedAddress(result))
                            .withCity(result.city())
                            .withCountryCode(result.countryCode());
                }

                place = place.withType(result.placeType()).withGeocoded(true);

                Optional<PlaceInformationOverride> override = this.significantPlaceOverrideJdbcService.findByUserAndPoint(user, place);
                if (override.isPresent()) {
                    logger.info("Found override for place ID: {} with name: {}, type: {}, timezone: {}", place.getId(), override.get().name(), override.get().category(), override.get().timezone());
                    place = place.withType(override.get().category()).withTimezone(override.get().timezone());
                    this.significantPlaceOverrideJdbcService.attachToPlace(user, place);
                }
                if (previewId == null) {
                    place = significantPlaceJdbcService.updatePlaceSettings(user, place.withGeocoded(true));
                    if (override.isPresent() && override.get().name() != null && !override.get().name().isBlank()) {
                        this.placeHistoryService.materializeCurrent(user, place, override.get().name(),
                                override.get().category(), override.get().address(), override.get().city(),
                                override.get().countryCode());
                        place = significantPlaceJdbcService.findById(place.getId()).orElse(place);
                    }
                    userNotificationService.placeUpdate(user, place, null);
                } else {
                    previewSignificantPlaceJdbcService.update(place.withGeocoded(true));
                    userNotificationService.placeUpdate(user, place, previewId);

                }
                logger.info("Updated place ID: {} with geocoding data: {}", place.getId(), result.label());
            } else {
                logger.warn("No geocoding results found for place ID: {}", place.getId());
            }
        } catch (Exception e) {
            logger.error("Error during reverse geocoding for place ID: {}", place.getId(), e);
        }
    }

    public static final class TaskData extends JobContext<TaskData> {
        private final String username;
        private final String previewId;
        private final Long placeId;
        private final Double latitude;
        private final Double longitude;
        private final String traceId;

        @JsonCreator
        public TaskData(@JsonProperty("username") String username,
                        @JsonProperty("previewId") String previewId,
                        @JsonProperty("placeId") Long placeId,
                        @JsonProperty("latitude") Double latitude,
                        @JsonProperty("longitude") Double longitude,
                        @JsonProperty("traceId") String traceId,
                        @JsonProperty("jobId") UUID jobId,
                        @JsonProperty("parentJobId") UUID parentJobId) {
            super(jobId, parentJobId);
            this.username = username;
            this.previewId = previewId;
            this.placeId = placeId;
            this.latitude = latitude;
            this.longitude = longitude;
            this.traceId = traceId;
        }

        public TaskData(String username,
                        String previewId,
                        Long placeId,
                        Double latitude,
                        Double longitude,
                        String traceId) {
            this(username, previewId, placeId, latitude, longitude, traceId, null, null);
        }

        public static TaskData fromJson(String json) {
            return JobContext.fromJson(json, TaskData.class);
        }

        @Override
        public String toString() {
            return "SignificantPlaceCreatedEvent{" +
                    "username='" + username + '\'' +
                    ", previewId='" + previewId + '\'' +
                    ", placeId=" + placeId +
                    ", latitude=" + latitude +
                    ", longitude=" + longitude +
                    ", traceId='" + traceId + '\'' +
                    '}';
        }

        public String username() {
            return username;
        }

        public String previewId() {
            return previewId;
        }

        public Long placeId() {
            return placeId;
        }

        public Double latitude() {
            return latitude;
        }

        public Double longitude() {
            return longitude;
        }

        public String traceId() {
            return traceId;
        }

        @Override
        public TaskData withJobId(UUID jobId) {
            return new TaskData(username, previewId, placeId, latitude, longitude, traceId, jobId, parentJobId);
        }

        @Override
        public TaskData withParentJobId(UUID parentJobId) {
            return new TaskData(username, previewId, placeId, latitude, longitude, traceId, jobId, parentJobId);
        }
    }
}
