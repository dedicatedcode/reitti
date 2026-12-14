package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.UserType;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.GeocodeServiceJdbcService;
import com.dedicatedcode.reitti.service.I18nService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeService;
import com.dedicatedcode.reitti.service.geocoding.GeocodeServiceManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import static com.dedicatedcode.reitti.model.geocoding.GeocoderType.GEO_APIFY;

@Controller
@RequestMapping("/settings/geocode-services")
public class GeoCodingSettingsController {

    private final GeocodeServiceJdbcService geocodeServiceJdbcService;
    private final GeocodeServiceManager geocodeServiceManager;
    private final I18nService i18n;
    private final boolean dataManagementEnabled;
    private final int maxErrors;
    private final boolean photonConfigured;
    private final String photonBaseUrl;

    public GeoCodingSettingsController(GeocodeServiceJdbcService geocodeServiceJdbcService,
                                       GeocodeServiceManager geocodeServiceManager,
                                       I18nService i18n,
                                       @Value("${reitti.geocoding.photon.base-url:}") String photonBaseUrl,
                                       @Value("${reitti.data-management.enabled:false}") boolean dataManagementEnabled,
                                       @Value("${reitti.geocoding.max-errors}") int maxErrors) {
        this.geocodeServiceJdbcService = geocodeServiceJdbcService;
        this.geocodeServiceManager = geocodeServiceManager;
        this.i18n = i18n;
        this.dataManagementEnabled = dataManagementEnabled;
        this.maxErrors = maxErrors;
        this.photonConfigured = StringUtils.hasText(photonBaseUrl);
        this.photonBaseUrl = photonBaseUrl;
    }

    @GetMapping
    public String getPage(@AuthenticationPrincipal User user, Model model) {
        if (user.getUserType() == UserType.LIVE_DATA_ONLY) {
            model.addAttribute("activeSection", "geocode-services");
            model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
            model.addAttribute("dataManagementEnabled", dataManagementEnabled);
            return "settings/unavailable";
        }
        model.addAttribute("activeSection", "geocode-services");
        model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);
        model.addAttribute("dataManagementEnabled", dataManagementEnabled);
        model.addAttribute("photonConfigured", photonConfigured);
        model.addAttribute("photonBaseUrl", photonBaseUrl);
        model.addAttribute("geocodeServices", geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc());
        model.addAttribute("geocodeServiceTypes", Arrays.stream(GeocoderType.values()).sorted(Comparator.comparing(Enum::name)));
        model.addAttribute("maxErrors", maxErrors);
        return "settings/geocode-services";
    }

    @GetMapping("/geocode-services-content")
    public String getGeocodeServicesContent(Model model) {
        model.addAttribute("geocodeServices", geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc());
        model.addAttribute("photonConfigured", photonConfigured);
        model.addAttribute("photonBaseUrl", photonBaseUrl);
        model.addAttribute("geocodeServiceTypes", Arrays.stream(GeocoderType.values()).sorted(Comparator.comparing(Enum::name)));
        model.addAttribute("maxErrors", maxErrors);
        return "settings/geocode-services :: geocode-services-content";
    }

    @GetMapping("/type-fields")
    public String getTypeFields(@RequestParam GeocoderType type,
                                @RequestParam(required = false) Long id,
                                Model model) {
        model.addAttribute("type", type);
        if (id != null) {
            geocodeServiceJdbcService.findById(id).ifPresent(service -> model.addAttribute("service", service));
        }
        return "settings/fragments/geocoding :: type-fields";
    }

    @GetMapping("/edit/{id}")
    public String editService(@PathVariable Long id, Model model) {
        GeocodeService service = geocodeServiceJdbcService.findById(id).orElseThrow();
        model.addAttribute("service", service);
        model.addAttribute("type", service.getType());
        model.addAttribute("geocodeServiceTypes", Arrays.stream(GeocoderType.values()).sorted(Comparator.comparing(Enum::name)));
        return "settings/fragments/geocoding :: edit-form";
    }

    @PostMapping("/test-config")
    public String testConfiguration(@RequestParam GeocoderType type,
                                    @RequestParam(required = false) String url,
                                    @RequestParam(required = false) String apiKey,
                                    @RequestParam(required = false) String lang,
                                    @RequestParam(required = false) Integer limit,
                                    @RequestParam(required = false) Double radius,
                                    @RequestParam(defaultValue = "false") boolean history,
                                    Model model) {
        double testLat = 48.8584;
        double testLng = 2.2945;
        try {
            GeocodeService tmpService = verifySelection(type, url, apiKey, lang, limit, radius, history);
            Map<String, Object> result = geocodeServiceManager.test(tmpService, testLat, testLng);
            model.addAttribute("testResult", result);

        } catch (Exception e) {
            model.addAttribute("testResult", Map.of("success", false, "message", e.getMessage()));
        }
        return "settings/fragments/geocoding :: test-result-display";
    }

    private GeocodeService verifySelection(GeocoderType type, String url, String apiKey, String lang, Integer limit, Double radius, boolean history) {
        if (type != GEO_APIFY && (url == null || url.isEmpty())) {
            throw new IllegalArgumentException("Url must not be empty");
        }
        if (Objects.requireNonNull(type) == GEO_APIFY) {
            if (apiKey == null || apiKey.isEmpty()) {
                throw new IllegalArgumentException("Api key must not be empty");
            }
        }
        url = type == GEO_APIFY ? "https://api.geoapify.com/" : url;
        Map<String, String> params = new HashMap<>();
        if (lang != null && !lang.isEmpty()) {
            params.put("language", lang);
        }
        if (limit != null) {
            params.put("limit", limit.toString());
        }
        if (radius != null) {
            params.put("radius", radius.toString());
        }
        if (apiKey != null && !apiKey.isEmpty()) {
            params.put("apiKey", apiKey);
        }
        if (type == GeocoderType.PAIKKA) {
            params.put("history", String.valueOf(history));
        }
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return new GeocodeService("TMP", url, false, 0, null, null, type, 0, params);
    }

    @PostMapping
    public String saveGeocodeService(@RequestParam(required = false) Long id,
                                     @RequestParam String name,
                                     @RequestParam(required = false) String url,
                                     @RequestParam GeocoderType type,
                                     @RequestParam(required = false) String apiKey,
                                     @RequestParam(required = false, name = "lang") String language,
                                     @RequestParam(required = false) Integer limit,
                                     @RequestParam(required = false) Double radius,
                                     @RequestParam(defaultValue = "false") boolean history,
                                     @RequestParam int priority,
                                     Model model) {
        try {
            Map<String, String> params = new HashMap<>();
            if (language != null && !language.isEmpty()) {
                params.put("language", language);
            }
            if (limit != null) {
                params.put("limit", limit.toString());
            }
            if (radius != null) {
                params.put("radius", radius.toString());
            }
            if (apiKey != null && !apiKey.isEmpty()) {
                params.put("apiKey", apiKey);
            }
            if (type == GeocoderType.PAIKKA) {
                params.put("history", String.valueOf(history));
            }
            if (type == GEO_APIFY) {
                url = "https://api.geoapify.com";
            }
            if (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }

            GeocodeService service;
            if (id != null) {
                GeocodeService existing = geocodeServiceJdbcService.findById(id).orElseThrow();
                service = new GeocodeService(id, name, url, existing.isEnabled(), existing.getErrorCount(), existing.getLastUsed(), existing.getLastError(), type, params, priority, existing.getVersion());
                model.addAttribute("successMessage", i18n.translate("message.success.geocode.updated"));
            } else {
                service = new GeocodeService(name, url, true, 0, null, null, type, priority, params);
                model.addAttribute("successMessage", i18n.translate("message.success.geocode.created"));
            }

            geocodeServiceJdbcService.save(service);
        } catch (Exception e) {
            model.addAttribute("errorMessage", i18n.translate("message.error.geocode.creation", e.getMessage()));
        }

        addDefaultModeAttributes(model);
        return "settings/geocode-services :: geocode-services-content";
    }

    @PostMapping("/{id}/toggle")
    public String toggleGeocodeService(@PathVariable Long id, Model model) {
        GeocodeService service = geocodeServiceJdbcService.findById(id).orElseThrow();
        service = service.withEnabled(!service.isEnabled());
        if (service.isEnabled()) {
            service = service.resetErrorCount();
        }
        geocodeServiceJdbcService.save(service);
        addDefaultModeAttributes(model);

        return "settings/geocode-services :: geocode-services-content";
    }

    @PostMapping("/{id}/delete")
    public String deleteGeocodeService(@PathVariable Long id, Model model) {
        GeocodeService service = geocodeServiceJdbcService.findById(id).orElseThrow();
        geocodeServiceJdbcService.delete(service);
        addDefaultModeAttributes(model);

        return "settings/geocode-services :: geocode-services-content";
    }

    @PostMapping("/{id}/reset-errors")
    public String resetGeocodeServiceErrors(@PathVariable Long id, Model model) {
        GeocodeService service = geocodeServiceJdbcService.findById(id).orElseThrow();
        geocodeServiceJdbcService.save(service.resetErrorCount().withEnabled(true));
        addDefaultModeAttributes(model);

        return "settings/geocode-services :: geocode-services-content";
    }

    private void addDefaultModeAttributes(Model model) {
        model.addAttribute("geocodeServices", geocodeServiceJdbcService.findAllByOrderByPriorityAndNameAsc());
        model.addAttribute("photonConfigured", photonConfigured);
        model.addAttribute("photonBaseUrl", photonBaseUrl);
        model.addAttribute("maxErrors", maxErrors);
        model.addAttribute("geocodeServiceTypes", Arrays.stream(GeocoderType.values()).sorted(Comparator.comparing(Enum::name)));
    }
}
