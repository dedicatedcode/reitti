package com.dedicatedcode.reitti.service.geocoding.services;

import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import com.dedicatedcode.reitti.service.geocoding.history.PlaceHistoryConsolidator;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class PaikkaResultHandler implements ResultHandler{
    private static final double DISTANCE_BUCKET_KM = 0.03;

    @Override
    public boolean canHandle(GeocoderType type) {
        return type == GeocoderType.PAIKKA;
    }

    @Override
    public List<GeocodeResult> handle(JsonNode root) {
        JsonNode resultsNode = root.path("results");
        if (!resultsNode.isArray() || resultsNode.isEmpty()) return Collections.emptyList();

        List<JsonNode> resultList = new ArrayList<>();
        resultsNode.forEach(resultList::add);

        boolean historySupported = root.path("metadata").path("historyEnabled").asBoolean(false);
        GeoPoint queryPoint = extractQueryPoint(root);

        List<JsonNode> results = resultList.stream()
                .sorted(Comparator.comparing(this::hasValidName, Comparator.reverseOrder())
                             .thenComparingInt(this::distanceBucket)
                             .thenComparing((JsonNode n) -> containsPoint(n, queryPoint), Comparator.reverseOrder())
                             .thenComparing(this::hasAddress, Comparator.reverseOrder())
                             .thenComparingInt((JsonNode n) -> getPaikkaTypePriority(n.path("type").asText()))
                             .thenComparingDouble(n -> n.path("distance_km").asDouble()))
                .toList();

       return results.stream().map(best -> {
            String label = best.path("display_name").asText("");
            if (!StringUtils.hasText(label) || label.equals("null")) label = best.path("names").path("default").asText("");

            JsonNode addr = best.path("address");
            String street = addr.path("street").asText("");
            String houseNumber = addr.path("house_number").asText("");
            String postcode = addr.path("postcode").asText("");
            String city = addr.path("city").asText("");

            String district = "";
            String countryCode = "";
            for (JsonNode level : best.path("hierarchy")) {
                if (level.path("level").asInt() == 10) district = level.path("name").asText();
                if (level.path("level").asInt() == 2) {
                    String code = level.path("country_code").asText("");
                    if (StringUtils.hasText(code)) {
                        countryCode = code;
                    }
                }
            }

            GeocodeResult result = createGeoCodeResult(
                    label,
                    street.trim(),
                    houseNumber,
                    postcode,
                    city,
                    district,
                    countryCode,
                    best.path("type").asText(),
                    best.path("subtype").asText()
            );

            return result.withLocation(best.path("lat").asDouble(), best.path("lon").asDouble())
                    .withBoundary(extractBoundary(best.path("boundary")))
                    .withHistory(
                            readIdentity(best),
                            PlaceHistoryConsolidator.consolidate(readHistory(best, label)),
                            historySupported,
                            best.path("history_truncated").asBoolean(false));
        }).filter(Objects::nonNull).toList();
    }

    private SignificantPlace.PlaceIdentity readIdentity(JsonNode node) {
        String osmType = node.path("osm_type").asText("");
        long osmId = node.path("id").asLong(0);
        if (!StringUtils.hasText(osmType) || osmId <= 0) {
            return null;
        }
        return new SignificantPlace.PlaceIdentity(osmType, osmId, latestVersion(node.path("history")));
    }

    private Long latestVersion(JsonNode history) {
        Long version = null;
        for (JsonNode entry : history) {
            long value = entry.path("version").asLong(0);
            if (value > 0 && (version == null || value > version)) {
                version = value;
            }
        }
        return version;
    }

    private List<PlaceHistoryEntry> readHistory(JsonNode node, String fallbackLabel) {
        JsonNode history = node.path("history");
        if (!history.isArray() || history.isEmpty()) {
            return List.of();
        }
        List<PlaceHistoryEntry> entries = new ArrayList<>(history.size());
        for (JsonNode entry : history) {
            JsonNode address = entry.path("address");
            String country = address.path("country").asText("");
            String name = readName(entry.path("names"));
            if (!StringUtils.hasText(name)) {
                name = readStreetLine(address);
            }
            if (!StringUtils.hasText(name) && StringUtils.hasText(fallbackLabel)) {
                name = fallbackLabel;
            }
            entries.add(new PlaceHistoryEntry(
                    null,
                    null,
                    readInstant(entry.path("valid_from")),
                    readInstant(entry.path("valid_to")),
                    name,
                    determinePlaceType(entry.path("type").asText(null), entry.path("subtype").asText(null)),
                    readAddress(address),
                    address.path("city").asText(null),
                    StringUtils.hasText(country) ? country.toLowerCase(Locale.ROOT) : null,
                    entry.path("subtype").asText(null),
                    PlaceHistoryEntry.Source.OSM,
                    entry.path("version").asLong(0) > 0 ? entry.path("version").asLong() : null,
                    1L));
        }
        return entries;
    }

    private String readStreetLine(JsonNode address) {
        if (!address.isObject()) {
            return null;
        }
        String street = address.path("street").asText("").trim();
        String houseNumber = address.path("house_number").asText("").trim();
        String streetLine = (street + " " + houseNumber).trim();
        return streetLine.isEmpty() ? null : streetLine;
    }

    private Instant readInstant(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText("");
        if (!StringUtils.hasText(value) || "null".equals(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String readName(JsonNode names) {
        if (!names.isObject()) {
            return null;
        }
        String defaultName = names.path("default").asText("");
        if (StringUtils.hasText(defaultName)) {
            return defaultName;
        }
        for (Map.Entry<String, JsonNode> field : names.properties()) {
            String value = field.getValue().asText("");
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String readAddress(JsonNode address) {
        if (!address.isObject()) {
            return null;
        }
        String street = address.path("street").asText("").trim();
        String houseNumber = address.path("house_number").asText("").trim();
        String postcode = address.path("postcode").asText("").trim();
        String city = address.path("city").asText("").trim();

        List<String> parts = new ArrayList<>();
        String streetLine = (street + " " + houseNumber).trim();
        if (!streetLine.isEmpty()) {
            parts.add(streetLine);
        }
        String cityLine = (postcode + " " + city).trim();
        if (!cityLine.isEmpty()) {
            parts.add(cityLine);
        }
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private boolean hasValidName(JsonNode node) {
        String displayName = node.path("display_name").asText("");
        if (StringUtils.hasText(displayName) && !displayName.equals("null")) {
            return true;
        }
        String defaultName = node.path("names").path("default").asText("");
        return StringUtils.hasText(defaultName) && !defaultName.equals("null");
    }

    private boolean hasAddress(JsonNode node) {
        JsonNode addr = node.path("address");
        return !addr.isMissingNode() && !addr.isNull() &&
                (StringUtils.hasText(addr.path("street").asText()) ||
                        StringUtils.hasText(addr.path("city").asText()));
    }

    private int distanceBucket(JsonNode node) {
        double distanceKm = node.path("distance_km").asDouble(Double.MAX_VALUE);
        return (int) Math.floor(Math.max(0.0, distanceKm) / DISTANCE_BUCKET_KM);
    }

    private GeoPoint extractQueryPoint(JsonNode root) {
        JsonNode query = root.path("query");
        if (query.path("lat").isNumber() && query.path("lon").isNumber()) {
            return new GeoPoint(query.path("lat").asDouble(), query.path("lon").asDouble());
        }
        return null;
    }

    private boolean containsPoint(JsonNode node, GeoPoint point) {
        if (point == null) {
            return false;
        }
        List<GeoPoint> polygon = extractBoundary(node.path("boundary"));
        if (polygon == null || polygon.size() < 3) {
            return false;
        }
        boolean inside = false;
        double lat = point.latitude();
        double lon = point.longitude();
        for (int i = 0, j = polygon.size() - 1; i < polygon.size(); j = i++) {
            double yi = polygon.get(i).latitude();
            double xi = polygon.get(i).longitude();
            double yj = polygon.get(j).latitude();
            double xj = polygon.get(j).longitude();
            boolean intersects = ((yi > lat) != (yj > lat))
                    && (lon < (xj - xi) * (lat - yi) / (yj - yi) + xi);
            if (intersects) {
                inside = !inside;
            }
        }
        return inside;
    }

    private int getPaikkaTypePriority(String type) {
        return switch (type) {
            case "amenity", "shop", "tourism", "healthcare", "leisure", "office", "craft", "sport" -> 1;
            case "place" -> 3;
            case "building" -> 4;
            default -> 10;
        };
    }
}
