package com.dedicatedcode.reitti.controller.api;

import com.dedicatedcode.reitti.model.map.MapStyleDataSource;
import com.dedicatedcode.reitti.model.map.UserMapStyle;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.UserMapStyleJdbcService;
import com.dedicatedcode.reitti.service.MapEnhancementService;
import com.dedicatedcode.reitti.service.MapLibreMapStylesService;
import com.dedicatedcode.reitti.service.RequestHelper;
import com.dedicatedcode.reitti.service.TileUrlUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

@RestController
@RequestMapping("/api/v1/tiles")
public class TileProxyController {
    private static final Logger log = LoggerFactory.getLogger(TileProxyController.class);
    private static final String CUSTOM_UPSTREAM_HEADER = "X-Reitti-Upstream-Url";

    private final HttpClient httpClient;
    private final String tileCacheUrl;
    private final boolean tileCacheEnabled;
    private final String defaultTileService;
    private final String customTileService;
    private final String panoramaxBaseUrl;
    private final ObjectMapper objectMapper;
    private final UserMapStyleJdbcService userMapStyleJdbcService;
    private final MapLibreMapStylesService mapLibreMapStylesService;
    private final MapEnhancementService mapEnhancementService;

    private static final double WEB_MERCATOR_ORIGIN_SHIFT = 20037508.342789244;
    private static final int CIRCUIT_BREAKER_THRESHOLD = 5;
    private static final long CIRCUIT_BREAKER_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(5);

    private record CircuitState(int consecutiveFailures, long openUntilMillis) {}

    private final ConcurrentHashMap<String, CircuitState> enhancementCircuitBreaker = new ConcurrentHashMap<>();
    private volatile boolean enhancementCachePathFallbackToCustom = false;

    private record TileSource(String tileJsonUrl, List<String> tileUrlTemplates, boolean proxyTiles) {}

    public TileProxyController(
            @Value("${reitti.ui.tiles.cache.url:}") String tileCacheUrl,
            @Value("${reitti.ui.tiles.default.service}") String defaultTileService,
            @Value("${reitti.ui.tiles.custom.service:}") String customTileService,
            @Value("${reitti.panoramax.base-url:}") String panoramaxBaseUrl,
            ObjectMapper objectMapper,
            UserMapStyleJdbcService userMapStyleJdbcService,
            MapLibreMapStylesService mapLibreMapStylesService,
            MapEnhancementService mapEnhancementService) {
        this.tileCacheUrl = tileCacheUrl;
        this.tileCacheEnabled = StringUtils.hasText(tileCacheUrl);
        this.defaultTileService = defaultTileService;
        this.customTileService = customTileService;
        this.panoramaxBaseUrl = panoramaxBaseUrl;
        this.objectMapper = objectMapper;
        this.userMapStyleJdbcService = userMapStyleJdbcService;
        this.mapLibreMapStylesService = mapLibreMapStylesService;
        this.mapEnhancementService = mapEnhancementService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @GetMapping("/{z}/{x}/{y}.png")
    public ResponseEntity<byte[]> getTileLegacy(
            @PathVariable int z,
            @PathVariable int x,
            @PathVariable int y) {

        String template = StringUtils.hasText(customTileService) ? customTileService : defaultTileService;
        if (!StringUtils.hasText(template)) {
            return ResponseEntity.notFound().build();
        }
        String upstreamTileUrl = template
                .replace("{z}", String.valueOf(z))
                .replace("{x}", String.valueOf(x))
                .replace("{y}", String.valueOf(y));
        URI upstreamTileUri = URI.create(upstreamTileUrl);
        log.trace("Fetching custom tile: {}", upstreamTileUri);

        if (this.tileCacheEnabled) {
            String tileUrl = tileCacheUrl + "/custom/";
            return fetchTile(tileUrl, MediaType.IMAGE_PNG_VALUE, "custom", Map.of(CUSTOM_UPSTREAM_HEADER, upstreamTileUrl));
        } else {
            return fetchTile(upstreamTileUrl, MediaType.IMAGE_PNG_VALUE, "custom");
        }
    }

    @GetMapping("/panoramax/{z}/{x}/{y}.mvt")
    public ResponseEntity<byte[]> getPanoramaxTile(
            @PathVariable int z,
            @PathVariable int x,
            @PathVariable int y) {
        if (!StringUtils.hasText(panoramaxBaseUrl)) {
            return ResponseEntity.notFound().build();
        }
        String upstreamTileUrl = panoramaxBaseUrl + "/map/" + z + "/" + x + "/" + y + ".mvt";
        log.trace("Fetching Panoramax coverage tile: {}", upstreamTileUrl);

        if (this.tileCacheEnabled) {
            String cachePath = URI.create(upstreamTileUrl).getRawPath();
            String tileUrl = tileCacheUrl + "/panoramax/tiles" + cachePath;
            return fetchTile(tileUrl, "application/x-protobuf", "panoramax", Map.of(CUSTOM_UPSTREAM_HEADER, upstreamTileUrl));
        } else {
            return fetchTile(upstreamTileUrl, "application/x-protobuf", "panoramax");
        }
    }

    @GetMapping("/styles/{styleId}/style.json")
    public ResponseEntity<JsonNode> getStyleJson(
            @AuthenticationPrincipal User user,
            @PathVariable Long styleId) {

        try {
            JsonNode styleJson = mapLibreMapStylesService.getCompleteStyleJson(styleId, user);
            if (styleJson == null) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noCache().cachePrivate())
                    .body(styleJson);
        } catch (Exception e) {
            log.warn("Failed to serve style JSON [{}]: {}", styleId, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/styles/{styleId}/{sourceId}/tilejson.json")
    public ResponseEntity<JsonNode> getStyleSourceTileJson(
            @AuthenticationPrincipal User user,
            @PathVariable Long styleId,
            @PathVariable String sourceId,
            HttpServletRequest request) {

        try {
            boolean proxyTiles = isProxyTilesEnabled(user, styleId);
            Optional<TileSource> source = resolveTileSource(user, styleId, sourceId, proxyTiles);
            if (source.isEmpty()) {
                return ResponseEntity.notFound().build();
            }
            TileSource tileSource = source.get();

            // Case 1: We have a TileJSON URL – fetch it and rewrite the tiles array
            if (tileSource.tileJsonUrl() != null && !tileSource.tileJsonUrl().isBlank()) {
                String tileJsonUrl = tileSource.tileJsonUrl();
                if (!tileSource.proxyTiles()) {
                    return ResponseEntity.notFound().build();
                }
                URI tileJsonUri = URI.create(tileJsonUrl);

                HttpResponse<byte[]> response = fetchRaw(tileJsonUrl, Map.of());
                if (response.statusCode() != 200) {
                    log.debug("Failed to fetch custom TileJSON [{}]: HTTP {}", tileJsonUri, response.statusCode());
                    return ResponseEntity.notFound().build();
                }

                JsonNode tileJson = objectMapper.readTree(responseBody(response));
                if (tileJson instanceof ObjectNode mutableTileJson && mutableTileJson.get("tiles") instanceof ArrayNode tiles && !tiles.isEmpty()) {
                    ArrayNode rewrittenTiles = objectMapper.createArrayNode();
                    for (JsonNode tileNode : tiles) {
                        String tileUrl = tileNode.asString("");
                        if (tileUrl.startsWith("http://") || tileUrl.startsWith("https://")) {
                            rewrittenTiles.add(styleSourceTileUrl(styleId, sourceId, tileUrl, request));
                        } else if (!tileUrl.isBlank()) {
                            String resolvedTileUrl = tileJsonUri.resolve(tileUrl).toString();
                            rewrittenTiles.add(styleSourceTileUrl(styleId, sourceId, resolvedTileUrl, request));
                        } else {
                            rewrittenTiles.add(tileUrl);
                        }
                    }
                    mutableTileJson.set("tiles", rewrittenTiles);
                }

                return ResponseEntity.ok()
                        .cacheControl(CacheControl.noCache().cachePrivate())
                        .body(tileJson);
            }

            // Case 2: We have a tile URL template directly – build a TileJSON on the fly
            if (!tileSource.tileUrlTemplates().isEmpty()) {
                String template = tileSource.tileUrlTemplates().getFirst();
                ObjectNode tileJson = objectMapper.createObjectNode();
                tileJson.put("tilejson", "2.2.0");
                tileJson.put("name", "Custom Tiles");
                ArrayNode tiles = objectMapper.createArrayNode();
                tiles.add(styleSourceTileUrl(styleId, sourceId, template, request));
                tileJson.set("tiles", tiles);
                return ResponseEntity.ok()
                        .cacheControl(CacheControl.noCache().cachePrivate())
                        .body(tileJson);
            }

            // No valid source configuration found
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            log.warn("Failed to fetch custom TileJSON [{}/{}]: {}", styleId, sourceId, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/styles/{styleId}/{sourceId}/{z}/{x}/{y}.{ext}")
    public ResponseEntity<byte[]> getStyleSourceTile(
            @AuthenticationPrincipal User user,
            @PathVariable Long styleId,
            @PathVariable String sourceId,
            @PathVariable int z,
            @PathVariable int x,
            @PathVariable int y,
            @PathVariable String ext) {

        try {
            boolean proxyTiles = isProxyTilesEnabled(user, styleId);
            Optional<TileSource> source = resolveTileSource(user, styleId, sourceId, proxyTiles);
            if (source.isEmpty()) {
                return ResponseEntity.notFound().build();
            }
            String template = tileTemplate(source.get());
            if (!StringUtils.hasText(template)) {
                return ResponseEntity.notFound().build();
            }
            if (!source.get().proxyTiles()) {
                return ResponseEntity.notFound().build();
            }
            String upstreamTileUrl = template
                    .replace("{z}", String.valueOf(z))
                    .replace("{x}", String.valueOf(x))
                    .replace("{y}", String.valueOf(y))
                    .replace("{r}", "");

            URI upstreamTileUri = URI.create(upstreamTileUrl);
            log.trace("Fetching custom tile [{}/{}]: {}", styleId, sourceId, upstreamTileUri);

            if (this.tileCacheEnabled) {
                String tileUrl = tileCacheUrl + "/custom/";
                return fetchTile(tileUrl, contentTypeForExtension(ext), "custom", Map.of(CUSTOM_UPSTREAM_HEADER, upstreamTileUrl));
            } else {
                return fetchTile(upstreamTileUrl, contentTypeForExtension(ext), "custom");
            }
        } catch (IllegalArgumentException e) {
            log.warn("Failed to resolve custom tile [{}/{}]: {}", styleId, sourceId, e.getMessage());
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            log.warn("Failed to fetch custom tile [{}/{}]: {}", styleId, sourceId, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }


    @GetMapping("/enhancements/catalog.json")
    public ResponseEntity<JsonNode> getEnhancementCatalog(HttpServletRequest request) {
        boolean enabled = mapEnhancementService.isEnabled();
        MapEnhancementService.MapEnhancementCatalog catalog = enabled
                ? mapEnhancementService.load()
                : MapEnhancementService.MapEnhancementCatalog.EMPTY;
        ObjectNode response = objectMapper.createObjectNode();
        response.put("enabled", enabled);
        ArrayNode datasets = objectMapper.createArrayNode();
        for (MapEnhancementService.MapEnhancementDataset dataset : catalog.datasets()) {
            datasets.add(toEnhancementCatalogEntry(dataset, request));
        }
        response.set("datasets", datasets);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate());
        if (StringUtils.hasText(catalog.etag())) {
            builder.eTag(catalog.etag());
        }
        return builder.body(response);
    }

    @GetMapping("/enhancements/{datasetId}/{z:\\d+}/{x:\\d+}/{y:\\d+}.{ext}")
    public ResponseEntity<byte[]> getEnhancementTile(
            @PathVariable String datasetId,
            @PathVariable int z,
            @PathVariable int x,
            @PathVariable int y,
            @PathVariable String ext) {
        Optional<MapEnhancementService.MapEnhancementDataset> opt = mapEnhancementService.findById(datasetId);
        if (opt.isEmpty() || !opt.get().isImagery()) {
            return ResponseEntity.notFound().build();
        }
        MapEnhancementService.MapEnhancementDataset dataset = opt.get();
        if (isCircuitOpen(datasetId)) {
            return ResponseEntity.notFound().build();
        }
        if (z < 0 || z > 24 || z < dataset.effectiveMinZoom() || z > dataset.effectiveMaxZoom()) {
            return ResponseEntity.notFound().build();
        }
        long maxCoord = (1L << z) - 1;
        if (x < 0 || x > maxCoord || y < 0 || y > maxCoord || !isInsideCoverage(dataset, x, y, z)) {
            return ResponseEntity.notFound().build();
        }
        String upstream = resolveImageryUpstream(dataset, z, x, y);
        if (upstream == null) {
            return ResponseEntity.notFound().build();
        }
        return fetchEnhancementTile(datasetId, upstream, contentTypeForExtension(ext), true);
    }

    @GetMapping("/enhancements/{datasetId}/3dtiles/{*path}")
    public ResponseEntity<StreamingResponseBody> getEnhancement3dTile(
            @PathVariable String datasetId,
            @PathVariable String path) {
        Optional<MapEnhancementService.MapEnhancementDataset> opt = mapEnhancementService.findById(datasetId);
        if (opt.isEmpty() || !opt.get().isBuildings3d() || !"3d-tiles".equals(opt.get().protocol())) {
            return ResponseEntity.notFound().build();
        }
        if (isCircuitOpen(datasetId)) {
            return ResponseEntity.notFound().build();
        }
        String upstream = resolve3dTilesUpstream(opt.get(), path);
        if (upstream == null) {
            return ResponseEntity.notFound().build();
        }
        return streamEnhancementTile(datasetId, upstream, contentTypeFor3dTiles(path));
    }

    boolean isInsideCoverage(MapEnhancementService.MapEnhancementDataset dataset, int x, int y, int z) {
        if (!isInsideBbox(dataset, x, y, z)) {
            return false;
        }
        JsonNode coverage = dataset.coverage();
        if (coverage == null || !coverage.isObject()) {
            return true;
        }
        double n = Math.pow(2, z);
        double west = x / n * 360.0 - 180.0;
        double east = (x + 1) / n * 360.0 - 180.0;
        double north = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * y / n))));
        double south = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * (y + 1) / n))));
        double midLng = (west + east) * 0.5;
        double midLat = (south + north) * 0.5;

        // Require the tile center (or at least two corners) to fall inside the coverage polygon so
        // border padding tiles from JPEG-only portals (e.g. PDOK white tiles over Germany) are skipped.
        if (pointInCoverage(coverage, midLng, midLat)) {
            return true;
        }
        int cornersInside = 0;
        if (pointInCoverage(coverage, west, south)) cornersInside++;
        if (pointInCoverage(coverage, east, south)) cornersInside++;
        if (pointInCoverage(coverage, east, north)) cornersInside++;
        if (pointInCoverage(coverage, west, north)) cornersInside++;
        return cornersInside >= 2;
    }

    private static boolean pointInCoverage(JsonNode coverage, double lng, double lat) {
        String type = coverage.path("type").asString("");
        JsonNode coords = coverage.get("coordinates");
        if (coords == null || !coords.isArray()) {
            return true;
        }
        if ("Polygon".equals(type)) {
            return pointInPolygon(coords, lng, lat);
        }
        if ("MultiPolygon".equals(type)) {
            for (JsonNode poly : coords) {
                if (pointInPolygon(poly, lng, lat)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private static boolean pointInPolygon(JsonNode polygonCoords, double lng, double lat) {
        if (polygonCoords == null || !polygonCoords.isArray() || polygonCoords.isEmpty()) {
            return false;
        }
        if (!pointInRing(polygonCoords.get(0), lng, lat)) {
            return false;
        }
        for (int i = 1; i < polygonCoords.size(); i++) {
            if (pointInRing(polygonCoords.get(i), lng, lat)) {
                return false;
            }
        }
        return true;
    }

    private static boolean pointInRing(JsonNode ring, double lng, double lat) {
        if (ring == null || !ring.isArray() || ring.size() < 4) {
            return false;
        }
        boolean inside = false;
        int len = ring.size();
        for (int i = 0, j = len - 1; i < len; j = i++) {
            JsonNode pi = ring.get(i);
            JsonNode pj = ring.get(j);
            double xi = pi.get(0).asDouble();
            double yi = pi.get(1).asDouble();
            double xj = pj.get(0).asDouble();
            double yj = pj.get(1).asDouble();
            boolean intersect = ((yi > lat) != (yj > lat))
                    && (lng < ((xj - xi) * (lat - yi)) / (yj - yi) + xi);
            if (intersect) {
                inside = !inside;
            }
        }
        return inside;
    }

    boolean isBlankWhiteImage(byte[] body, String contentType) {
        if (body == null || body.length == 0 || body.length > 5120) {
            return false;
        }
        if (contentType == null || !contentType.startsWith("image/")) {
            return false;
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(body));
            if (image == null) {
                return false;
            }
            int w = image.getWidth();
            int h = image.getHeight();
            int stepX = Math.max(1, w / 16);
            int stepY = Math.max(1, h / 16);
            for (int py = 0; py < h; py += stepY) {
                for (int px = 0; px < w; px += stepX) {
                    int argb = image.getRGB(px, py);
                    int a = (argb >>> 24) & 0xFF;
                    if (a <= 5) {
                        continue;
                    }
                    int r = (argb >>> 16) & 0xFF;
                    int g = (argb >>> 8) & 0xFF;
                    int b = argb & 0xFF;
                    if (r < 250 || g < 250 || b < 250) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    boolean isInsideBbox(MapEnhancementService.MapEnhancementDataset dataset, int x, int y, int z) {
        List<Double> bbox = dataset.bbox();
        if (bbox == null || bbox.size() != 4) {
            return true;
        }
        double n = Math.pow(2, z);
        double west = x / n * 360.0 - 180.0;
        double east = (x + 1) / n * 360.0 - 180.0;
        double north = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * y / n))));
        double south = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * (y + 1) / n))));
        return east >= bbox.get(0) && west <= bbox.get(2) && north >= bbox.get(1) && south <= bbox.get(3);
    }

    String resolveImageryUpstream(MapEnhancementService.MapEnhancementDataset dataset, int z, int x, int y) {
        String url = dataset.url();
        return switch (dataset.protocol()) {
            case "xyz" -> url.replace("{z}", String.valueOf(z))
                    .replace("{x}", String.valueOf(x))
                    .replace("{y}", String.valueOf(y))
                    .replace("{s}", String.valueOf(new char[]{'a', 'b', 'c'}[Math.floorMod(x + y, 3)]));
            case "tms" -> {
                long flippedY = (1L << z) - 1 - y;
                yield url.replace("{z}", String.valueOf(z))
                        .replace("{x}", String.valueOf(x))
                        .replace("{y}", String.valueOf(flippedY));
            }
            case "wms-3857" -> {
                double tileSpan = (2.0 * WEB_MERCATOR_ORIGIN_SHIFT) / Math.pow(2, z);
                double minX = -WEB_MERCATOR_ORIGIN_SHIFT + x * tileSpan;
                double maxX = minX + tileSpan;
                double maxY = WEB_MERCATOR_ORIGIN_SHIFT - y * tileSpan;
                double minY = maxY - tileSpan;
                String bbox = String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", minX, minY, maxX, maxY);
                yield url.replace("{bbox-epsg-3857}", bbox);
            }
            default -> null;
        };
    }

    String resolve3dTilesUpstream(MapEnhancementService.MapEnhancementDataset dataset, String rawPath) {
        if (rawPath == null) {
            return null;
        }
        // Spring MVC {*path} captures include a leading '/'; strip it before relative resolution.
        String normalized = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
        if (normalized.isBlank()
                || normalized.startsWith("/")
                || normalized.contains("..")
                || normalized.contains("\\")
                || normalized.contains("://")) {
            return null;
        }
        try {
            URI baseUri = URI.create(dataset.url());
            URI resolved = baseUri.resolve(normalized);
            if (!"http".equalsIgnoreCase(resolved.getScheme()) && !"https".equalsIgnoreCase(resolved.getScheme())) {
                return null;
            }
            if (baseUri.getHost() == null || !baseUri.getHost().equalsIgnoreCase(resolved.getHost())) {
                return null;
            }
            return resolved.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private JsonNode toEnhancementCatalogEntry(MapEnhancementService.MapEnhancementDataset dataset, HttpServletRequest request) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("id", dataset.id());
        node.put("kind", dataset.kind());
        node.put("protocol", dataset.protocol());
        if (dataset.isImagery() && dataset.proxyEnabled()) {
            String format = StringUtils.hasText(dataset.format()) ? dataset.format() : "jpeg";
            node.put("url", enhancementTileTemplate(request, dataset.id()) + "{z}/{x}/{y}." + format);
            node.put("proxied", true);
        } else if (dataset.isBuildings3d() && dataset.proxyEnabled()) {
            node.put("url", enhancement3dBaseUrl(request, dataset.id()) + extract3dRootFileName(dataset.url()));
            node.put("proxied", true);
        } else {
            node.put("url", dataset.url());
            node.put("proxied", false);
        }
        if (dataset.bbox() != null) {
            ArrayNode bbox = objectMapper.createArrayNode();
            dataset.bbox().forEach(bbox::add);
            node.set("bbox", bbox);
        }
        if (dataset.coverage() != null) {
            node.set("coverage", dataset.coverage());
        }
        node.put("minZoom", dataset.effectiveMinZoom());
        node.put("maxZoom", dataset.effectiveMaxZoom());
        if (dataset.tileSize() != null) {
            node.put("tileSize", dataset.tileSize());
        }
        if (dataset.format() != null) {
            node.put("format", dataset.format());
        }
        node.put("priority", dataset.effectivePriority());
        if (dataset.trueOrtho() != null) {
            node.put("trueOrtho", dataset.trueOrtho());
        }
        if (dataset.attribution() != null) {
            node.put("attribution", dataset.attribution());
        }
        if (dataset.geometryType() != null) {
            node.put("geometryType", dataset.geometryType());
        }
        if (dataset.appearance() != null) {
            node.put("appearance", dataset.appearance());
        }
        if (dataset.modes() != null && !dataset.modes().isEmpty()) {
            ArrayNode modes = objectMapper.createArrayNode();
            dataset.modes().forEach(modes::add);
            node.set("modes", modes);
        }
        if (dataset.vertical() != null) {
            ObjectNode vertical = objectMapper.createObjectNode();
            if (dataset.vertical().datum() != null) {
                vertical.put("datum", dataset.vertical().datum());
            }
            if (dataset.vertical().heightOffsetMeters() != null) {
                vertical.put("heightOffsetMeters", dataset.vertical().heightOffsetMeters());
            }
            if (dataset.vertical().terrainClamp() != null) {
                vertical.put("terrainClamp", dataset.vertical().terrainClamp());
            }
            node.set("vertical", vertical);
        }
        if (dataset.color() != null) {
            ObjectNode color = objectMapper.createObjectNode();
            if (dataset.color().saturation() != null) {
                color.put("saturation", dataset.color().saturation());
            }
            if (dataset.color().contrast() != null) {
                color.put("contrast", dataset.color().contrast());
            }
            if (dataset.color().brightnessMin() != null) {
                color.put("brightnessMin", dataset.color().brightnessMin());
            }
            if (dataset.color().brightnessMax() != null) {
                color.put("brightnessMax", dataset.color().brightnessMax());
            }
            node.set("color", color);
        }
        return node;
    }

    private String enhancementTileTemplate(HttpServletRequest request, String datasetId) {
        return RequestHelper.getBaseUrl(request) + "/api/v1/tiles/enhancements/" + datasetId + "/";
    }

    private String enhancement3dBaseUrl(HttpServletRequest request, String datasetId) {
        return RequestHelper.getBaseUrl(request) + "/api/v1/tiles/enhancements/" + datasetId + "/3dtiles/";
    }

    private static String extract3dRootFileName(String url) {
        if (!StringUtils.hasText(url)) {
            return "tileset.json";
        }
        try {
            String path = URI.create(url).getPath();
            if (path != null) {
                int idx = path.lastIndexOf('/');
                String file = idx >= 0 ? path.substring(idx + 1) : path;
                if (StringUtils.hasText(file)) {
                    return file;
                }
            }
        } catch (Exception ignored) {}
        return "tileset.json";
    }

    private String contentTypeFor3dTiles(String path) {
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".json") || lower.endsWith(".json.gz")) {
            return MediaType.APPLICATION_JSON_VALUE;
        }
        if (lower.endsWith(".glb")) {
            return "model/gltf-binary";
        }
        if (lower.endsWith(".gltf")) {
            return "model/gltf+json";
        }
        if (lower.endsWith(".png")) {
            return MediaType.IMAGE_PNG_VALUE;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return MediaType.IMAGE_JPEG_VALUE;
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    private boolean isCircuitOpen(String datasetId) {
        CircuitState state = enhancementCircuitBreaker.get(datasetId);
        return state != null && state.openUntilMillis() > System.currentTimeMillis();
    }

    private void recordEnhancementSuccess(String datasetId) {
        enhancementCircuitBreaker.remove(datasetId);
    }

    private void recordEnhancementFailure(String datasetId) {
        long now = System.currentTimeMillis();
        enhancementCircuitBreaker.compute(datasetId, (id, existing) -> {
            int failures = (existing == null || existing.openUntilMillis() > 0 && existing.openUntilMillis() <= now)
                    ? 1
                    : existing.consecutiveFailures() + 1;
            long openUntil = failures >= CIRCUIT_BREAKER_THRESHOLD ? now + CIRCUIT_BREAKER_COOLDOWN_MS : 0L;
            if (openUntil > 0 && (existing == null || existing.openUntilMillis() == 0)) {
                log.warn("Temporarily pausing map enhancement dataset [{}] after {} upstream failures", id, failures);
            }
            return new CircuitState(failures, openUntil);
        });
    }

    private ResponseEntity<StreamingResponseBody> streamEnhancementTile(String datasetId, String upstreamTileUrl, String contentType) {
        String cachePath = this.enhancementCachePathFallbackToCustom ? "/custom/" : "/enhancements/";
        String targetUrl = this.tileCacheEnabled ? tileCacheUrl + cachePath : upstreamTileUrl;
        Map<String, String> headers = this.tileCacheEnabled
                ? Map.of(CUSTOM_UPSTREAM_HEADER, upstreamTileUrl)
                : Map.of();
        try {
            HttpResponse<InputStream> response = fetchStream(targetUrl, headers);
            if (this.tileCacheEnabled
                    && !this.enhancementCachePathFallbackToCustom
                    && response.statusCode() == 404
                    && response.headers().firstValue("X-Cache-Status").isEmpty()) {
                closeQuietly(response.body());
                this.enhancementCachePathFallbackToCustom = true;
                response = fetchStream(tileCacheUrl + "/custom/", headers);
            }
            int status = response.statusCode();
            if (status == 200) {
                recordEnhancementSuccess(datasetId);
                HttpHeaders responseHeaders = new HttpHeaders();
                responseHeaders.setContentType(MediaType.parseMediaType(contentType));
                responseHeaders.setCacheControl(CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic().immutable());
                responseHeaders.add("Access-Control-Allow-Origin", "*");
                Optional<String> upstreamEncoding = response.headers().firstValue(HttpHeaders.CONTENT_ENCODING);
                if (upstreamEncoding.isPresent()) {
                    responseHeaders.add(HttpHeaders.CONTENT_ENCODING, upstreamEncoding.get());
                    response.headers()
                            .firstValue(HttpHeaders.CONTENT_LENGTH)
                            .ifPresent(length -> responseHeaders.add(HttpHeaders.CONTENT_LENGTH, length));
                }
                response.headers()
                        .firstValue("X-Cache-Status")
                        .ifPresent(cacheStatus -> responseHeaders.add("X-Cache-Status", cacheStatus));
                InputStream upstreamBody = response.body();
                StreamingResponseBody body = outputStream -> {
                    try (InputStream in = upstreamBody) {
                        in.transferTo(outputStream);
                    }
                };
                return ResponseEntity.ok()
                        .headers(responseHeaders)
                        .body(body);
            }
            closeQuietly(response.body());
            if (status == 429 || status >= 500) {
                recordEnhancementFailure(datasetId);
            }
            log.debug("Enhancement 3D tile [{}] returned HTTP {}", datasetId, status);
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            recordEnhancementFailure(datasetId);
            log.debug("Failed to stream enhancement 3D tile [{}]: {}", datasetId, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }

    private HttpResponse<InputStream> fetchStream(String url, Map<String, String> extraHeaders) throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .header("User-Agent", "Reitti/1.0 (+https://github.com/dedicatedcode/reitti; contact: reitti@dedicatedcode.com)")
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.ACCEPT_ENCODING, "gzip, deflate")
                .GET();
        extraHeaders.forEach(requestBuilder::header);
        return httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {}
        }
    }

    private ResponseEntity<byte[]> fetchEnhancementTile(String datasetId, String upstreamTileUrl, String contentType, boolean rejectBlankWhite) {
        String cachePath = this.enhancementCachePathFallbackToCustom ? "/custom/" : "/enhancements/";
        String targetUrl = this.tileCacheEnabled ? tileCacheUrl + cachePath : upstreamTileUrl;
        Map<String, String> headers = this.tileCacheEnabled
                ? Map.of(CUSTOM_UPSTREAM_HEADER, upstreamTileUrl)
                : Map.of();
        try {
            HttpResponse<byte[]> response = fetchRaw(targetUrl, headers);
            // Backwards-compatible fallback when running against an older tile-cache container
            // that only exposes /custom/ (nginx's default 404 omits X-Cache-Status).
            if (this.tileCacheEnabled
                    && !this.enhancementCachePathFallbackToCustom
                    && response.statusCode() == 404
                    && response.headers().firstValue("X-Cache-Status").isEmpty()) {
                this.enhancementCachePathFallbackToCustom = true;
                response = fetchRaw(tileCacheUrl + "/custom/", headers);
            }
            int status = response.statusCode();
            if (status == 200) {
                recordEnhancementSuccess(datasetId);
                byte[] body = response.body();
                if (rejectBlankWhite && isBlankWhiteImage(responseBody(response), contentType)) {
                    return ResponseEntity.notFound().build();
                }
                HttpHeaders responseHeaders = new HttpHeaders();
                responseHeaders.setContentType(MediaType.parseMediaType(contentType));
                responseHeaders.setCacheControl(CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic().immutable());
                responseHeaders.add("Access-Control-Allow-Origin", "*");
                response.headers()
                        .firstValue(HttpHeaders.CONTENT_ENCODING)
                        .ifPresent(encoding -> responseHeaders.add(HttpHeaders.CONTENT_ENCODING, encoding));
                response.headers()
                        .firstValue("X-Cache-Status")
                        .ifPresent(cacheStatus -> responseHeaders.add("X-Cache-Status", cacheStatus));
                return ResponseEntity.ok()
                        .headers(responseHeaders)
                        .body(body);
            }
            // 404 is normal at dataset boundaries and should not trip the circuit breaker.
            if (status == 429 || status >= 500) {
                recordEnhancementFailure(datasetId);
            }
            log.debug("Enhancement tile [{}] returned HTTP {}", datasetId, status);
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            recordEnhancementFailure(datasetId);
            log.debug("Failed to fetch enhancement tile [{}]: {}", datasetId, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }

    private boolean isProxyTilesEnabled(User user, Long styleId) {
        try {
            Optional<UserMapStyle> style = userMapStyleJdbcService.findById(user, styleId);
            if (style.isPresent()) {
                MapStyleDataSource source = style.get().dataSource();
                if (source != null) {
                    return source.proxyTiles();
                }
            }
        } catch (NumberFormatException ignored) {}
        return true;
    }

    private ResponseEntity<byte[]> fetchTile(String tileUrl, String contentType, String source) {
        return fetchTile(tileUrl, contentType, source, Map.of());
    }

    private ResponseEntity<byte[]> fetchTile(String tileUrl, String contentType, String source, Map<String, String> requestHeaders) {
        try {
            HttpResponse<byte[]> response = fetchRaw(tileUrl, requestHeaders);

            if (response.statusCode() == 200) {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.parseMediaType(contentType));
                headers.setCacheControl(CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic());
                headers.add("Access-Control-Allow-Origin", "*");
                response.headers()
                        .firstValue(HttpHeaders.CONTENT_ENCODING)
                        .ifPresent(contentEncoding -> headers.add(HttpHeaders.CONTENT_ENCODING, contentEncoding));

                return ResponseEntity.ok()
                        .headers(headers)
                        .body(response.body());
            } else {
                log.debug("Failed to fetch tile from {}: HTTP {}", source, response.statusCode());
                return ResponseEntity.notFound().build();
            }
        } catch (Exception e) {
            log.warn("Failed to fetch tile from {}: {}", source, e.getMessage());
            return ResponseEntity.notFound().build();
        }
    }

    private HttpResponse<byte[]> fetchRaw(String url, Map<String, String> extraHeaders) throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .header("User-Agent", "Reitti/1.0 (+https://github.com/dedicatedcode/reitti; contact: reitti@dedicatedcode.com)")
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header(HttpHeaders.ACCEPT_ENCODING, "gzip, deflate")
                .GET();
        extraHeaders.forEach(requestBuilder::header);
        return httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private byte[] responseBody(HttpResponse<byte[]> response) throws IOException {
        String contentEncoding = response.headers().firstValue(HttpHeaders.CONTENT_ENCODING).orElse("");
        if (contentEncoding.equalsIgnoreCase("gzip")) {
            try (GZIPInputStream gzipInputStream = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
                return gzipInputStream.readAllBytes();
            }
        }
        if (contentEncoding.equalsIgnoreCase("deflate")) {
            try (InflaterInputStream inflaterInputStream = new InflaterInputStream(new ByteArrayInputStream(response.body()))) {
                return inflaterInputStream.readAllBytes();
            }
        }
        return response.body();
    }

    private Optional<TileSource> resolveTileSource(User user, Long styleId, String sourceId, boolean proxyTiles) {
        // First, try to get original TileJSON URL (upstream tilejson)
        String tileJsonUrl = mapLibreMapStylesService.getOriginalTileJsonUrl(styleId, sourceId, user);
        if (tileJsonUrl != null && !tileJsonUrl.isBlank()) {
            return Optional.of(new TileSource(tileJsonUrl, List.of(), proxyTiles));
        }
        // Fallback to tile URL template
        String originalTileUrl = mapLibreMapStylesService.getOriginalTileUrl(styleId, sourceId, user);
        if (originalTileUrl != null) {
            List<String> templates = new ArrayList<>();
            templates.add(normalizeTileTemplateForProxy(originalTileUrl));
            return Optional.of(new TileSource(null, templates, proxyTiles));
        }
        throw new IllegalArgumentException("No original tile URL found for style " + styleId + " and source " + sourceId);
    }

    private String tileTemplate(TileSource source) throws Exception {
        if (!source.tileUrlTemplates().isEmpty()) {
            return source.tileUrlTemplates().getFirst();
        }

        if (!StringUtils.hasText(source.tileJsonUrl())) {
            return null;
        }

        String tileJsonUrl = source.tileJsonUrl();
        URI tileJsonUri = URI.create(tileJsonUrl);

        HttpResponse<byte[]> response = fetchRaw(tileJsonUrl, Map.of());
        if (response.statusCode() != 200) {
            throw new IOException("Failed to fetch TileJSON: " + response.statusCode());
        }

        JsonNode tileJson = objectMapper.readTree(responseBody(response));

        JsonNode tiles = tileJson.get("tiles");
        if (!(tiles instanceof ArrayNode tileArray) || tileArray.isEmpty()) {
            return null;
        }

        String tileUrl = tileArray.get(0).asString("");
        if (tileUrl.startsWith("http://") || tileUrl.startsWith("https://")) {
            return normalizeTileTemplateForProxy(tileUrl);
        }
        if (StringUtils.hasText(tileUrl)) {
            return normalizeTileTemplateForProxy(tileJsonUri.resolve(tileUrl).toString());
        }
        return null;
    }

    private String styleSourceTileUrl(Long styleId, String sourceId, String tileUrl, HttpServletRequest request) {
        String normalizedTileUrl = normalizeTileTemplateForProxy(tileUrl);
        return RequestHelper.getBaseUrl(request) + "/api/v1/tiles/styles/" + styleId + "/" + sourceId
                + "/{z}/{x}/{y}." + TileUrlUtils.extractTileExtension(normalizedTileUrl);
    }

    private String normalizeTileTemplateForProxy(String tileUrl) {
        return tileUrl.replace("{r}", "");
    }

    private String contentTypeForExtension(String ext) {
        return switch (ext.toLowerCase()) {
            case "pbf", "mvt" -> "application/x-protobuf";
            case "png" -> MediaType.IMAGE_PNG_VALUE;
            case "jpg", "jpeg" -> MediaType.IMAGE_JPEG_VALUE;
            case "webp" -> "image/webp";
            default -> MediaType.APPLICATION_OCTET_STREAM_VALUE;
        };
    }
}
