package com.dedicatedcode.reitti.controller.api;

import com.dedicatedcode.reitti.model.map.MapStyleDataSource;
import com.dedicatedcode.reitti.model.map.UserMapStyle;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.UserMapStyleJdbcService;
import com.dedicatedcode.reitti.service.ContextPathHolder;
import com.dedicatedcode.reitti.service.MapEnhancementService;
import com.dedicatedcode.reitti.service.MapLibreMapStylesService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TileProxyControllerTest {

    @Mock
    private MapLibreMapStylesService mapLibreMapStylesService;
    @Mock
    private UserMapStyleJdbcService userMapStyleJdbcService;
    @Mock
    private ContextPathHolder contextPathHolder;
    @Mock
    private MapEnhancementService mapEnhancementService;

    private ObjectMapper objectMapper;
    private TileProxyController controller;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        objectMapper = new ObjectMapper();

        controller = new TileProxyController(
                "",                        // tileCacheUrl (empty => caching disabled)
                null,
                null,
                "",                        // panoramaxBaseUrl
                objectMapper,
                userMapStyleJdbcService,
                mapLibreMapStylesService,
                mapEnhancementService
        );
    }

    @Test
    void testGetStyleSourceTileJsonWithTileUrlTemplate() throws Exception {
        // Arrange
        User user = mock(User.class);
        Long styleId = 1L;
        String sourceId = "dedicatedcode";

        // Simulate a style that has proxyTiles = true
        MapStyleDataSource dataSource = mock(MapStyleDataSource.class);
        when(dataSource.proxyTiles()).thenReturn(true);

        UserMapStyle style = mock(UserMapStyle.class);
        when(style.dataSource()).thenReturn(dataSource);

        when(userMapStyleJdbcService.findById(eq(user), eq(styleId)))
                .thenReturn(Optional.of(style));

        // getOriginalTileUrl returns a tile URL template (not TileJSON)
        String tileUrlTemplate = "https://tiles.dedicatedcode.com/planet/20260422_001001_pt/{z}/{x}/{y}.pbf";
        when(mapLibreMapStylesService.getOriginalTileUrl(styleId, sourceId, user))
                .thenReturn(tileUrlTemplate);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setScheme("http");
        request.setServerName("localhost");
        request.setServerPort(8080);
        // Optionally set context path if needed
        request.setContextPath("");
        when(contextPathHolder.getContextPath()).thenReturn("");

        // Act
        ResponseEntity<JsonNode> response = controller.getStyleSourceTileJson(user, styleId, sourceId, request);

        // Assert
        assertEquals(200, response.getStatusCode().value());
        JsonNode body = response.getBody();
        assertNotNull(body);

        // The response should be a TileJSON with a "tiles" array
        assertTrue(body.has("tiles"), "Response should contain a 'tiles' array");
        ArrayNode tiles = (ArrayNode) body.get("tiles");
        assertFalse(tiles.isEmpty(), "Tiles array should not be empty");

        String proxiedUrl = tiles.get(0).asString();
        // Verify the proxied URL structure
        assertTrue(proxiedUrl.startsWith("http://localhost:8080/api/v1/tiles/styles/1/dedicatedcode/"),
                   "Proxied URL should start with the correct path");
        assertTrue(proxiedUrl.endsWith(".pbf"),
                   "Proxied URL should end with .pbf extension");
        // Ensure placeholders are present
        assertTrue(proxiedUrl.contains("{z}"));
        assertTrue(proxiedUrl.contains("{x}"));
        assertTrue(proxiedUrl.contains("{y}"));
    }

    @Test
    void testGetEnhancementCatalogRewritesProxiedUrls() {
        MapEnhancementService.MapEnhancementDataset imagery = new MapEnhancementService.MapEnhancementDataset(
                "nl-pdok-luchtfoto",
                "imagery",
                "xyz",
                "https://service.pdok.nl/{z}/{x}/{y}.jpeg",
                List.of(3.31, 50.75, 7.23, 53.56),
                null,
                13,
                19,
                256,
                "jpeg",
                80,
                true,
                "© PDOK",
                true,
                null,
                null,
                null,
                null);
        MapEnhancementService.MapEnhancementDataset buildings = new MapEnhancementService.MapEnhancementDataset(
                "ch-swisstopo-buildings-3d",
                "buildings_3d",
                "3d-tiles",
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/tileset.json",
                List.of(5.95, 45.81, 10.49, 47.81),
                null,
                14,
                22,
                null,
                null,
                100,
                null,
                "© swisstopo",
                true,
                "buildings",
                "untextured",
                List.of("map", "satellite"),
                new MapEnhancementService.Vertical("ellipsoidal", -48.2, false));
        MapEnhancementService.MapEnhancementCatalog catalog =
                new MapEnhancementService.MapEnhancementCatalog(List.of(imagery, buildings), "\"etag-1\"");
        when(mapEnhancementService.isEnabled()).thenReturn(true);
        when(mapEnhancementService.load()).thenReturn(catalog);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setScheme("http");
        request.setServerName("localhost");
        request.setServerPort(8080);
        request.setContextPath("");

        ResponseEntity<JsonNode> response = controller.getEnhancementCatalog(request);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("\"etag-1\"", response.getHeaders().getETag());
        JsonNode body = response.getBody();
        assertNotNull(body);
        assertTrue(body.get("enabled").asBoolean());
        assertEquals(2, body.get("datasets").size());

        JsonNode first = body.get("datasets").get(0);
        assertTrue(first.get("proxied").asBoolean());
        assertEquals(
                "http://localhost:8080/api/v1/tiles/enhancements/nl-pdok-luchtfoto/{z}/{x}/{y}.jpeg",
                first.get("url").asString());

        JsonNode second = body.get("datasets").get(1);
        assertTrue(second.get("proxied").asBoolean());
        assertEquals("untextured", second.get("appearance").asString());
        assertEquals(
                "http://localhost:8080/api/v1/tiles/enhancements/ch-swisstopo-buildings-3d/3dtiles/tileset.json",
                second.get("url").asString());
    }

    @Test
    void testGetEnhancementCatalog_WhenDisabled_ShouldReturnDisabledEmptyCatalog() {
        when(mapEnhancementService.isEnabled()).thenReturn(false);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setScheme("http");
        request.setServerName("localhost");
        request.setServerPort(8080);
        request.setContextPath("");

        ResponseEntity<JsonNode> response = controller.getEnhancementCatalog(request);
        assertEquals(200, response.getStatusCode().value());
        JsonNode body = response.getBody();
        assertNotNull(body);
        assertFalse(body.get("enabled").asBoolean());
        assertTrue(body.get("datasets").isEmpty());
    }

    @Test
    void testResolveImageryUpstream_Wms3857AndTms() {
        MapEnhancementService.MapEnhancementDataset wms = new MapEnhancementService.MapEnhancementDataset(
                "de-berlin-truedop", "imagery", "wms-3857",
                "https://gdi.berlin.de/wms?BBOX={bbox-epsg-3857}",
                List.of(13.08, 52.33, 13.76, 52.68), null, 13, 20, 256, "jpeg", 90, true, "© Berlin", true,
                null, null, null, null);
        // Tile (0, 0, 0) spans the entire EPSG:3857 world [-20037508.3428, -20037508.3428, 20037508.3428, 20037508.3428]
        String world = controller.resolveImageryUpstream(wms, 0, 0, 0);
        assertEquals("https://gdi.berlin.de/wms?BBOX=-20037508.3428,-20037508.3428,20037508.3428,20037508.3428", world);
        // Tile (1, 1, 0) is the top-right (NE) quadrant [0, 0, 20037508.3428, 20037508.3428]
        String ne = controller.resolveImageryUpstream(wms, 1, 1, 0);
        assertEquals("https://gdi.berlin.de/wms?BBOX=0.0000,0.0000,20037508.3428,20037508.3428", ne);

        MapEnhancementService.MapEnhancementDataset tms = new MapEnhancementService.MapEnhancementDataset(
                "tms-test", "imagery", "tms",
                "https://example.com/{z}/{x}/{y}.png",
                List.of(-180.0, -85.0, 180.0, 85.0), null, 0, 18, 256, "png", 50, false, null, true,
                null, null, null, null);
        assertEquals("https://example.com/2/1/3.png", controller.resolveImageryUpstream(tms, 2, 1, 0));
    }

    @Test
    void testResolve3dTilesUpstream_HandlesLeadingSlashAndRejectsTraversal() {
        MapEnhancementService.MapEnhancementDataset ds = new MapEnhancementService.MapEnhancementDataset(
                "ch-swisstopo-buildings-3d", "buildings_3d", "3d-tiles",
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/tileset.json",
                List.of(5.95, 45.81, 10.49, 47.81), null, 14, 22, null, null, 100, null, "© swisstopo", true,
                "buildings", "untextured", List.of("map", "satellite"), null);

        // Spring MVC {*path} always passes a leading slash
        assertEquals(
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/tileset.json",
                controller.resolve3dTilesUpstream(ds, "/tileset.json"));
        assertEquals(
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/20261116/sb2_0/tileset.json",
                controller.resolve3dTilesUpstream(ds, "/20261116/sb2_0/tileset.json"));
        assertEquals(
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/20261116/sb2_0/model.glb",
                controller.resolve3dTilesUpstream(ds, "/20261116/sb2_0/model.glb"));
        assertEquals(
                "https://3d.geo.admin.ch/ch.swisstopo.swissbuildings3d.3d/v1/textures/atlas.jpg",
                controller.resolve3dTilesUpstream(ds, "/textures/atlas.jpg"));

        // Security checks: traversal, double-slash scheme-relative, absolute URL
        assertNull(controller.resolve3dTilesUpstream(ds, "/../secret.json"));
        assertNull(controller.resolve3dTilesUpstream(ds, "//evil.example/tileset.json"));
        assertNull(controller.resolve3dTilesUpstream(ds, "/https://evil.example/tileset.json"));
    }

    @Test
    void testGetEnhancementTile_WhenUnknownDataset_ShouldReturn404() {
        when(mapEnhancementService.findById("does-not-exist")).thenReturn(Optional.empty());

        ResponseEntity<byte[]> response = controller.getEnhancementTile("does-not-exist", 16, 35000, 21500, "jpeg");
        assertEquals(404, response.getStatusCode().value());
    }

    @Test
    void testIsInsideCoverage_ExcludesLeverkusenFromNetherlandsPolygon() throws Exception {
        JsonNode nlCoverage = objectMapper.readTree("""
                {
                  "type": "Polygon",
                  "coordinates": [[
                    [3.36, 51.37], [4.72, 52.96], [6.45, 53.48], [7.20, 53.15],
                    [6.70, 52.50], [7.06, 52.38], [6.28, 51.84], [6.15, 51.50],
                    [6.06, 51.18], [5.98, 50.76], [5.68, 50.76], [5.52, 51.25],
                    [4.42, 51.45], [3.38, 51.25], [3.36, 51.37]
                  ]]
                }
                """);
        MapEnhancementService.MapEnhancementDataset nl = new MapEnhancementService.MapEnhancementDataset(
                "nl-pdok-luchtfoto", "imagery", "xyz",
                "https://service.pdok.nl/{z}/{x}/{y}.jpeg",
                List.of(3.31, 50.75, 7.23, 53.56), nlCoverage, 13, 19, 256, "jpeg", 80, true, "© PDOK", true,
                null, null, null, null);

        // Amsterdam (4.895, 52.373) -> inside NL
        assertTrue(controller.isInsideCoverage(nl, 33673, 21562, 16));
        // Leverkusen (7.00, 51.03) -> inside rectangular bbox, but OUTSIDE NL polygon!
        assertTrue(controller.isInsideBbox(nl, 34042, 21968, 16));
        assertFalse(controller.isInsideCoverage(nl, 34042, 21968, 16));
    }

    @Test
    void testIsBlankWhiteImage_RejectsSolidWhiteJpegAndAllowsRealImage() throws Exception {
        java.awt.image.BufferedImage white = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D gw = white.createGraphics();
        gw.setColor(java.awt.Color.WHITE);
        gw.fillRect(0, 0, 256, 256);
        gw.dispose();
        java.io.ByteArrayOutputStream whiteOut = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(white, "jpg", whiteOut);
        assertTrue(controller.isBlankWhiteImage(whiteOut.toByteArray(), "image/jpeg"));

        java.awt.image.BufferedImage colored = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D gc = colored.createGraphics();
        gc.setColor(new java.awt.Color(40, 120, 60));
        gc.fillRect(0, 0, 256, 256);
        gc.dispose();
        java.io.ByteArrayOutputStream colorOut = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(colored, "jpg", colorOut);
        assertFalse(controller.isBlankWhiteImage(colorOut.toByteArray(), "image/jpeg"));
    }

    @Test
    void testGetEnhancement3dTile_OmitsContentLengthWhenUncompressedSoTomcatCanGzip() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        byte[] rawJson = "{\"asset\":{\"version\":\"1.0\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] gzPayload;
        try (java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
             java.util.zip.GZIPOutputStream gzos = new java.util.zip.GZIPOutputStream(baos)) {
            gzos.write(rawJson);
            gzos.finish();
            gzPayload = baos.toByteArray();
        }
        server.createContext("/raw/tileset.json", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, rawJson.length);
            try (java.io.OutputStream os = exchange.getResponseBody()) {
                os.write(rawJson);
            }
        });
        server.createContext("/gz/tileset.json", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, gzPayload.length);
            try (java.io.OutputStream os = exchange.getResponseBody()) {
                os.write(gzPayload);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            MapEnhancementService.MapEnhancementDataset rawDs = new MapEnhancementService.MapEnhancementDataset(
                    "test-3d-raw", "buildings_3d", "3d-tiles",
                    "http://127.0.0.1:" + port + "/raw/tileset.json",
                    List.of(139.7, 35.6, 139.8, 35.7), null, 15, 22, null, null, 100, null, "© Test", true,
                    "buildings", "textured", List.of("map", "satellite"), null);
            MapEnhancementService.MapEnhancementDataset gzDs = new MapEnhancementService.MapEnhancementDataset(
                    "test-3d-gz", "buildings_3d", "3d-tiles",
                    "http://127.0.0.1:" + port + "/gz/tileset.json",
                    List.of(139.7, 35.6, 139.8, 35.7), null, 15, 22, null, null, 100, null, "© Test", true,
                    "buildings", "textured", List.of("map", "satellite"), null);
            when(mapEnhancementService.findById("test-3d-raw")).thenReturn(Optional.of(rawDs));
            when(mapEnhancementService.findById("test-3d-gz")).thenReturn(Optional.of(gzDs));

            ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> rawResp =
                    controller.getEnhancement3dTile("test-3d-raw", "/tileset.json");
            assertEquals(200, rawResp.getStatusCode().value());
            assertNull(rawResp.getHeaders().getFirst("Content-Encoding"));
            assertNull(rawResp.getHeaders().getFirst("Content-Length"),
                    "Uncompressed 3D tile stream should omit Content-Length so Tomcat can gzip-compress it");
            java.io.ByteArrayOutputStream rawBody = new java.io.ByteArrayOutputStream();
            rawResp.getBody().writeTo(rawBody);
            assertArrayEquals(rawJson, rawBody.toByteArray());

            ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> gzResp =
                    controller.getEnhancement3dTile("test-3d-gz", "/tileset.json");
            assertEquals(200, gzResp.getStatusCode().value());
            assertEquals("gzip", gzResp.getHeaders().getFirst("Content-Encoding"));
            assertEquals(String.valueOf(gzPayload.length), gzResp.getHeaders().getFirst("Content-Length"));
            java.io.ByteArrayOutputStream gzBody = new java.io.ByteArrayOutputStream();
            gzResp.getBody().writeTo(gzBody);
            assertArrayEquals(gzPayload, gzBody.toByteArray());
        } finally {
            server.stop(0);
        }
    }
}
