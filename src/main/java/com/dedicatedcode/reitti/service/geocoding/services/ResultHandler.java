package com.dedicatedcode.reitti.service.geocoding.services;

import com.dedicatedcode.reitti.model.geo.GeoPoint;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.geocoding.GeocoderType;
import com.dedicatedcode.reitti.service.geocoding.GeocodeResult;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public interface ResultHandler {
    boolean canHandle(GeocoderType type);

    List<GeocodeResult> handle(JsonNode root);

    default List<GeoPoint> extractBoundary(JsonNode boundaryNode) {
        if (boundaryNode == null || !boundaryNode.isObject()) {
            return null;
        }
        String type = boundaryNode.path("type").asString("");
        JsonNode coordinates = boundaryNode.path("coordinates");
        if ("Polygon".equals(type) && coordinates.isArray() && !coordinates.isEmpty()) {
            return toPoints(coordinates.get(0));
        }
        if ("MultiPolygon".equals(type) && coordinates.isArray() && !coordinates.isEmpty() && coordinates.get(0).isArray() && !coordinates.get(0).isEmpty()) {
            return toPoints(coordinates.get(0).get(0));
        }
        return null;
    }

    private List<GeoPoint> toPoints(JsonNode ring) {
        List<GeoPoint> points = new ArrayList<>();
        for (JsonNode coordinate : ring) {
            if (!coordinate.isArray() || coordinate.size() < 2) {
                continue;
            }
            points.add(new GeoPoint(coordinate.get(1).asDouble(), coordinate.get(0).asDouble()));
        }
        if (points.size() >= 2) {
            GeoPoint first = points.getFirst();
            GeoPoint last = points.getLast();
            if (Math.abs(first.latitude() - last.latitude()) < 1e-9 && Math.abs(first.longitude() - last.longitude()) < 1e-9) {
                points.removeLast();
            }
        }
        return points.size() < 3 ? Collections.emptyList() : Collections.unmodifiableList(points);
    }

    default GeocodeResult createGeoCodeResult(String label, String street, String houseNumber, String postcode, String city, String district, String countryCode, String placeTypeValue, String subtypeValue) {
        if (label.isEmpty() && !street.isEmpty()) {
            label = street;
        }
        return new GeocodeResult(
                    label,
                    street,
                    houseNumber,
                    city,
                    postcode,
                    district,
                    countryCode != null ? countryCode.toLowerCase() : null,
                    determinePlaceType(placeTypeValue, subtypeValue));
    }

    default SignificantPlace.PlaceType determinePlaceType(String osmValue, String subtype) {
        String valueToCheck = (subtype != null && !subtype.isBlank()) ? subtype : osmValue;
        if (valueToCheck == null) {
            return SignificantPlace.PlaceType.OTHER;
        }

        return switch (valueToCheck) {
            case "office", "commercial", "industrial", "warehouse", "retail" -> SignificantPlace.PlaceType.WORK;
            case "restaurant", "fast_food", "food_court" -> SignificantPlace.PlaceType.RESTAURANT;
            case "cafe", "bar", "pub" -> SignificantPlace.PlaceType.CAFE;
            case "shop", "supermarket", "mall", "marketplace", "department_store", "convenience" -> SignificantPlace.PlaceType.SHOP;
            case "hospital", "clinic", "doctors", "dentist", "veterinary" -> SignificantPlace.PlaceType.HOSPITAL;
            case "pharmacy" -> SignificantPlace.PlaceType.PHARMACY;
            case "school", "university", "college", "kindergarten" -> SignificantPlace.PlaceType.SCHOOL;
            case "library" -> SignificantPlace.PlaceType.LIBRARY;
            case "gym", "fitness_centre", "sports_centre", "swimming_pool", "stadium" -> SignificantPlace.PlaceType.GYM;
            case "cinema", "theatre" -> SignificantPlace.PlaceType.CINEMA;
            case "park", "garden", "nature_reserve", "beach", "playground" -> SignificantPlace.PlaceType.PARK;
            case "fuel", "charging_station" -> SignificantPlace.PlaceType.GAS_STATION;
            case "bank", "atm", "bureau_de_change" -> SignificantPlace.PlaceType.BANK;
            case "place_of_worship", "church", "mosque", "synagogue", "temple" -> SignificantPlace.PlaceType.CHURCH;
            case "bus_stop", "bus_station", "railway_station", "subway_entrance", "tram_stop" -> SignificantPlace.PlaceType.TRAIN_STATION;
            case "airport", "terminal" -> SignificantPlace.PlaceType.AIRPORT;
            case "hotel", "motel", "guest_house" -> SignificantPlace.PlaceType.HOTEL;
            default -> SignificantPlace.PlaceType.OTHER;
        };
    }
}
