package com.dedicatedcode.reitti.service;

import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.memory.HeaderType;
import com.dedicatedcode.reitti.model.memory.Memory;
import com.dedicatedcode.reitti.model.memory.MemoryBlockPart;
import com.dedicatedcode.reitti.model.memory.MemoryBlockText;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.model.security.UserSettings;
import com.dedicatedcode.reitti.repository.ProcessedVisitJdbcService;
import com.dedicatedcode.reitti.repository.TripJdbcService;
import com.dedicatedcode.reitti.repository.UserSettingsJdbcService;
import com.dedicatedcode.reitti.service.integration.ImmichIntegrationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MemoryBlockGenerationServiceTest {

    private ProcessedVisitJdbcService processedVisitJdbcService;
    private TripJdbcService tripJdbcService;
    private ImmichIntegrationService immichIntegrationService;
    private StorageService storageService;
    private HomeDetectionService homeDetectionService;
    private UserSettingsJdbcService userSettingsJdbcService;
    private MemoryBlockGenerationService service;

    @BeforeEach
    void setUp() {
        processedVisitJdbcService = mock(ProcessedVisitJdbcService.class);
        tripJdbcService = mock(TripJdbcService.class);
        immichIntegrationService = mock(ImmichIntegrationService.class);
        storageService = mock(StorageService.class);
        homeDetectionService = mock(HomeDetectionService.class);
        userSettingsJdbcService = mock(UserSettingsJdbcService.class);

        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        I18nService i18nService = new I18nService(messageSource);

        service = new MemoryBlockGenerationService(
                processedVisitJdbcService,
                tripJdbcService,
                i18nService,
                immichIntegrationService,
                storageService,
                homeDetectionService,
                userSettingsJdbcService
        );
    }

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void generateIntroductionTextResolvesCountryNameViaCldrWithoutThrowing() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        List<MemoryBlockPart> parts = runGenerateWithAccommodationCountry("cn");

        assertThat(parts).isNotEmpty();
        assertThat(parts.getFirst()).isInstanceOf(MemoryBlockText.class);
        MemoryBlockText intro = (MemoryBlockText) parts.getFirst();
        assertThat(intro.getContent()).contains("China");
    }

    @Test
    void generateIntroductionTextUsesUnknownCountryLabelWhenCountryCodeIsNull() {
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);

        List<MemoryBlockPart> parts = runGenerateWithAccommodationCountry(null);

        assertThat(parts).isNotEmpty();
        assertThat(parts.getFirst()).isInstanceOf(MemoryBlockText.class);
        MemoryBlockText intro = (MemoryBlockText) parts.getFirst();
        assertThat(intro.getContent()).contains("未知");
    }

    private List<MemoryBlockPart> runGenerateWithAccommodationCountry(String countryCode) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(1L);

        UserSettings settings = mock(UserSettings.class);
        when(settings.getDayStartTime()).thenReturn(LocalTime.MIDNIGHT);
        when(userSettingsJdbcService.getOrCreateDefaultSettings(1L)).thenReturn(settings);

        Instant start = Instant.parse("2026-12-20T00:00:00Z");
        Instant end = Instant.parse("2026-12-21T23:59:59Z");
        Memory memory = new Memory("Trip", null, start, end, HeaderType.MAP, null);

        SignificantPlace homePlace = mock(SignificantPlace.class);
        when(homePlace.getId()).thenReturn(10L);
        when(homePlace.getName()).thenReturn("Home");
        when(homePlace.getCity()).thenReturn("Beijing");
        when(homePlace.getLatitudeCentroid()).thenReturn(39.9042);
        when(homePlace.getLongitudeCentroid()).thenReturn(116.4074);

        SignificantPlace hotelPlace = mock(SignificantPlace.class);
        when(hotelPlace.getId()).thenReturn(20L);
        when(hotelPlace.getName()).thenReturn("Hotel");
        when(hotelPlace.getCity()).thenReturn("Shanghai");
        when(hotelPlace.getCountryCode()).thenReturn(countryCode);
        when(hotelPlace.getLatitudeCentroid()).thenReturn(31.2304);
        when(hotelPlace.getLongitudeCentroid()).thenReturn(121.4737);

        SignificantPlace sightPlace = mock(SignificantPlace.class);
        when(sightPlace.getId()).thenReturn(30L);
        when(sightPlace.getName()).thenReturn("Museum");
        when(sightPlace.getCity()).thenReturn("Shanghai");
        when(sightPlace.getType()).thenReturn(SignificantPlace.PlaceType.OTHER);
        when(sightPlace.getLatitudeCentroid()).thenReturn(31.2280);
        when(sightPlace.getLongitudeCentroid()).thenReturn(121.4750);

        ProcessedVisit homeVisit = new ProcessedVisit(1L, homePlace, start.minusSeconds(3600), start, 3600L, Map.of(), 1L);
        ProcessedVisit hotelVisit = new ProcessedVisit(2L, hotelPlace, start.plusSeconds(3600), start.plusSeconds(36000), 32400L, Map.of(), 1L);
        ProcessedVisit sightVisit = new ProcessedVisit(3L, sightPlace, start.plusSeconds(40000), start.plusSeconds(47200), 7200L, Map.of(), 1L);

        List<ProcessedVisit> rangeVisits = List.of(hotelVisit, sightVisit);
        List<ProcessedVisit> beforeVisits = List.of(homeVisit);

        when(processedVisitJdbcService.findByUserAndTimeOverlap(eq(user), eq(start), eq(end))).thenReturn(rangeVisits);
        when(processedVisitJdbcService.findByUserAndTimeOverlap(eq(user), eq(start.minusSeconds(7 * 86400)), eq(start))).thenReturn(beforeVisits);
        when(processedVisitJdbcService.findByUserAndTimeOverlap(eq(user), eq(end), eq(end.plusSeconds(7 * 86400)))).thenReturn(List.of());
        when(tripJdbcService.findByUserAndTimeOverlap(eq(user), any(), any())).thenReturn(List.of());

        when(homeDetectionService.findAccommodation(eq(rangeVisits), eq(start), eq(end))).thenReturn(Optional.of(hotelVisit));
        when(homeDetectionService.findAccommodation(eq(beforeVisits), any(), any())).thenReturn(Optional.of(homeVisit));
        when(homeDetectionService.findAccommodation(eq(List.of()), any(), any())).thenReturn(Optional.empty());

        return service.generate(user, memory, ZoneId.of("Asia/Shanghai"));
    }
}
