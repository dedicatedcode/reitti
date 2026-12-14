DROP VIEW significant_places_current;

CREATE VIEW significant_places_current AS
SELECT sp.id,
       sp.user_id,
       COALESCE(u.name, os.name)                AS name,
       COALESCE(u.address, os.address)          AS address,
       COALESCE(u.city, os.city)                AS city,
       COALESCE(u.country_code, os.country_code) AS country_code,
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
       sp.history_synced_at
FROM significant_places sp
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

INSERT INTO significant_place_history (place_id, valid_from, valid_to, name, type, address, city, country_code, source)
SELECT DISTINCT ON (candidates.place_id)
       candidates.place_id,
       candidates.osm_from,
       candidates.osm_to,
       candidates.name,
       candidates.type,
       candidates.address,
       candidates.city,
       candidates.country_code,
       'USER'
FROM (SELECT o.place_id,
             current.osm_from,
             current.osm_to,
             COALESCE(o.name, current.osm_name)               AS name,
             COALESCE(o.category, current.osm_type)           AS type,
             COALESCE(o.address, current.osm_address)         AS address,
             COALESCE(o.city, current.osm_city)               AS city,
             COALESCE(o.country_code, current.osm_country_code) AS country_code
      FROM significant_places_overrides o
               JOIN LATERAL (
          SELECT h.valid_from     AS osm_from,
                 h.valid_to       AS osm_to,
                 h.name           AS osm_name,
                 h.type           AS osm_type,
                 h.address        AS osm_address,
                 h.city           AS osm_city,
                 h.country_code   AS osm_country_code
          FROM significant_place_history h
          WHERE h.place_id = o.place_id
            AND h.source = 'OSM'
            AND (h.valid_from IS NULL OR h.valid_from <= now())
            AND (h.valid_to IS NULL OR h.valid_to > now())
          ORDER BY h.valid_from DESC NULLS LAST
          LIMIT 1
          ) current ON TRUE
      WHERE o.place_id IS NOT NULL
        AND (o.name IS NOT NULL OR o.category IS NOT NULL)
        AND NOT EXISTS (SELECT 1
                        FROM significant_place_history u
                        WHERE u.place_id = o.place_id
                          AND u.source = 'USER'
                          AND TSTZRANGE(u.valid_from, u.valid_to) && TSTZRANGE(current.osm_from, current.osm_to))
     ) candidates
ORDER BY candidates.place_id, candidates.name IS NULL, candidates.name;
