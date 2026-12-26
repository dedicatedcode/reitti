package com.dedicatedcode.reitti.e2e;

import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geo.TransportMode;
import com.dedicatedcode.reitti.model.security.User;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

@E2ETest
class TimelineAndTimezoneE2ETest extends BrowserTestBase {

    private static final String PASSWORD = "test-password-123";

    @Test
    void timelineLoadsSeededVisitAndTripAndUpdatesTransportMode() {
        User user = testingService.randomUserWithPassword(PASSWORD);
        SignificantPlace home = testingService.newSignificantPlace(user, 53.5511, 9.9937, "Home Base");
        SignificantPlace office = testingService.newSignificantPlace(user, 53.5611, 10.0037, "Downtown Office");

        ProcessedVisit morningVisit = testingService.createVisit(user, home,
                Instant.parse("2025-06-15T07:00:00Z"),
                Instant.parse("2025-06-15T08:00:00Z"));
        ProcessedVisit workVisit = testingService.createVisit(user, office,
                Instant.parse("2025-06-15T08:30:00Z"),
                Instant.parse("2025-06-15T12:00:00Z"));
        testingService.createTrip(user, morningVisit, workVisit, TransportMode.UNKNOWN);

        loginAs(user, PASSWORD);
        page.navigate(url("/?startDate=2025-06-15&endDate=2025-06-15"));

        assertThat(page.locator("#new-map canvas.maplibregl-canvas")).isVisible();
        assertThat(page.locator("#deckgl-overlay")).isVisible();
        assertThat(page.getByTestId("timeline-entry")).hasCount(3);
        assertThat(page.locator("#timeline-content")).containsText("Home Base");
        assertThat(page.locator("#timeline-content")).containsText("Downtown Office");

        // Edit trip transport mode via HTMX dialog + form POST
        page.getByTestId("timeline-trip-edit-transport").first().click();
        assertThat(page.getByTestId("transport-mode-dialog")).isVisible();
        page.getByTestId("transport-mode-select").first().selectOption(TransportMode.WALKING.name());
        page.getByTestId("transport-mode-save").click();

        assertThat(page).hasURL(Pattern.compile(".*startDate=2025-06-15.*"));
        assertThat(page.locator(".segment-chip").first()).isVisible();
    }

    @Test
    void datePickerSelectsExactDateInNegativeUtcOffset() {
        User user = seedTwoDayVisits();

        useContext("en-US", "America/New_York");
        page.clock().setFixedTime("2025-06-16T01:30:00Z");
        loginAs(user, PASSWORD);
        page.navigate(url("/?startDate=2025-06-15&endDate=2025-06-15"));

        assertThat(page.locator("#timeline-content")).containsText("Midtown Library");
        page.locator(".timeband-item[data-date='2025-06-14']").click();
        assertThat(page).hasURL(Pattern.compile(".*startDate=2025-06-14&endDate=2025-06-14.*"));
        assertThat(page.locator("#timeline-content")).containsText("Manhattan Bakery");
    }

    @Test
    void datePickerSelectsExactDateInPositiveUtcOffsetAndNonEnglishLocale() {
        User user = seedTwoDayVisits();

        useContext("de-DE", "Europe/Berlin");
        page.clock().setFixedTime("2025-06-15T22:30:00Z");
        loginAs(user, PASSWORD);
        page.navigate(url("/?startDate=2025-06-15&endDate=2025-06-15"));

        assertThat(page.locator("#timeline-content")).containsText("Midtown Library");
        page.locator(".timeband-item[data-date='2025-06-14']").click();
        assertThat(page).hasURL(Pattern.compile(".*startDate=2025-06-14&endDate=2025-06-14.*"));
        assertThat(page.locator("#timeline-content")).containsText("Manhattan Bakery");
    }

    private User seedTwoDayVisits() {
        User user = testingService.randomUserWithPassword(PASSWORD);
        SignificantPlace day14Place = testingService.newSignificantPlace(user, 40.7128, -74.0060, "Manhattan Bakery");
        SignificantPlace day15Place = testingService.newSignificantPlace(user, 40.7580, -73.9855, "Midtown Library");

        testingService.createVisit(user, day14Place,
                Instant.parse("2025-06-14T14:00:00Z"),
                Instant.parse("2025-06-14T15:30:00Z"));
        testingService.createVisit(user, day15Place,
                Instant.parse("2025-06-15T14:00:00Z"),
                Instant.parse("2025-06-15T15:30:00Z"));
        return user;
    }
}
