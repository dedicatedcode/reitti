package com.dedicatedcode.reitti.e2e;

import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.security.User;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.ConsoleMessage;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.Tracing;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.ReducedMotion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

public abstract class BrowserTestBase {

    private static final Logger log = LoggerFactory.getLogger(BrowserTestBase.class);

    private static final double DEFAULT_TIMEOUT_MS = "true".equalsIgnoreCase(System.getenv("CI")) ? 25_000 : 10_000;
    private static final String DEFAULT_LOCALE = "en-US";
    private static final String DEFAULT_TIMEZONE = "UTC";
    private static final int VIEWPORT_WIDTH = 1024;
    private static final int VIEWPORT_HEIGHT = 720;

    private static final byte[] TRANSPARENT_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    );

    private static volatile Playwright sharedPlaywright;
    private static volatile Browser sharedBrowser;

    @LocalServerPort
    protected int port;

    @Autowired
    protected TestingService testingService;

    protected BrowserContext context;
    protected Page page;

    private final List<TrackedContext> trackedContexts = new ArrayList<>();
    private final List<String> pageErrors = new CopyOnWriteArrayList<>();
    private final List<String> consoleErrors = new CopyOnWriteArrayList<>();
    private final List<FailedHttpResponse> failedResponses = new CopyOnWriteArrayList<>();
    private final List<Predicate<FailedHttpResponse>> allowedHttpErrors = new CopyOnWriteArrayList<>();
    private boolean ignorePageErrors = false;

    @RegisterExtension
    final AfterTestExecutionCallback diagnosticsExtension = this::finishTestExecution;

    @BeforeEach
    void setUpBrowserContext() {
        PlaywrightAssertions.setDefaultAssertionTimeout(DEFAULT_TIMEOUT_MS);
        trackedContexts.clear();
        pageErrors.clear();
        consoleErrors.clear();
        failedResponses.clear();
        allowedHttpErrors.clear();
        ignorePageErrors = false;

        // Expected 404s for users without custom avatars
        allowedHttpErrors.add(r -> r.status() == 404 && r.url().contains("/api/avatars/"));

        context = createTrackedContext(DEFAULT_LOCALE, DEFAULT_TIMEZONE);
        page = createTrackedPage(context);
    }

    protected String baseUrl() {
        return "http://localhost:" + port;
    }

    protected String url(String path) {
        if (path.startsWith("http://") || path.startsWith("https://")) {
            return path;
        }
        return baseUrl() + (path.startsWith("/") ? path : "/" + path);
    }

    protected Page newPage(String locale, String timezoneId) {
        BrowserContext customContext = createTrackedContext(locale, timezoneId);
        return createTrackedPage(customContext);
    }

    protected Page useContext(String locale, String timezoneId) {
        closeAllContexts(false);
        this.context = createTrackedContext(locale, timezoneId);
        this.page = createTrackedPage(this.context);
        return this.page;
    }

    protected void allowHttpStatus(int status) {
        allowedHttpErrors.add(r -> r.status() == status);
    }

    protected void allowHttpError(int status, String urlSubstring) {
        allowedHttpErrors.add(r -> r.status() == status && r.url().contains(urlSubstring));
    }

    protected void ignorePageErrorsForThisTest() {
        this.ignorePageErrors = true;
    }

    protected void loginViaUi(Page targetPage, String username, String password) {
        targetPage.navigate(url("/login"));
        targetPage.getByTestId("login-username").fill(username);
        targetPage.getByTestId("login-password").fill(password);
        targetPage.getByTestId("login-submit").click();
        targetPage.waitForURL(u -> !u.contains("/login"));
    }

    protected void loginAs(Page targetPage, User user, String rawPassword) {
        loginViaUi(targetPage, user.getUsername(), rawPassword);
    }

    protected void loginAs(User user, String rawPassword) {
        loginViaUi(this.page, user.getUsername(), rawPassword);
    }

    private BrowserContext createTrackedContext(String locale, String timezoneId) {
        Browser.NewContextOptions options = new Browser.NewContextOptions()
                .setLocale(locale)
                .setTimezoneId(timezoneId)
                .setViewportSize(VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
                .setReducedMotion(ReducedMotion.REDUCE);
        BrowserContext ctx = getBrowser().newContext(options);
        ctx.setDefaultTimeout(DEFAULT_TIMEOUT_MS);
        ctx.setDefaultNavigationTimeout(DEFAULT_TIMEOUT_MS);
        installOfflineRouteStubs(ctx);
        ctx.tracing().start(new Tracing.StartOptions()
                .setScreenshots(true)
                .setSnapshots(true)
                .setSources(true));
        trackedContexts.add(new TrackedContext(ctx, new ArrayList<>()));
        return ctx;
    }

    private Page createTrackedPage(BrowserContext ctx) {
        Page p = ctx.newPage();
        p.onPageError(error -> pageErrors.add(error));
        p.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                consoleErrors.add(formatConsoleMessage(msg));
            }
        });
        p.onResponse(response -> recordIfLocalHttpError(response));
        trackedContexts.stream()
                .filter(tc -> tc.context() == ctx)
                .findFirst()
                .ifPresent(tc -> tc.pages().add(p));
        return p;
    }

    private void recordIfLocalHttpError(Response response) {
        String url = response.url();
        int status = response.status();
        if (status >= 400 && isLocalAppUrl(url)) {
            failedResponses.add(new FailedHttpResponse(response.request().method(), url, status));
        }
    }

    private boolean isLocalAppUrl(String requestUrl) {
        return requestUrl.startsWith(baseUrl()) || requestUrl.startsWith("http://127.0.0.1:" + port);
    }

    private void installOfflineRouteStubs(BrowserContext ctx) {
        ctx.route("**/*", route -> {
            String requestUrl = route.request().url();
            if (isLocalAppUrl(requestUrl)
                    || requestUrl.startsWith("data:")
                    || requestUrl.startsWith("blob:")
                    || requestUrl.startsWith("about:")) {
                route.resume();
                return;
            }
            fulfillExternalRequestOffline(route, requestUrl);
        });
    }

    private void fulfillExternalRequestOffline(Route route, String requestUrl) {
        Map<String, String> corsHeaders = Map.of("Access-Control-Allow-Origin", "*");
        String lower = requestUrl.toLowerCase();

        if (lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.contains("tile.openstreetmap.org")
                || lower.contains("arcgisonline.com")
                || lower.contains("mapterhorn.com")
                || lower.contains("/sprite")) {
            if (lower.endsWith(".json")) {
                route.fulfill(new Route.FulfillOptions()
                        .setStatus(200)
                        .setContentType("application/json")
                        .setHeaders(corsHeaders)
                        .setBody("{}"));
            } else {
                route.fulfill(new Route.FulfillOptions()
                        .setStatus(200)
                        .setContentType("image/png")
                        .setHeaders(corsHeaders)
                        .setBodyBytes(TRANSPARENT_PNG));
            }
            return;
        }

        if (lower.contains("tiles.dedicatedcode.com/planet")) {
            route.fulfill(new Route.FulfillOptions()
                    .setStatus(200)
                    .setContentType("application/json")
                    .setHeaders(corsHeaders)
                    .setBody("{\"tilejson\":\"3.0.0\",\"tiles\":[\"https://offline.tiles.local/{z}/{x}/{y}.pbf\"],\"minzoom\":0,\"maxzoom\":14}"));
            return;
        }

        if (lower.endsWith(".js") || lower.endsWith(".mjs")) {
            route.fulfill(new Route.FulfillOptions()
                    .setStatus(200)
                    .setContentType("application/javascript")
                    .setHeaders(corsHeaders)
                    .setBody(""));
            return;
        }

        if (lower.endsWith(".json")) {
            route.fulfill(new Route.FulfillOptions()
                    .setStatus(200)
                    .setContentType("application/json")
                    .setHeaders(corsHeaders)
                    .setBody("{}"));
            return;
        }

        route.fulfill(new Route.FulfillOptions()
                .setStatus(204)
                .setHeaders(corsHeaders));
    }

    private void finishTestExecution(ExtensionContext extensionContext) throws Exception {
        Throwable testFailure = extensionContext.getExecutionException().orElse(null);
        AssertionError browserError = null;

        if (testFailure == null) {
            browserError = checkForUnexpectedBrowserErrors();
        }

        boolean failed = testFailure != null || browserError != null;
        if (failed) {
            saveFailureArtifactsAndLogDiagnostics(extensionContext);
        }

        closeAllContexts(failed);

        if (browserError != null) {
            throw browserError;
        }
    }

    private AssertionError checkForUnexpectedBrowserErrors() {
        List<FailedHttpResponse> unexpectedHttp = unexpectedFailedResponses();
        boolean hasPageErrors = !ignorePageErrors && !pageErrors.isEmpty();
        if (!hasPageErrors && unexpectedHttp.isEmpty()) {
            return null;
        }

        StringBuilder msg = new StringBuilder("Browser reported unexpected errors during E2E test:");
        if (hasPageErrors) {
            msg.append("\n  Uncaught JS pageerror(s):");
            pageErrors.forEach(e -> msg.append("\n    - ").append(e));
        }
        if (!unexpectedHttp.isEmpty()) {
            msg.append("\n  Unexpected HTTP error response(s):");
            unexpectedHttp.forEach(r -> msg.append("\n    - ").append(r.method()).append(" ")
                    .append(r.url()).append(" -> ").append(r.status()));
        }
        return new AssertionError(msg.toString());
    }

    private List<FailedHttpResponse> unexpectedFailedResponses() {
        return failedResponses.stream()
                .filter(r -> allowedHttpErrors.stream().noneMatch(p -> p.test(r)))
                .toList();
    }

    private void saveFailureArtifactsAndLogDiagnostics(ExtensionContext extensionContext) {
        String testId = sanitizeFileName(
                extensionContext.getRequiredTestClass().getSimpleName() + "-" +
                        extensionContext.getRequiredTestMethod().getName()
        );
        Path traceDir = Path.of(System.getProperty("e2e.traceDir", "target/playwright-traces"));
        try {
            Files.createDirectories(traceDir);
        } catch (IOException e) {
            log.warn("Could not create Playwright trace directory {}", traceDir, e);
        }

        StringBuilder summary = new StringBuilder();
        summary.append("\n==================== E2E FAILURE DIAGNOSTICS: ").append(testId).append(" ====================\n");

        for (int i = 0; i < trackedContexts.size(); i++) {
            TrackedContext tc = trackedContexts.get(i);
            String suffix = trackedContexts.size() == 1 ? "" : "-ctx" + (i + 1);
            for (int pIdx = 0; pIdx < tc.pages().size(); pIdx++) {
                Page p = tc.pages().get(pIdx);
                if (p.isClosed()) {
                    continue;
                }
                String pageSuffix = suffix + (tc.pages().size() == 1 ? "" : "-page" + (pIdx + 1));
                try {
                    summary.append("Page").append(pageSuffix).append(" URL:   ").append(p.url()).append("\n");
                    summary.append("Page").append(pageSuffix).append(" Title: ").append(p.title()).append("\n");
                    if (!"about:blank".equals(p.url())) {
                        Path screenshotPath = traceDir.resolve(testId + pageSuffix + ".png");
                        p.screenshot(new Page.ScreenshotOptions().setPath(screenshotPath).setFullPage(true));
                        summary.append("Screenshot: ").append(screenshotPath.toAbsolutePath()).append("\n");
                    }
                } catch (Exception e) {
                    summary.append("Could not capture screenshot: ").append(e.getMessage()).append("\n");
                }
            }
            try {
                Path tracePath = traceDir.resolve(testId + suffix + ".zip");
                tc.context().tracing().stop(new Tracing.StopOptions().setPath(tracePath));
                summary.append("Trace:      ").append(tracePath.toAbsolutePath()).append("\n");
                summary.append("Open trace: mvn exec:java -Dexec.classpathScope=test -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args=\"show-trace ")
                        .append(tracePath).append("\"\n");
            } catch (Exception e) {
                summary.append("Could not save trace: ").append(e.getMessage()).append("\n");
            }
        }

        if (!pageErrors.isEmpty()) {
            summary.append("Uncaught JS pageerror(s):\n");
            pageErrors.forEach(err -> summary.append("  - ").append(err).append("\n"));
        }
        if (!consoleErrors.isEmpty()) {
            summary.append("Browser console.error(s):\n");
            consoleErrors.forEach(err -> summary.append("  - ").append(err).append("\n"));
        }
        List<FailedHttpResponse> unexpectedHttp = unexpectedFailedResponses();
        if (!unexpectedHttp.isEmpty()) {
            summary.append("Unexpected HTTP error response(s):\n");
            unexpectedHttp.forEach(r -> summary.append("  - ").append(r.method()).append(" ")
                    .append(r.url()).append(" -> ").append(r.status()).append("\n"));
        }
        summary.append("====================================================================================\n");
        log.error("{}", summary);
    }

    private void closeAllContexts(boolean tracesAlreadyStopped) {
        for (TrackedContext tc : trackedContexts) {
            try {
                if (!tracesAlreadyStopped) {
                    tc.context().tracing().stop();
                }
            } catch (Exception ignored) {
            }
            try {
                tc.context().close();
            } catch (Exception ignored) {
            }
        }
        trackedContexts.clear();
    }

    private static synchronized Browser getBrowser() {
        if (sharedBrowser == null || !sharedBrowser.isConnected()) {
            sharedPlaywright = Playwright.create(new Playwright.CreateOptions()
                    .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
            boolean headed = Boolean.parseBoolean(System.getProperty("e2e.headed", "false"))
                    || "1".equals(System.getenv("PWDEBUG"));
            double slowMo = Double.parseDouble(System.getProperty("e2e.slowMo", "0"));

            BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions()
                    .setHeadless(!headed)
                    .setSlowMo(slowMo)
                    .setArgs(List.of(
                            "--use-gl=angle",
                            "--use-angle=swiftshader",
                            "--enable-unsafe-swiftshader",
                            "--disable-dev-shm-usage"
                    ));
            try {
                sharedBrowser = sharedPlaywright.chromium().launch(launchOptions);
            } catch (RuntimeException e) {
                throw new IllegalStateException(
                        "Failed to launch Playwright Chromium. Install it once with: " +
                                "mvn exec:java -Dexec.classpathScope=test -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args=\"install chromium\"",
                        e
                );
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    if (sharedBrowser != null) {
                        sharedBrowser.close();
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (sharedPlaywright != null) {
                        sharedPlaywright.close();
                    }
                } catch (Exception ignored) {
                }
            }));
        }
        return sharedBrowser;
    }

    private static String formatConsoleMessage(ConsoleMessage msg) {
        String location = msg.location();
        return location != null && !location.isBlank()
                ? msg.text() + " (" + location + ")"
                : msg.text();
    }

    private static String sanitizeFileName(String raw) {
        return raw.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    protected record FailedHttpResponse(String method, String url, int status) {
    }

    private record TrackedContext(BrowserContext context, List<Page> pages) {
    }
}
