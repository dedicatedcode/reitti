package com.dedicatedcode.reitti.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MapEnhancementServiceTest {

    private static final String REMOTE_URL = "https://static.reitti.dev/map-enhancements.json";
    private static final String ETAG = "\"catalog123\"";

    private static final String REMOTE_JSON = """
            {
              "version": 1,
              "datasets": [
                {
                  "id": "nl-pdok-luchtfoto",
                  "kind": "imagery",
                  "protocol": "xyz",
                  "url": "https://service.pdok.nl/hwh/luchtfotorgb/wmts/v1_0/Actueel_orthoHR/EPSG:3857/{z}/{x}/{y}.jpeg",
                  "bbox": [3.31, 50.75, 7.23, 53.56],
                  "minZoom": 13,
                  "maxZoom": 19,
                  "priority": 80,
                  "attribution": "© PDOK",
                  "unknownField": "ignored"
                }
              ]
            }
            """;

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private MapEnhancementService service;

    @BeforeEach
    void setUp() {
        this.restTemplate = new RestTemplate();
        this.server = MockRestServiceServer.bindTo(restTemplate).build();
    }

    private MapEnhancementService createService(boolean enabled, boolean remoteEnabled, long cacheTtlHours) {
        return new MapEnhancementService(enabled, remoteEnabled, REMOTE_URL, cacheTtlHours, restTemplate, new ObjectMapper());
    }

    @Test
    void load_WhenRemoteSucceeds_ShouldReturnRemoteDataAndCacheIt() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(REMOTE_JSON, MediaType.APPLICATION_JSON).header(HttpHeaders.ETAG, ETAG));

        service = createService(true, true, 24);
        MapEnhancementService.MapEnhancementCatalog first = service.load();
        MapEnhancementService.MapEnhancementCatalog second = service.load();

        assertThat(first.datasets()).singleElement().satisfies(dataset -> {
            assertThat(dataset.id()).isEqualTo("nl-pdok-luchtfoto");
            assertThat(dataset.kind()).isEqualTo("imagery");
            assertThat(dataset.bbox()).containsExactly(3.31, 50.75, 7.23, 53.56);
            assertThat(dataset.effectiveMinZoom()).isEqualTo(13);
            assertThat(dataset.effectiveMaxZoom()).isEqualTo(19);
        });
        assertThat(first.etag()).isEqualTo(ETAG);
        assertThat(first).isEqualTo(second);
        assertThat(service.findById("nl-pdok-luchtfoto")).isPresent();
        assertThat(service.findById("unknown")).isEmpty();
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
                .andRespond(withStatus(HttpStatus.NOT_MODIFIED).header(HttpHeaders.ETAG, ETAG));

        service = createService(true, true, 0);
        MapEnhancementService.MapEnhancementCatalog first = service.load();
        MapEnhancementService.MapEnhancementCatalog second = service.load();

        assertThat(second).isEqualTo(first);
        server.verify();
    }

    @Test
    void load_WhenRemoteFails_ShouldFallBackToBundledCopy() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        service = createService(true, true, 0);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(data.datasets()).isNotEmpty();
        assertThat(data.datasets()).allSatisfy(d -> assertThat(d.id()).isNotBlank());
        server.verify();
    }

    @Test
    void load_WhenRemoteInvalid_ShouldFallBackToBundledCopy() {
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

        service = createService(true, true, 0);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(data.datasets()).isNotEmpty();
        server.verify();
    }

    @Test
    void load_WhenFeatureDisabled_ShouldReturnEmptyWithoutNetwork() {
        service = createService(false, true, 0);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(service.isEnabled()).isFalse();
        assertThat(data.datasets()).isEmpty();
        assertThat(service.findById("nl-pdok-luchtfoto")).isEmpty();
        server.verify();
    }

    @Test
    void load_WhenRemoteDisabled_ShouldUseBundledCopyWithoutRequest() {
        service = createService(true, false, 0);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(data.datasets()).isNotEmpty();
        server.verify();
    }

    @Test
    void load_ShouldDefaultAndValidate3dAppearance() {
        String mixed = """
                {
                  "datasets": [
                    {
                      "id": "textured-model",
                      "kind": "buildings_3d",
                      "protocol": "3d-tiles",
                      "url": "https://example.com/textured/tileset.json",
                      "bbox": [0, 0, 1, 1],
                      "appearance": "textured"
                    },
                    {
                      "id": "untextured-model",
                      "kind": "buildings_3d",
                      "protocol": "3d-tiles",
                      "url": "https://example.com/untextured/tileset.json",
                      "bbox": [0, 0, 1, 1],
                      "appearance": "untextured"
                    },
                    {
                      "id": "default-model",
                      "kind": "buildings_3d",
                      "protocol": "3d-tiles",
                      "url": "https://example.com/default/tileset.json",
                      "bbox": [0, 0, 1, 1]
                    },
                    {
                      "id": "invalid-model",
                      "kind": "buildings_3d",
                      "protocol": "3d-tiles",
                      "url": "https://example.com/invalid/tileset.json",
                      "bbox": [0, 0, 1, 1],
                      "appearance": "skinned"
                    }
                  ]
                }
                """;
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(mixed, MediaType.APPLICATION_JSON));

        service = createService(true, true, 24);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(data.datasets())
                .extracting(MapEnhancementService.MapEnhancementDataset::id,
                        MapEnhancementService.MapEnhancementDataset::appearance)
                .containsExactly(
                        tuple("textured-model", "textured"),
                        tuple("untextured-model", "untextured"),
                        tuple("default-model", "untextured")
                );
        server.verify();
    }

    @Test
    void load_ShouldDropDatasetsWithUnsafeOrMalformedFields() {
        String mixed = """
                {
                  "datasets": [
                    { "id": "bad-scheme", "kind": "imagery", "protocol": "xyz", "url": "javascript:alert(1)", "bbox": [0,0,1,1] },
                    { "id": "Bad ID!", "kind": "imagery", "protocol": "xyz", "url": "https://example.com/{z}/{x}/{y}.png", "bbox": [0,0,1,1] },
                    { "id": "good", "kind": "imagery", "protocol": "xyz", "url": "https://example.com/{z}/{x}/{y}.png", "bbox": [0,0,1,1], "minZoom": 10, "maxZoom": 5 }
                  ]
                }
                """;
        server.expect(requestTo(REMOTE_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(mixed, MediaType.APPLICATION_JSON));

        service = createService(true, true, 24);
        MapEnhancementService.MapEnhancementCatalog data = service.load();

        assertThat(data.datasets()).isEmpty();
        server.verify();
    }
}