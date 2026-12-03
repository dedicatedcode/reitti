DROP VIEW significant_places_current;

CREATE VIEW significant_places_current AS
SELECT sp.id,
       sp.user_id,
       COALESCE(u.name, os.name)                AS name,
       COALESCE(u.address, os.address)          AS address,
       COALESCE(u.city, os.city)                AS city,
       COALESCE(u.country_code, os.country_code) AS country_code,
       COALESCE(u.type, os.type, sp.type)       AS type,
       sp.latitude_centroid,
       sp.longitude_centroid,
       sp.geom,
       sp.polygon,
       sp.timezone,
       sp.geocoded,
       sp.version,
       sp.osm_type,
       sp.osm_id,
       sp.osm_version,
       sp.history_status,
       sp.history_truncated,
       sp.history_synced_at
FROM significant_places sp
         LEFT JOIN LATERAL (
    SELECT h.name, h.address, h.city, h.country_code, h.type
    FROM significant_place_history h
    WHERE h.place_id = sp.id
      AND h.source = 'OSM'
      AND (h.valid_from IS NULL OR h.valid_from <= now())
      AND (h.valid_to IS NULL OR h.valid_to > now())
    ORDER BY h.valid_from DESC NULLS LAST
    LIMIT 1
    ) os ON TRUE
         LEFT JOIN LATERAL (
    SELECT h.name, h.address, h.city, h.country_code, h.type
    FROM significant_place_history h
    WHERE h.place_id = sp.id
      AND h.source = 'USER'
      AND (h.valid_from IS NULL OR h.valid_from <= now())
      AND (h.valid_to IS NULL OR h.valid_to > now())
    ORDER BY h.valid_from DESC NULLS LAST
    LIMIT 1
    ) u ON TRUE;
