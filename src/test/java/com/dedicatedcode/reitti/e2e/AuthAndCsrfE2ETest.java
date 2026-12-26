package com.dedicatedcode.reitti.e2e;

import com.dedicatedcode.reitti.model.security.User;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

@E2ETest
class AuthAndCsrfE2ETest extends BrowserTestBase {

    private static final String PASSWORD = "test-password-123";

    @Test
    void loginLogoutAndCsrfProtectedHtmxMutationWorkEndToEnd() {
        User user = testingService.randomUserWithPassword(PASSWORD);

        loginViaUi(page, user.getUsername(), PASSWORD);
        assertThat(page.locator("#new-map")).isVisible();

        page.navigate(url("/settings/visit-sensitivity"));
        page.getByTestId("visit-sensitivity-edit").first().click();
        assertThat(page.locator("#configuration-form")).isVisible();

        page.getByTestId("visit-sensitivity-mode-advanced").click();
        assertThat(page.locator("#configuration-form .advanced-mode")).isVisible();

        // CSRF-protected HTMX POST save + dismiss
        page.getByTestId("visit-sensitivity-save").click();
        assertThat(page.getByTestId("visit-sensitivity-recalc-alert")).isVisible();

        page.getByTestId("visit-sensitivity-dismiss-recalc").click();
        assertThat(page.getByTestId("visit-sensitivity-recalc-alert")).hasCount(0);

        page.getByTestId("nav-logout").click();
        assertThat(page).hasURL(Pattern.compile(".*/login.*"));

        page.navigate(url("/"));
        assertThat(page).hasURL(Pattern.compile(".*/login.*"));
    }

    @Test
    void invalidLoginShowsErrorMessage() {
        User user = testingService.randomUserWithPassword(PASSWORD);

        page.navigate(url("/login"));
        page.getByTestId("login-username").fill(user.getUsername());
        page.getByTestId("login-password").fill("wrong-password");
        page.getByTestId("login-submit").click();

        assertThat(page).hasURL(Pattern.compile(".*/login\\?error.*"));
        assertThat(page.getByTestId("login-error")).isVisible();
    }
}
