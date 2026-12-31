UPDATE user_map_styles
SET style_json = (
    SELECT jsonb_set(
        style_json::jsonb,
        '{layers}',
        (
            SELECT jsonb_agg(
                CASE
                    WHEN layer->>'id' = 'terrain-hillshade' AND layer->>'type' = 'hillshade' THEN
                        jsonb_set(
                            layer,
                            '{paint}',
                            COALESCE(layer->'paint', '{}'::jsonb) || jsonb_build_object(
                                'hillshade-exaggeration', 0.38,
                                'hillshade-highlight-color', jsonb_build_array('rgba(255, 255, 255, 0.22)'),
                                'hillshade-shadow-color', jsonb_build_array('rgba(70, 76, 86, 0.42)')
                            )
                        )
                    ELSE layer
                END
            )
            FROM jsonb_array_elements(style_json::jsonb->'layers') AS layer
        )
    )::text
),
    updated_at = CURRENT_TIMESTAMP,
    version = version + 1
WHERE default_style = TRUE
  AND style_json IS NOT NULL
  AND style_json::jsonb ? 'layers';
