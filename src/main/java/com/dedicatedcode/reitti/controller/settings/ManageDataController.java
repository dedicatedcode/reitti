package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.UserType;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.*;
import com.dedicatedcode.reitti.service.I18nService;
import com.dedicatedcode.reitti.service.PlaceService;
import com.dedicatedcode.reitti.service.geocoding.BulkReverseGeocodingJob;
import com.dedicatedcode.reitti.service.jobs.JobSchedulingService;
import com.dedicatedcode.reitti.service.jobs.JobType;
import com.dedicatedcode.reitti.service.processing.ProcessingPipelineTask;
import jakarta.servlet.http.HttpServletRequest;
import org.quartz.JobDetail;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class ManageDataController {

    private final boolean dataManagementEnabled;
    private final boolean deleteAllHostnameVerificationEnabled;
    private final TripJdbcService tripJdbcService;
    private final ProcessedVisitJdbcService processedVisitJdbcService;
    private final JobDetail processingTask;
    private final JobDetail bulkReverseGeocodingTask;
    private final RawLocationPointJdbcService rawLocationPointJdbcService;
    private final UserSettingsJdbcService userSettingsJdbcService;
    private final SignificantPlaceJdbcService significantPlaceJdbcService;
    private final PlaceService placeService;
    private final I18nService i18n;
    private final JobSchedulingService jobScheduler;
    private final SourceLocationPointJdbcService sourceLocationPointJdbcService;

    public ManageDataController(@Value("${reitti.data-management.enabled:false}") boolean dataManagementEnabled,
                                @Value("${reitti.data-management.delete-all.hostname-verification.enabled:true}") boolean deleteAllHostnameVerificationEnabled,
                                TripJdbcService tripJdbcService,
                                ProcessedVisitJdbcService processedVisitJdbcService,
                                @Qualifier("processingPipelineJob") JobDetail processingPipelineTask,
                                @Qualifier("bulkReverseGeocodingJobDetail") JobDetail bulkReverseGeocodingTask,
                                RawLocationPointJdbcService rawLocationPointJdbcService,
                                UserSettingsJdbcService userSettingsJdbcService,
                                SignificantPlaceJdbcService significantPlaceJdbcService,
                                PlaceService placeService,
                                I18nService i18nService,
                                JobSchedulingService jobScheduler,
                                SourceLocationPointJdbcService sourceLocationPointJdbcService) {
        this.dataManagementEnabled = dataManagementEnabled;
        this.deleteAllHostnameVerificationEnabled = deleteAllHostnameVerificationEnabled;
        this.tripJdbcService = tripJdbcService;
        this.processedVisitJdbcService = processedVisitJdbcService;
        this.processingTask = processingPipelineTask;
        this.bulkReverseGeocodingTask = bulkReverseGeocodingTask;
        this.rawLocationPointJdbcService = rawLocationPointJdbcService;
        this.userSettingsJdbcService = userSettingsJdbcService;
        this.significantPlaceJdbcService = significantPlaceJdbcService;
        this.placeService = placeService;
        this.i18n = i18nService;
        this.jobScheduler = jobScheduler;
        this.sourceLocationPointJdbcService = sourceLocationPointJdbcService;
    }

    @GetMapping("/settings/manage-data")
    public String getPage(@AuthenticationPrincipal User user, Model model, HttpServletRequest request) {
        if (user.getUserType() == UserType.LIVE_DATA_ONLY) {
            model.addAttribute("activeSection", "manage-data");
            model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
            model.addAttribute("dataManagementEnabled", dataManagementEnabled);
            return "settings/unavailable";
        }
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }
        model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
        model.addAttribute("activeSection", "manage-data");
        model.addAttribute("dataManagementEnabled", true);
        
        // Add verification info
        model.addAttribute("deleteAllRequiresVerification", deleteAllHostnameVerificationEnabled);
        if (deleteAllHostnameVerificationEnabled) {
            model.addAttribute("serverHostname", request.getServerName());
        }
        
        return "settings/manage-data";
    }

    @GetMapping("/settings/manage-data-content")
    public String getManageDataContent(HttpServletRequest request, Model model) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }
        // Ensure verification info is available if fragment is loaded directly
        model.addAttribute("deleteAllRequiresVerification", deleteAllHostnameVerificationEnabled);
        if (deleteAllHostnameVerificationEnabled) {
            model.addAttribute("serverHostname", request.getServerName());
        }
        return "settings/manage-data :: manage-data-content";
    }

    @PostMapping("/settings/manage-data/process-visits-trips")
    public String processVisitsTrips(@AuthenticationPrincipal User user, Model model) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }

        try {
            jobScheduler.enqueueTask(processingTask, new ProcessingPipelineTask.TaskData(user.getUsername(), null, null),
                                     JobSchedulingService.Metadata.builder()
                                             .user(user)
                                             .friendlyName("Manual processing")
                                             .jobType(JobType.LOCATION_PROCESSING).build());
            model.addAttribute("successMessage", i18n.translate("data.process.success"));
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18n.translate("data.process.error", e.getMessage()));
        }

        return "settings/manage-data :: manage-data-content";
    }

    @PostMapping("/settings/manage-data/clear-and-reprocess")
    public String clearAndReprocess(@AuthenticationPrincipal User user, Model model) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }

        try {
            clearProcessedDataExceptPlaces(user);
            this.jobScheduler.enqueueTask(processingTask, new ProcessingPipelineTask.TaskData(user.getUsername(), null, null).withFullReprocess(),
                                 JobSchedulingService.Metadata.builder()
                                         .user(user)
                                         .friendlyName("Manual processing")
                                         .jobType(JobType.LOCATION_PROCESSING).build());
            model.addAttribute("successMessage", i18n.translate("data.clear.reprocess.success"));
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18n.translate("data.clear.reprocess.error", e.getMessage()));
        }

        return "settings/manage-data :: manage-data-content";
    }

    @GetMapping("/settings/manage-data/clear-geocoding-dialog")
    public String getClearGeocodingDialog(@AuthenticationPrincipal User user, Model model) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }
        model.addAttribute("placeCount", significantPlaceJdbcService.findAllByUser(user).size());
        return "settings/fragments/geocoding :: clear-geocoding-dialog";
    }

    @PostMapping("/settings/manage-data/clear-and-regeocode")
    public String clearAndRegeocode(@AuthenticationPrincipal User user, Model model, HttpServletRequest request) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }

        try {
            int placeCount = significantPlaceJdbcService.findAllByUser(user).size();
            placeService.clearGeocodingDataForUser(user);
            if (placeCount == 0) {
                model.addAttribute("successMessage", i18n.translate("geocoding.no.places"));
            } else {
                BulkReverseGeocodingJob.TaskData event = new BulkReverseGeocodingJob.TaskData(user.getUsername(), false);
                this.jobScheduler.enqueueTask(bulkReverseGeocodingTask, event,
                                              JobSchedulingService.Metadata.builder()
                                                      .user(user)
                                                      .friendlyName("Clear and re-geocode all places")
                                                      .jobType(JobType.REVERSE_GEOCODE).build());
                model.addAttribute("successMessage", i18n.translate("data.clear.geocoding.success", placeCount));
            }
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18n.translate("data.clear.geocoding.error", e.getMessage()));
        }

        model.addAttribute("deleteAllRequiresVerification", deleteAllHostnameVerificationEnabled);
        if (deleteAllHostnameVerificationEnabled) {
            model.addAttribute("serverHostname", request.getServerName());
        }

        return "settings/manage-data :: manage-data-content";
    }

    @PostMapping("/settings/manage-data/remove-all-data")
    public String removeAllData(@AuthenticationPrincipal User user, Model model, HttpServletRequest request, @RequestParam(value = "hostname", required = false) String hostname) {
        if (!dataManagementEnabled) {
            throw new RuntimeException("Data management is not enabled");
        }

        // Hostname verification check
        if (deleteAllHostnameVerificationEnabled) {
            String expectedHostname = request.getServerName();
            if (hostname == null || !hostname.trim().equals(expectedHostname)) {
                model.addAttribute("errorMessage", i18n.translate("data.remove.all.error.hostname-verification", expectedHostname));
                // Re-add attributes needed for the view
                model.addAttribute("deleteAllRequiresVerification", true);
                model.addAttribute("serverHostname", expectedHostname);
                return "settings/manage-data :: manage-data-content";
            }
        }

        try {
            removeAllDataExceptPlaces(user);
            model.addAttribute("successMessage", i18n.translate("data.remove.all.success"));
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18n.translate("data.remove.all.error", e.getMessage()));
        }

        // Re-add attributes needed for the view
        model.addAttribute("deleteAllRequiresVerification", deleteAllHostnameVerificationEnabled);
        if (deleteAllHostnameVerificationEnabled) {
            model.addAttribute("serverHostname", request.getServerName());
        }

        return "settings/manage-data :: manage-data-content";
    }

    private void clearProcessedDataExceptPlaces(User user) {
        tripJdbcService.deleteAllForUser(user);
        processedVisitJdbcService.deleteAllForUser(user);
    }

    private void removeAllDataExceptPlaces(User user) {
        this.userSettingsJdbcService.deleteNewestData(user);
        tripJdbcService.deleteAllForUser(user);
        processedVisitJdbcService.deleteAllForUser(user);
        rawLocationPointJdbcService.deleteAllForUser(user);
        sourceLocationPointJdbcService.deleteAllForUser(user);
    }

}
