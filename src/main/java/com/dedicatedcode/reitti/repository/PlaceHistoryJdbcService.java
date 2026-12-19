package com.dedicatedcode.reitti.repository;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class PlaceHistoryJdbcService {

    private static final String SELECT = """
            SELECT h.id, h.place_id, h.valid_from, h.valid_to, h.name, h.type, h.address, h.city,
                   h.country_code, h.osm_subtype, h.source, h.osm_version, h.version
            FROM significant_place_history h
            """;

    private final JdbcTemplate jdbcTemplate;
    private final RowMapper<PlaceHistoryEntry> rowMapper;

    public PlaceHistoryJdbcService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.rowMapper = (rs, _) -> new PlaceHistoryEntry(
                rs.getLong("id"),
                rs.getLong("place_id"),
                toInstant(rs.getTimestamp("valid_from")),
                toInstant(rs.getTimestamp("valid_to")),
                rs.getString("name"),
                rs.getString("type") != null ? SignificantPlace.PlaceType.valueOf(rs.getString("type")) : null,
                rs.getString("address"),
                rs.getString("city"),
                rs.getString("country_code"),
                rs.getString("osm_subtype"),
                PlaceHistoryEntry.Source.valueOf(rs.getString("source")),
                rs.getObject("osm_version", Long.class),
                rs.getLong("version"));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp != null ? timestamp.toInstant() : null;
    }

    @Transactional(readOnly = true)
    public List<PlaceHistoryEntry> findByPlace(Long placeId) {
        return jdbcTemplate.query(SELECT + " WHERE h.place_id = ? ORDER BY h.source DESC, h.valid_from ASC NULLS FIRST",
                rowMapper, placeId);
    }

    @Transactional(readOnly = true)
    public Optional<PlaceHistoryEntry> findEffectiveAt(Long placeId, Instant at) {
        Timestamp reference = Timestamp.from(at);
        List<PlaceHistoryEntry> results = jdbcTemplate.query(SELECT + """
                         WHERE h.place_id = ?
                           AND (h.valid_from IS NULL OR h.valid_from <= ?)
                           AND (h.valid_to IS NULL OR h.valid_to > ?)
                         ORDER BY (h.source = 'USER') DESC, h.valid_from DESC NULLS LAST
                         LIMIT 1
                        """,
                rowMapper, placeId, reference, reference);
        return results.stream().findFirst();
    }

    @Transactional(readOnly = true)
    public int countByPlace(Long placeId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM significant_place_history WHERE place_id = ?", Integer.class, placeId);
        return count != null ? count : 0;
    }

    @Transactional(readOnly = true)
    public Optional<PlaceHistoryEntry> findCurrentOsmEntry(Long placeId) {
        List<PlaceHistoryEntry> results = jdbcTemplate.query(SELECT + """
                        WHERE h.place_id = ? AND h.source = 'OSM'
                        ORDER BY h.valid_from DESC NULLS LAST
                        LIMIT 1
                        """, rowMapper, placeId);
        return results.stream().findFirst();
    }

    @CacheEvict(cacheNames = "significant-places", key = "#entry.placeId()", condition = "#entry.placeId() != null")
    public PlaceHistoryEntry insert(PlaceHistoryEntry entry) {
        Long id = jdbcTemplate.queryForObject("""
                        INSERT INTO significant_place_history
                            (place_id, valid_from, valid_to, name, type, address, city, country_code, osm_subtype, source, osm_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        RETURNING id
                        """,
                Long.class,
                entry.placeId(),
                toTimestamp(entry.validFrom()),
                toTimestamp(entry.validTo()),
                entry.name(),
                entry.type() != null ? entry.type().name() : null,
                entry.address(),
                entry.city(),
                entry.countryCode(),
                entry.osmSubtype(),
                entry.source().name(),
                entry.osmVersion());
        return entry.withId(id);
    }

    @CacheEvict(cacheNames = "significant-places", key = "#placeId")
    public void replaceOsmEntries(Long placeId, List<PlaceHistoryEntry> entries) {
        jdbcTemplate.update("DELETE FROM significant_place_history WHERE place_id = ? AND source = 'OSM'", placeId);
        for (PlaceHistoryEntry entry : entries) {
            insert(entry.withPlaceId(placeId));
        }
    }

    @CacheEvict(cacheNames = "significant-places", key = "#entry.placeId()", condition = "#entry.placeId() != null")
    public void updateUserEntry(PlaceHistoryEntry entry) {
        int updated = jdbcTemplate.update("""
                        UPDATE significant_place_history
                        SET name = ?, type = ?, address = ?, city = ?, country_code = ?, osm_subtype = ?,
                            updated_at = now(), version = version + 1
                        WHERE id = ? AND source = 'USER'
                        """,
                entry.name(),
                entry.type() != null ? entry.type().name() : null,
                entry.address(),
                entry.city(),
                entry.countryCode(),
                entry.osmSubtype(),
                entry.id());
        if (updated == 0) {
            throw new IllegalStateException("Place history entry [" + entry.id() + "] not found or not editable");
        }
    }

    @CacheEvict(cacheNames = "significant-places", key = "#placeId")
    public void deleteUserEntry(Long id, Long placeId) {
        jdbcTemplate.update("DELETE FROM significant_place_history WHERE id = ? AND place_id = ? AND source = 'USER'", id, placeId);
    }

    @CacheEvict(cacheNames = "significant-places", key = "#placeId")
    public void deleteUserEntries(Long placeId) {
        jdbcTemplate.update("DELETE FROM significant_place_history WHERE place_id = ? AND source = 'USER'", placeId);
    }

    @CacheEvict(cacheNames = "significant-places", key = "#placeId")
    public void deleteOsmEntries(Long placeId) {
        jdbcTemplate.update("DELETE FROM significant_place_history WHERE place_id = ? AND source = 'OSM'", placeId);
    }

    @CacheEvict(cacheNames = "significant-places", allEntries = true)
    public void deleteAllForUser(User user) {
        jdbcTemplate.update("""
                DELETE FROM significant_place_history
                WHERE place_id IN (SELECT id FROM significant_places WHERE user_id = ?)
                """, user.getId());
    }

    @CacheEvict(cacheNames = "significant-places", key = "#placeId")
    public void replaceCurrentOsmValues(Long placeId, String name, String address, String city, String countryCode) {
        List<PlaceHistoryEntry> entries = jdbcTemplate.query(SELECT + """
                        WHERE h.place_id = ? AND h.source = 'OSM'
                        ORDER BY h.valid_from DESC NULLS LAST
                        LIMIT 1
                        """, rowMapper, placeId);
        if (entries.isEmpty()) {
            insert(new PlaceHistoryEntry(null, placeId, null, null, name, null, address, city, countryCode, null,
                    PlaceHistoryEntry.Source.OSM, null, 1L));
            return;
        }
        jdbcTemplate.update("""
                        UPDATE significant_place_history
                        SET name = ?, address = ?, city = ?, country_code = ?, updated_at = now(), version = version + 1
                        WHERE id = ?
                        """, name, address, city, countryCode, entries.getFirst().id());
    }

    @Transactional(readOnly = true)
    public boolean hasUserEntryOverlapping(Long placeId, Instant validFrom, Instant validTo, Long excludeId) {
        Integer count = jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM significant_place_history
                        WHERE place_id = ? AND source = 'USER' AND id <> COALESCE(?, -1)
                          AND TSTZRANGE(valid_from, valid_to) && TSTZRANGE(?, ?)
                        """,
                Integer.class, placeId, excludeId, toTimestamp(validFrom), toTimestamp(validTo));
        return count != null && count > 0;
    }

    private static Timestamp toTimestamp(Instant instant) {
        return instant != null ? Timestamp.from(instant) : null;
    }
}
