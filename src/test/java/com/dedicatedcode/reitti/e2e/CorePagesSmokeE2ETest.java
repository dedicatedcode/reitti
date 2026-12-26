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
class CorePagesSmokeE2ETest extends BrowserTestBase {

    private static final String PASSWORD = "test-password-123";

    @Test
    void memoriesCreateAndAddTextBlockFlow() {
        User user = testingService.randomUserWithPassword(PASSWORD);
        loginAs(user, PASSWORD);

        page.navigate(url("/memories"));
        assertThat(page.getByTestId("memories-create-btn")).isVisible();
        page.getByTestId("memories-create-btn").click();

        // Wait until HTMX has executed the inline DateTimePicker initialization script
        assertThat(page.locator("#endDatePicker .picker-popup")).isAttached();

        page.locator("#title").fill("Autumn Weekend");
        page.locator("#description").fill("Smoke test memory description");
        page.locator("#startDate").fill("2025-09-10");
        page.locator("#startTime").fill("09:00:00");
        page.locator("#endDate").fill("2025-09-12");
        page.locator("#endTime").fill("18:00:00");
        page.getByTestId("submit").click();

        assertThat(page).hasURL(Pattern.compile(".*/memories/\\d+.*"));
        assertThat(page.getByTestId("memory-title")).containsText("Autumn Weekend");

        page.getByTestId("memory-add-first-block").click();
        page.getByTestId("block-type-text").click();
        page.locator("#headline").fill("Highlights");
        page.locator("#content").fill("Great hike along the coast");
        page.getByTestId("text-block-save").click();

        assertThat(page.getByTestId("memory-block")).hasCount(1);
        assertThat(page.getByTestId("memory-block").first()).containsText("Great hike along the coast");

        page.reload();
        assertThat(page.getByTestId("memory-block")).hasCount(1);
        assertThat(page.getByTestId("memory-block").first()).containsText("Great hike along the coast");
    }

    @Test
    void statisticsCoverageAndWorkbenchLoadWithoutErrors() {
        User user = testingService.randomUserWithPassword(PASSWORD);
        SignificantPlace home = testingService.newSignificantPlace(user, 53.5511, 9.9937, "Home");
        SignificantPlace park = testingService.newSignificantPlace(user, 53.5550, 10.0010, "City Park");
        ProcessedVisit v1 = testingService.createVisit(user, home,
                Instant.parse("2025-06-15T08:00:00Z"),
                Instant.parse("2025-06-15T09:00:00Z"));
        ProcessedVisit v2 = testingService.createVisit(user, park,
                Instant.parse("2025-06-15T09:30:00Z"),
                Instant.parse("2025-06-15T11:00:00Z"));
        testingService.createTrip(user, v1, v2, TransportMode.WALKING);

        loginAs(user, PASSWORD);

        page.navigate(url("/statistics"));
        assertThat(page.locator("#nav-statistics")).isVisible();

        page.navigate(url("/coverage"));
        assertThat(page.locator("#nav-coverage")).isVisible();

        page.navigate(url("/workbench"));
        assertThat(page.locator("#nav-workbench")).isVisible();
    }
}
