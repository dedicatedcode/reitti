ALTER TABLE significant_place_history ADD COLUMN type VARCHAR(50);

CREATE OR REPLACE VIEW significant_places_current AS
SELECT sp.id,
       sp.user_id,
       COALESCE(o.name, u.name, os.name)                       AS name,
       COALESCE(o.address, u.address, os.address)              AS address,
       COALESCE(o.city, u.city, os.city)                       AS city,
       COALESCE(o.country_code, u.country_code, os.country_code) AS country_code,
       (o.name IS NOT NULL)                        AS name_overridden,
       sp.type,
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
       sp.history_synced_at,
       (o.category IS NOT NULL)                    AS category_overridden
FROM significant_places sp
         LEFT JOIN LATERAL (
    SELECT o.name, o.address, o.city, o.country_code, o.category
    FROM significant_places_overrides o
    WHERE o.place_id = sp.id
    ORDER BY o.name NULLS LAST
    LIMIT 1
    ) o ON TRUE
         LEFT JOIN LATERAL (
    SELECT h.name, h.address, h.city, h.country_code
    FROM significant_place_history h
    WHERE h.place_id = sp.id
      AND h.source = 'OSM'
      AND (h.valid_from IS NULL OR h.valid_from <= now())
      AND (h.valid_to IS NULL OR h.valid_to > now())
    ORDER BY h.valid_from DESC NULLS LAST
    LIMIT 1
    ) os ON TRUE
         LEFT JOIN LATERAL (
    SELECT h.name, h.address, h.city, h.country_code
    FROM significant_place_history h
    WHERE h.place_id = sp.id
      AND h.source = 'USER'
      AND (h.valid_from IS NULL OR h.valid_from <= now())
      AND (h.valid_to IS NULL OR h.valid_to > now())
    ORDER BY h.valid_from DESC NULLS LAST
    LIMIT 1
    ) u ON TRUE;
