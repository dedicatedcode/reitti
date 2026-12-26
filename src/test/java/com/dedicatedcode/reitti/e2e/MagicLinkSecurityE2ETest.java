package com.dedicatedcode.reitti.e2e;

import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.memory.BlockType;
import com.dedicatedcode.reitti.model.memory.HeaderType;
import com.dedicatedcode.reitti.model.memory.Memory;
import com.dedicatedcode.reitti.model.memory.MemoryBlock;
import com.dedicatedcode.reitti.model.memory.MemoryBlockText;
import com.dedicatedcode.reitti.model.security.MagicLinkAccessLevel;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.MemoryBlockJdbcService;
import com.dedicatedcode.reitti.repository.MemoryBlockTextJdbcService;
import com.dedicatedcode.reitti.repository.MemoryJdbcService;
import com.dedicatedcode.reitti.service.MagicLinkTokenService;
import com.microsoft.playwright.Response;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

@E2ETest
class MagicLinkSecurityE2ETest extends BrowserTestBase {

    @Autowired
    private MagicLinkTokenService magicLinkTokenService;
    @Autowired
    private MemoryJdbcService memoryJdbcService;
    @Autowired
    private MemoryBlockJdbcService memoryBlockJdbcService;
    @Autowired
    private MemoryBlockTextJdbcService memoryBlockTextJdbcService;

    @Test
    void onlyLiveMagicLinkLoadsMapCleanlyAndHidesOwnerNavigation() {
        User owner = testingService.randomUser();
        String token = magicLinkTokenService.createMapShareToken(
                owner,
                "live-share",
                MagicLinkAccessLevel.ONLY_LIVE,
                Instant.now().plus(1, ChronoUnit.DAYS)
        );

        page.navigate(url("/access?mt=" + token));

        assertThat(page.locator("#new-map")).isVisible();
        assertThat(page.locator("#nav-settings")).hasCount(0);
        assertThat(page.locator("#nav-memories")).hasCount(0);
        assertThat(page.locator("#nav-workbench")).hasCount(0);

        allowHttpError(403, "/settings");
        Response forbidden = page.navigate(url("/settings"));
        assertThat(forbidden.status()).isEqualTo(403);
    }

    @Test
    void memoryViewOnlyMagicLinkShowsMemoryWithoutEditControls() {
        User owner = testingService.randomUser();
        Instant start = Instant.parse("2025-06-10T00:00:00Z");
        Instant end = Instant.parse("2025-06-12T23:59:59Z");
        Memory memory = memoryJdbcService.create(owner, new Memory("Summer Trip", "Read only memory", start, end, HeaderType.MAP, null));
        MemoryBlock block = memoryBlockJdbcService.create(owner, new MemoryBlock(memory.getId(), BlockType.TEXT, 0));
        memoryBlockTextJdbcService.create(owner, new MemoryBlockText(block.getId(), "Day One", "Arrived safely"));

        String token = magicLinkTokenService.createMemoryShareToken(owner, memory.getId(), MagicLinkAccessLevel.MEMORY_VIEW_ONLY, 1);

        page.navigate(url("/memories/" + memory.getId() + "?mt=" + token));

        assertThat(page.getByTestId("memory-title")).containsText("Summer Trip");
        assertThat(page.getByTestId("memory-block")).hasCount(1);
        assertThat(page.getByTestId("memory-block").first()).containsText("Arrived safely");
        assertThat(page.getByTestId("memory-edit-btn")).hasCount(0);
        assertThat(page.getByTestId("memory-add-first-block")).hasCount(0);
        assertThat(page.getByTestId("memory-add-block-after")).hasCount(0);

        allowHttpError(403, "/settings");
        Response settingsResponse = page.navigate(url("/settings"));
        assertThat(settingsResponse.status()).isEqualTo(403);
    }

    @Test
    void memoryEditMagicLinkCanEditMemoryWithoutExposingUnrelatedVisits() {
        User owner = testingService.randomUser();
        Instant memoryStart = Instant.parse("2025-06-10T00:00:00Z");
        Instant memoryEnd = Instant.parse("2025-06-12T23:59:59Z");

        SignificantPlace inRangePlace = testingService.newSignificantPlace(owner, 53.5511, 9.9937, "Memory Harbor Cafe");
        testingService.createVisit(owner, inRangePlace,
                Instant.parse("2025-06-11T09:00:00Z"),
                Instant.parse("2025-06-11T11:00:00Z"));

        SignificantPlace outsidePlace = testingService.newSignificantPlace(owner, 52.5200, 13.4050, "Secret Outside Visit");
        testingService.createVisit(owner, outsidePlace,
                Instant.parse("2025-06-20T09:00:00Z"),
                Instant.parse("2025-06-20T11:00:00Z"));

        Memory memory = memoryJdbcService.create(owner, new Memory("Editable Trip", "Shared with editor", memoryStart, memoryEnd, HeaderType.MAP, null));
        String token = magicLinkTokenService.createMemoryShareToken(owner, memory.getId(), MagicLinkAccessLevel.MEMORY_EDIT_ACCESS, 1);

        page.navigate(url("/memories/" + memory.getId() + "?mt=" + token));
        assertThat(page.getByTestId("memory-title")).containsText("Editable Trip");
        assertThat(page.getByTestId("memory-edit-btn")).isVisible();

        // Legitimate edit via CSRF-protected HTMX works
        page.getByTestId("memory-add-first-block").click();
        page.getByTestId("block-type-text").click();
        page.locator("#headline").fill("Editor Note");
        page.locator("#content").fill("Added via edit magic link");
        page.getByTestId("text-block-save").click();

        assertThat(page.getByTestId("memory-block")).hasCount(1);
        assertThat(page.getByTestId("memory-block").first()).containsText("Added via edit magic link");

        // Visit picker must only show visits inside the memory range, never unrelated visits
        page.getByTestId("memory-block").first().hover();
        page.getByTestId("memory-add-block-after").first().click();
        page.getByTestId("block-type-visit").click();
        assertThat(page.getByTestId("visit-block-row")).hasCount(1);
        assertThat(page.getByTestId("visit-block-row").first()).containsText("Memory Harbor Cafe");
        assertThat(page.locator("body")).not().containsText("Secret Outside Visit");

        // Cannot escape to owner settings or main timeline
        allowHttpError(403, "/settings");
        Response settingsResponse = page.navigate(url("/settings"));
        assertThat(settingsResponse.status()).isEqualTo(403);
    }
}
