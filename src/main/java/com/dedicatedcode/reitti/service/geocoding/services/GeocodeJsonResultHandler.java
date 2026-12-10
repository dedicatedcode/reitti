package com.dedicatedcode.reitti.service.geocoding.services;

import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class GeocodeJsonResultHandler implements ResultHandler {
    @Override
    public boolean canHandle(GeocoderType type) {
        return type == GeocoderType.GEOCODE_JSON || type == GeocoderType.NOMINATIM;
    }

    @Override
    public List<GeocodeResult> handle(JsonNode root) {
        JsonNode features = root.path("features");
        if (features.isMissingNode() || features.isEmpty()) return Collections.emptyList();

        List<GeocodeResult> results = new ArrayList<>();
        for (JsonNode feature : features) {
            JsonNode geocoding = feature.path("properties").path("geocoding");
            String name = geocoding.path("name").asText("");
            String street = geocoding.path("street").asText("");
            String houseNumber = geocoding.path("housenumber").asText("");
            String address = (street + " " + houseNumber).trim();
            String locality = geocoding.path("locality").asText("");
            String district = geocoding.path("district").asText("");
            String city = geocoding.path("city").asText("");
            String label;
            if (!name.isEmpty()) {
                label = name;
            } else if (!address.isEmpty()) {
                label = address;
            } else if (!locality.isEmpty()) {
                label = locality;
            } else if (!district.isEmpty()) {
                label = district;
            } else if (!city.isEmpty()) {
                label = city;
            } else {
                label = geocoding.path("label").asText();
            }

            GeocodeResult geoCodeResult = createGeoCodeResult(
                    label,
                    street.trim(),
                    houseNumber.trim(),
                    geocoding.path("postcode").asText(""),
                    geocoding.path("city").asText(),
                    geocoding.path("district").asText(),
                    geocoding.path("country_code").asText(),
                    geocoding.path("type").asText(),
                    null
            );
            if (geoCodeResult != null) {
                results.add(geoCodeResult);
            }
        }
        return results;
    }
}
