package com.dedicatedcode.reitti.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Loads the high-detail regional map enhancements catalog (orthoimagery and 3D city models) from a
 * static file hosted on the project domain so new datasets can ship without a release. The bundled
 * copy is kept inside the JAR as a fallback and is used whenever remote fetching is disabled, fails,
 * or the remote payload cannot be validated.
 *
 * <p>The feature can be disabled completely via {@code reitti.map.enhancements.enabled=false}, in
 * which case no remote fetch happens and an empty catalog is returned.</p>
 */
@Service
public class MapEnhancementService {
    private static final Logger log = LoggerFactory.getLogger(MapEnhancementService.class);
    private static final String BUNDLED_RESOURCE = "map-enhancements.json";
    private static final String USER_AGENT = "Reitti/1.0 (+https://github.com/dedicatedcode/reitti; contact: reitti@dedicatedcode.com)";
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]*");
    private static final Set<String> IMAGERY_PROTOCOLS = Set.of("xyz", "tms", "wms-3857");
    private static final Set<String> BUILDINGS_3D_PROTOCOLS = Set.of("3d-tiles");

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Vertical(String datum, Double heightOffsetMeters, Boolean terrainClamp) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RasterColor(Double saturation, Double contrast, Double brightnessMin, Double brightnessMax) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MapEnhancementDataset(
            String id,
            String kind,
            String protocol,
            String url,
            List<Double> bbox,
            JsonNode coverage,
            Integer minZoom,
            Integer maxZoom,
            Integer tileSize,
            String format,
            Integer priority,
            Boolean trueOrtho,
            String attribution,
            Boolean proxy,
            String geometryType,
            String appearance,
            List<String> modes,
            Vertical vertical,
            RasterColor color) {

        public MapEnhancementDataset(
                String id,
                String kind,
                String protocol,
                String url,
                List<Double> bbox,
                JsonNode coverage,
                Integer minZoom,
                Integer maxZoom,
                Integer tileSize,
                String format,
                Integer priority,
                Boolean trueOrtho,
                String attribution,
                Boolean proxy,
                String geometryType,
                String appearance,
                List<String> modes,
                Vertical vertical) {
            this(id, kind, protocol, url, bbox, coverage, minZoom, maxZoom, tileSize, format,
                    priority, trueOrtho, attribution, proxy, geometryType, appearance, modes, vertical, null);
        }

        public int effectiveMinZoom() {
            return minZoom == null ? 0 : minZoom;
        }

        public int effectiveMaxZoom() {
            return maxZoom == null ? 22 : maxZoom;
        }

        public int effectivePriority() {
            return priority == null ? 0 : priority;
        }

        public boolean proxyEnabled() {
            return !Boolean.FALSE.equals(proxy);
        }

        public boolean isImagery() {
            return "imagery".equals(kind);
        }

        public boolean isBuildings3d() {
            return "buildings_3d".equals(kind);
        }
    }

    public record MapEnhancementCatalog(List<MapEnhancementDataset> datasets, String etag) {
        public static final MapEnhancementCatalog EMPTY = new MapEnhancementCatalog(List.of(), null);
    }

    private record CacheEntry(
            MapEnhancementCatalog catalog,
            Map<String, MapEnhancementDataset> byId,
            String etag,
            long fetchedAtMillis,
            long ttlMillis) {

        static CacheEntry of(List<MapEnhancementDataset> datasets, String etag, long nowMillis, long ttlMillis) {
            Map<String, MapEnhancementDataset> index = new LinkedHashMap<>(datasets.size());
            for (MapEnhancementDataset ds : datasets) {
                index.putIfAbsent(ds.id(), ds);
            }
            List<MapEnhancementDataset> unique = List.copyOf(index.values());
            return new CacheEntry(
                    new MapEnhancementCatalog(unique, etag),
                    Collections.unmodifiableMap(index),
                    etag,
                    nowMillis,
                    ttlMillis);
        }

        boolean fresh(long nowMillis) {
            return nowMillis - fetchedAtMillis < ttlMillis;
        }
    }

    private final boolean enabled;
    private final boolean remoteEnabled;
    private final String remoteUrl;
    private final long cacheTtlMillis;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private volatile CacheEntry cache;
    private volatile CacheEntry bundledCache;

    public MapEnhancementService(@Value("${reitti.map.enhancements.enabled:true}") boolean enabled,
                                 @Value("${reitti.map.enhancements.remote-enabled:true}") boolean remoteEnabled,
                                 @Value("${reitti.map.enhancements.remote-url:https://static.reitti.dev/map-enhancements.json}") String remoteUrl,
                                 @Value("${reitti.map.enhancements.cache-ttl-hours:6}") long cacheTtlHours,
                                 @Qualifier("mapEnhancementsRestTemplate") RestTemplate restTemplate,
                                 ObjectMapper objectMapper) {
        this.enabled = enabled;
        this.remoteEnabled = remoteEnabled;
        this.remoteUrl = remoteUrl;
        this.cacheTtlMillis = Math.max(0, cacheTtlHours) * TimeUnit.HOURS.toMillis(1);
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Returns the effective catalog. When the feature is disabled, returns the empty catalog
     * without touching disk or the network.
     */
    public MapEnhancementCatalog load() {
        if (!enabled) {
            return MapEnhancementCatalog.EMPTY;
        }
        return loadEntry().catalog();
    }

    public Optional<MapEnhancementDataset> findById(String datasetId) {
        if (!enabled || datasetId == null || !ID_PATTERN.matcher(datasetId).matches()) {
            return Optional.empty();
        }
        return Optional.ofNullable(loadEntry().byId().get(datasetId));
    }

    private CacheEntry loadEntry() {
        if (!remoteEnabled) {
            return loadBundledEntry();
        }
        long now = System.currentTimeMillis();
        CacheEntry current = this.cache;
        if (current != null && current.fresh(now)) {
            return current;
        }
        synchronized (this) {
            current = this.cache;
            if (current != null && current.fresh(System.currentTimeMillis())) {
                return current;
            }
            return fetchAndCache();
        }
    }

    private CacheEntry fetchAndCache() {
        long now = System.currentTimeMillis();
        CacheEntry previous = this.cache;

        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.set(HttpHeaders.USER_AGENT, USER_AGENT);
        if (previous != null && previous.etag() != null) {
            headers.setIfNoneMatch(List.of(previous.etag()));
        }

        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    remoteUrl, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            if (response.getStatusCode() == HttpStatus.NOT_MODIFIED && previous != null) {
                log.debug("Remote map-enhancements catalog unchanged (ETag {}), keeping cached copy", previous.etag());
                return updateCache(new CacheEntry(
                        previous.catalog(), previous.byId(), previous.etag(), now, cacheTtlMillis));
            }
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                List<MapEnhancementDataset> datasets = parseDatasets(response.getBody());
                String etag = response.getHeaders().getETag();
                log.debug("Loaded map-enhancements catalog ({} datasets) from {}", datasets.size(), remoteUrl);
                return updateCache(CacheEntry.of(datasets, etag, now, cacheTtlMillis));
            }
            throw new IllegalStateException("Unexpected response status " + response.getStatusCode());
        } catch (Exception e) {
            log.debug("Could not load remote map-enhancements catalog ({}), using {}",
                    e.getMessage(), previous != null ? "cached copy" : "bundled copy");
            if (previous != null) {
                return updateCache(new CacheEntry(
                        previous.catalog(), previous.byId(), previous.etag(), now, cacheTtlMillis));
            }
            CacheEntry bundled = loadBundledEntry();
            return updateCache(new CacheEntry(
                    bundled.catalog(), bundled.byId(), null, now, cacheTtlMillis));
        }
    }

    private CacheEntry loadBundledEntry() {
        CacheEntry existing = this.bundledCache;
        if (existing != null) {
            return existing;
        }
        try (InputStream input = new ClassPathResource(BUNDLED_RESOURCE).getInputStream()) {
            String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            List<MapEnhancementDataset> datasets = parseDatasets(json);
            CacheEntry loaded = CacheEntry.of(datasets, null, System.currentTimeMillis(), Long.MAX_VALUE);
            this.bundledCache = loaded;
            return loaded;
        } catch (Exception e) {
            log.warn("Could not read bundled {}", BUNDLED_RESOURCE, e);
            return CacheEntry.of(List.of(), null, System.currentTimeMillis(), 0);
        }
    }

    private List<MapEnhancementDataset> parseDatasets(String body) throws IOException {
        JsonNode root = objectMapper.readTree(body);
        if (root == null || !root.isObject() || !root.has("datasets")) {
            throw new IOException("Map enhancements catalog is missing 'datasets' array");
        }
        JsonNode datasetsNode = root.get("datasets");
        if (datasetsNode == null || !datasetsNode.isArray()) {
            throw new IOException("Map enhancements 'datasets' field is not an array");
        }
        List<MapEnhancementDataset> result = new ArrayList<>();
        for (JsonNode node : datasetsNode) {
            try {
                MapEnhancementDataset raw = objectMapper.treeToValue(node, MapEnhancementDataset.class);
                MapEnhancementDataset sanitized = sanitize(raw);
                if (sanitized != null) {
                    result.add(sanitized);
                }
            } catch (Exception e) {
                log.debug("Skipping malformed map-enhancements dataset entry: {}", e.getMessage());
            }
        }
        return result;
    }

    private CacheEntry updateCache(CacheEntry entry) {
        this.cache = entry;
        return entry;
    }

    private static MapEnhancementDataset sanitize(MapEnhancementDataset dataset) {
        if (dataset == null || dataset.id() == null || !ID_PATTERN.matcher(dataset.id()).matches()) {
            return null;
        }
        boolean isImagery = "imagery".equals(dataset.kind());
        boolean isBuildings3d = "buildings_3d".equals(dataset.kind());
        if (!isImagery && !isBuildings3d) {
            return null;
        }
        if (dataset.protocol() == null) {
            return null;
        }
        if (isImagery && !IMAGERY_PROTOCOLS.contains(dataset.protocol())) {
            return null;
        }
        if (isBuildings3d && !BUILDINGS_3D_PROTOCOLS.contains(dataset.protocol())) {
            return null;
        }
        String safeUrl = safeHttpUrl(dataset.url());
        if (safeUrl == null) {
            return null;
        }
        List<Double> bbox = sanitizeBbox(dataset.bbox());
        if (bbox == null) {
            return null;
        }
        if (dataset.effectiveMinZoom() < 0 || dataset.effectiveMaxZoom() > 24
                || dataset.effectiveMinZoom() > dataset.effectiveMaxZoom()) {
            return null;
        }
        String geometryType = dataset.geometryType();
        if (isBuildings3d && (geometryType == null || geometryType.isBlank())) {
            geometryType = "buildings";
        }
        String appearance = dataset.appearance();
        if (isBuildings3d) {
            if (appearance == null || appearance.isBlank()) {
                appearance = "untextured";
            } else if (!"textured".equals(appearance) && !"untextured".equals(appearance)) {
                return null;
            }
        } else if (appearance == null || appearance.isBlank()) {
            appearance = "textured";
        }
        List<String> modes = dataset.modes() == null ? List.of() : List.copyOf(dataset.modes());
        return new MapEnhancementDataset(
                dataset.id(),
                dataset.kind(),
                dataset.protocol(),
                safeUrl,
                bbox,
                dataset.coverage(),
                dataset.minZoom(),
                dataset.maxZoom(),
                dataset.tileSize(),
                dataset.format(),
                dataset.priority(),
                dataset.trueOrtho(),
                dataset.attribution(),
                dataset.proxy(),
                geometryType,
                appearance,
                modes,
                dataset.vertical(),
                sanitizeColor(dataset.color()));
    }

    private static RasterColor sanitizeColor(RasterColor color) {
        if (color == null) {
            return null;
        }
        Double sat = clampFinite(color.saturation(), -1.0, 1.0);
        Double con = clampFinite(color.contrast(), -1.0, 1.0);
        Double bMin = clampFinite(color.brightnessMin(), 0.0, 1.0);
        Double bMax = clampFinite(color.brightnessMax(), 0.0, 1.0);
        if (bMin != null && bMax != null && bMin > bMax) {
            return null;
        }
        if (sat == null && con == null && bMin == null && bMax == null) {
            return null;
        }
        return new RasterColor(sat, con, bMin, bMax);
    }

    private static Double clampFinite(Double value, double min, double max) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static List<Double> sanitizeBbox(List<Double> bbox) {
        if (bbox == null || bbox.size() != 4) {
            return null;
        }
        Double w = bbox.get(0);
        Double s = bbox.get(1);
        Double e = bbox.get(2);
        Double n = bbox.get(3);
        if (w == null || s == null || e == null || n == null) {
            return null;
        }
        if (!Double.isFinite(w) || !Double.isFinite(s) || !Double.isFinite(e) || !Double.isFinite(n)) {
            return null;
        }
        if (w < -180.0 || e > 180.0 || s < -90.0 || n > 90.0 || w > e || s > n) {
            return null;
        }
        return List.of(w, s, e, n);
    }

    private static String safeHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        // Template placeholders ({z},{x},{y},{s},{bbox-epsg-3857}) are rejected by java.net.URI,
        // so substitute neutral values purely for scheme/host validation.
        String probe = url
                .replace("{z}", "0")
                .replace("{x}", "0")
                .replace("{y}", "0")
                .replace("{s}", "a")
                .replace("{bbox-epsg-3857}", "0,0,0,0");
        try {
            URI uri = new URI(probe);
            if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && !uri.getHost().isBlank()) {
                return url;
            }
        } catch (Exception ignored) {
            // not a parseable absolute URL
        }
        return null;
    }
}
