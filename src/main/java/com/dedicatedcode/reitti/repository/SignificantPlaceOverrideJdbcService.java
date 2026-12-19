package com.dedicatedcode.reitti.repository;

import com.dedicatedcode.reitti.model.PlaceInformationOverride;
import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.GeoUtils;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

@Service
public class SignificantPlaceOverrideJdbcService {
    private final JdbcTemplate jdbcTemplate;
    private final PointReaderWriter pointReaderWriter;
    private final double matchRadiusMeters;

    public SignificantPlaceOverrideJdbcService(JdbcTemplate jdbcTemplate,
                                              PointReaderWriter pointReaderWriter,
                                              @Value("${reitti.processing.place-override-match-radius-meters}") double matchRadiusMeters) {
        this.jdbcTemplate = jdbcTemplate;
        this.pointReaderWriter = pointReaderWriter;
        this.matchRadiusMeters = matchRadiusMeters;
    }

    public Optional<PlaceInformationOverride> findByUserAndPoint(User user, GeoPoint point) {
        double meterInDegrees = GeoUtils.metersToDegreesAtPosition(matchRadiusMeters, point.latitude());
        String sql = """
                SELECT name, address, city, country_code, category, timezone, ST_AsText(polygon) as polygon
                FROM significant_places_overrides
                WHERE user_id = ?
                  AND ST_DWithin(
                        COALESCE(polygon, ST_Buffer(geom, ?)),
                        ST_GeomFromText(?, '4326'),
                        0
                    )
                ORDER BY polygon IS NOT NULL DESC, ST_Distance(geom, ST_GeomFromText(?, '4326')) LIMIT 1
                """;
        String pointWkt = pointReaderWriter.write(point);
        List<PlaceInformationOverride> override = jdbcTemplate.query(sql, (rs, rowNum) -> new PlaceInformationOverride(
                rs.getString("name"),
                rs.getString("address"),
                rs.getString("city"),
                rs.getString("country_code"),
                SignificantPlace.PlaceType.valueOf(rs.getString("category")),
                ZoneId.of(rs.getString("timezone")),
                pointReaderWriter.wktToPolygon(rs.getString("polygon"))
        ), user.getId(), meterInDegrees, pointWkt, pointWkt);
        return override.stream().findFirst();
    }

    public Optional<PlaceInformationOverride> findByUserAndPoint(User user, SignificantPlace place) {
        return findByUserAndPoint(user, new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid()));
    }

    @CacheEvict(cacheNames = "significant-places", key = "#place.id", condition = "#place.id != null")
    public void insertOverride(User user, SignificantPlace place) {
        insertOverride(user, place, place.getName(), place.getAddress(), place.getCity(), place.getCountryCode());
    }

    @CacheEvict(cacheNames = "significant-places", key = "#place.id", condition = "#place.id != null")
    public void insertPolygonOverride(User user, SignificantPlace place) {
        insertOverride(user, place, null, null, null, null);
    }

    @CacheEvict(cacheNames = "significant-places", key = "#place.id", condition = "#place.id != null")
    public void insertTypeOverride(User user, SignificantPlace place) {
        Optional<PlaceInformationOverride> existing = findByUserAndPoint(user, place);
        if (existing.isPresent()) {
            PlaceInformationOverride current = existing.get();
            insertOverride(user, place, current.name(), current.address(), current.city(), current.countryCode());
        } else {
            insertOverride(user, place, null, null, null, null);
        }
    }

    private void insertOverride(User user, SignificantPlace place, String name, String address, String city, String countryCode) {
        GeoPoint point = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        double meterInDegrees = GeoUtils.metersToDegreesAtPosition(matchRadiusMeters, place.getLatitudeCentroid());
        this.jdbcTemplate.update("DELETE FROM significant_places_overrides WHERE user_id = ? AND ST_DWithin(geom, ST_GeomFromText(?, '4326'), ?)", user.getId(), pointReaderWriter.write(point), meterInDegrees);

        String polygonWkt = this.pointReaderWriter.polygonToWkt(place.getPolygon());

        String sql = "INSERT INTO significant_places_overrides (user_id, place_id, geom, name, category, timezone, address, city, country_code, polygon) " +
                "VALUES (?, ?, ST_GeomFromText(?, '4326'), ?, ?, ?, ?, ?, ?, CASE WHEN ?::text IS NOT NULL THEN ST_GeomFromText(?, '4326')  END)";
        jdbcTemplate.update(sql, user.getId(), place.getId(), pointReaderWriter.write(point), name, place.getType().name(),
                place.getTimezone().getId(), address, city, countryCode, polygonWkt, polygonWkt);
    }

    @CacheEvict(cacheNames = "significant-places", key = "#place.id", condition = "#place.id != null")
    public void attachToPlace(User user, SignificantPlace place) {
        if (place.getId() == null || place.getLatitudeCentroid() == null || place.getLongitudeCentroid() == null) {
            return;
        }
        GeoPoint point = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        double meterInDegrees = GeoUtils.metersToDegreesAtPosition(matchRadiusMeters, place.getLatitudeCentroid());
        this.jdbcTemplate.update("""
                        UPDATE significant_places_overrides SET place_id = ?
                        WHERE user_id = ? AND place_id IS NULL
                          AND ST_DWithin(geom, ST_GeomFromText(?, '4326'), ?)
                        """,
                place.getId(), user.getId(), pointReaderWriter.write(point), meterInDegrees);
    }

    public void clear(User user, SignificantPlace place) {
        GeoPoint point = new GeoPoint(place.getLatitudeCentroid(), place.getLongitudeCentroid());
        double meterInDegrees = GeoUtils.metersToDegreesAtPosition(matchRadiusMeters, place.getLatitudeCentroid());
        this.jdbcTemplate.update("DELETE FROM significant_places_overrides WHERE user_id = ? AND ST_DWithin(geom, ST_GeomFromText(?, '4326'), ?)", user.getId(), pointReaderWriter.write(point), meterInDegrees);
    }

    @CacheEvict(cacheNames = "significant-places", allEntries = true)
    public void deleteForUser(User user) {
        this.jdbcTemplate.update("DELETE FROM significant_places_overrides WHERE user_id = ?", user.getId());
    }
}
