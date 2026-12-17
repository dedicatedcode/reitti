package com.dedicatedcode.reitti.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SupportersServiceTest {

    private static final String REMOTE_URL = "https://static.reitti.dev/supporters.json";
    private static final String ETAG = "\"abc123\"";

    private static final String REMOTE_JSON = """
            {
              "supporters": [
                {
                  "name": "Remote Fan",
                  "initials": "RF",
                  "since": "January 2026",
                  "tier": "waypoint",
                  "location": [13.4, 52.5],
                  "city": "Berlin",
                  "country": "Germany",
                  "links": [{"label": "GitHub", "url": "https://github.com/remote-fan"}],
                  "unknownField": "ignored"
                }
              ],
              "contributors": []
            }
            """;

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private SupportersService service;

    @BeforeEach
    void setUp() {
        this.restTemplate = new RestTemplate();
        this.server = MockRestServiceServer.bindTo(restTemplate).build();
    }

    private SupportersService createService(boolean remoteEnabled, long cacheTtlHours) {
        return new SupportersService(remoteEnabled, REMOTE_URL, cacheTtlHours, restTemplate, new ObjectMapper());
    }

    @Test
    void load_WhenRemoteSucceeds_ShouldReturnRemoteDataAndCacheIt() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(REMOTE_JSON, MediaType.APPLICATION_JSON).header(HttpHeaders.ETAG, ETAG));

        service = createService(true, 24);
        SupportersService.SupportersData first = service.load();
        SupportersService.SupportersData second = service.load();

        assertThat(first.supporters()).singleElement().satisfies(supporter -> {
            assertThat(supporter.name()).isEqualTo("Remote Fan");
            assertThat(supporter.city()).isEqualTo("Berlin");
            assertThat(supporter.location()).containsExactly(13.4, 52.5);
            assertThat(supporter.links()).singleElement().satisfies(link -> {
                assertThat(link.label()).isEqualTo("GitHub");
                assertThat(link.url()).isEqualTo("https://github.com/remote-fan");
            });
        });
        assertThat(first).isEqualTo(second);
        server.verify();
    }

    @Test
    void load_WhenRemoteNotModified_ShouldReturnCachedData() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(REMOTE_JSON, MediaType.APPLICATION_JSON).header(HttpHeaders.ETAG, ETAG));
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.IF_NONE_MATCH, containsString(ETAG)))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_MODIFIED)
                        .header(HttpHeaders.ETAG, ETAG));

        service = createService(true, 0);
        SupportersService.SupportersData first = service.load();
        SupportersService.SupportersData second = service.load();

        assertThat(second).isEqualTo(first);
        server.verify();
    }

    @Test
    void load_WhenRemoteFails_ShouldFallBackToBundledCopy() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        service = createService(true, 0);
        SupportersService.SupportersData data = service.load();

        assertThat(data.supporters()).singleElement().satisfies(supporter ->
                assertThat(supporter.name()).isEqualTo("Randy van den Berg"));
        assertThat(data.contributors()).isNotEmpty();
        server.verify();
    }

    @Test
    void load_WhenRemoteReturnsInvalidJson_ShouldFallBackToBundledCopy() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("this is not json", MediaType.APPLICATION_JSON));

        service = createService(true, 0);
        SupportersService.SupportersData data = service.load();

        assertThat(data.supporters()).hasSize(1);
        server.verify();
    }

    @Test
    void load_WhenRemoteDisabled_ShouldUseBundledCopyWithoutRequest() {
        service = createService(false, 0);
        SupportersService.SupportersData data = service.load();

        assertThat(data.supporters()).hasSize(1);
        server.verify();
    }

    @Test
    void load_ShouldDropLinksAndAvatarsWithUnsafeSchemes() {
        String unsafe = """
                {
                  "supporters": [
                    {
                      "name": "Suspicious",
                      "avatarUrl": "javascript:alert(1)",
                      "links": [
                        {"label": "evil", "url": "javascript:alert(1)"},
                        {"label": "ok", "url": "https://example.com"},
                        {"label": "fragment", "url": "@handle@example.com"}
                      ]
                    }
                  ],
                  "contributors": []
                }
                """;
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(unsafe, MediaType.APPLICATION_JSON));

        service = createService(true, 24);
        SupportersService.SupportersData data = service.load();

        assertThat(data.supporters()).singleElement().satisfies(supporter -> {
            assertThat(supporter.avatarUrl()).isNull();
            assertThat(supporter.links()).singleElement().satisfies(link -> {
                assertThat(link.label()).isEqualTo("ok");
                assertThat(link.url()).isEqualTo("https://example.com");
            });
        });
        server.verify();
    }
}
