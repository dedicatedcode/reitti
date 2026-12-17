package com.dedicatedcode.reitti.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Loads the supporters page data from a static file hosted on the project domain so that
 * corrections like a name typo can ship without a release. The bundled copy of the file is kept
 * inside the JAR as a fallback and is used whenever remote fetching is disabled, fails or the
 * remote payload cannot be validated.
 */
@Service
public class SupportersService {
    private static final Logger log = LoggerFactory.getLogger(SupportersService.class);
    private static final String BUNDLED_RESOURCE = "supporters.json";
    private static final String USER_AGENT = "Reitti/1.0 (+https://github.com/dedicatedcode/reitti; contact: reitti@dedicatedcode.com)";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SupporterLink(String label, String url) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Supporter(
            String name,
            String initials,
            String since,
            String tier,
            List<Double> location,
            String city,
            String country,
            String note,
            String avatarUrl,
            String github,
            List<SupporterLink> links) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SupportersData(List<Supporter> supporters, List<Supporter> contributors) {
        public static final SupportersData EMPTY = new SupportersData(List.of(), List.of());
    }

    private record CacheEntry(SupportersData data, String etag, long fetchedAtMillis, long ttlMillis) {
        boolean fresh(long nowMillis) {
            return nowMillis - fetchedAtMillis < ttlMillis;
        }
    }

    private final boolean remoteEnabled;
    private final String remoteUrl;
    private final long cacheTtlMillis;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private volatile CacheEntry cache;

    public SupportersService(@Value("${reitti.supporters.remote-enabled:true}") boolean remoteEnabled,
                             @Value("${reitti.supporters.remote-url:https://static.reitti.dev/supporters.json}") String remoteUrl,
                             @Value("${reitti.supporters.cache-ttl-hours:6}") long cacheTtlHours,
                             @Qualifier("supportersRestTemplate") RestTemplate restTemplate,
                             ObjectMapper objectMapper) {
        this.remoteEnabled = remoteEnabled;
        this.remoteUrl = remoteUrl;
        this.cacheTtlMillis = Math.max(0, cacheTtlHours) * TimeUnit.HOURS.toMillis(1);
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    public SupportersData load() {
        if (!remoteEnabled) {
            log.debug("Remote supporters file disabled, using bundled copy");
            return loadBundled();
        }
        long now = System.currentTimeMillis();
        CacheEntry current = this.cache;
        if (current != null && current.fresh(now)) {
            return current.data;
        }
        synchronized (this) {
            current = this.cache;
            if (current != null && current.fresh(System.currentTimeMillis())) {
                return current.data;
            }
            return fetchAndCache().data();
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
                log.debug("Remote supporters file unchanged (ETag {}), keeping cached copy", previous.etag());
                return updateCache(new CacheEntry(previous.data(), previous.etag(), now, cacheTtlMillis));
            }
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                SupportersData data = sanitize(objectMapper.readValue(response.getBody(), SupportersData.class));
                String etag = response.getHeaders().getETag();
                log.debug("Loaded supporters data from {}", remoteUrl);
                return updateCache(new CacheEntry(data, etag, now, cacheTtlMillis));
            }
            throw new IllegalStateException("Unexpected response status " + response.getStatusCode());
        } catch (Exception e) {
            log.debug("Could not load remote supporters file ({}), using {}",
                      e.getMessage(), previous != null ? "cached copy" : "bundled copy");
            if (previous != null) {
                return previous;
            }
            return updateCache(new CacheEntry(loadBundled(), null, now, cacheTtlMillis));
        }
    }

    private CacheEntry updateCache(CacheEntry entry) {
        this.cache = entry;
        return entry;
    }

    private SupportersData loadBundled() {
        try (InputStream input = new ClassPathResource(BUNDLED_RESOURCE).getInputStream()) {
            return sanitize(objectMapper.readValue(input, SupportersData.class));
        } catch (Exception e) {
            log.warn("Could not read bundled {}", BUNDLED_RESOURCE, e);
            return SupportersData.EMPTY;
        }
    }

    private static SupportersData sanitize(SupportersData data) {
        if (data == null) {
            return SupportersData.EMPTY;
        }
        return new SupportersData(
                data.supporters().stream().filter(Objects::nonNull).map(SupportersService::sanitize).toList(),
                data.contributors().stream().filter(Objects::nonNull).map(SupportersService::sanitize).toList());
    }

    private static Supporter sanitize(Supporter supporter) {
        List<SupporterLink> links = supporter.links() == null ? List.of()
                : supporter.links().stream()
                .filter(Objects::nonNull)
                .map(link -> {
                    String url = safeHttpUrl(link.url());
                    return url == null ? null : new SupporterLink(link.label(), url);
                })
                .filter(Objects::nonNull)
                .toList();
        return new Supporter(supporter.name(), supporter.initials(), supporter.since(), supporter.tier(),
                             supporter.location(), supporter.city(), supporter.country(), supporter.note(),
                             safeHttpUrl(supporter.avatarUrl()), supporter.github(), links);
    }

    private static String safeHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI uri = new URI(url);
            if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) {
                return url;
            }
        } catch (Exception e) {
            // not a parseable absolute URL
        }
        return null;
    }
}
