package com.dedicatedcode.reitti.model.geo;

import java.io.Serializable;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

public class SignificantPlace implements Serializable {

    private final Long id;
    private final String name;
    private final String address;
    private final String city;
    private final String countryCode;
    private final Double latitudeCentroid;
    private final Double longitudeCentroid;
    private final List<GeoPoint> polygon;
    private final PlaceType type;
    private final ZoneId timezone;
    private final boolean geocoded;
    private final Long version;
    private final PlaceIdentity identity;
    private final HistoryStatus historyStatus;
    private final boolean historyTruncated;
    private final Instant historySyncedAt;
    private final boolean nameOverridden;
    private final boolean categoryOverridden;

    public static SignificantPlace create(Double latitude, Double longitude) {
        return new SignificantPlace(null, null, null, null, null, latitude, longitude, null, PlaceType.OTHER, ZoneId.systemDefault(), false, 1L);
    }

    public SignificantPlace(Long id,
                            String name,
                            String address,
                            String city,
                            String countryCode,
                            Double latitudeCentroid,
                            Double longitudeCentroid, List<GeoPoint> polygon,
                            PlaceType type, ZoneId timezone,
                            boolean geocoded,
                            Long version) {
        this(id, name, address, city, countryCode, latitudeCentroid, longitudeCentroid, polygon, type, timezone,
                geocoded, version, null, HistoryStatus.NONE, false, null, false, false);
    }

    public SignificantPlace(Long id,
                            String name,
                            String address,
                            String city,
                            String countryCode,
                            Double latitudeCentroid,
                            Double longitudeCentroid, List<GeoPoint> polygon,
                            PlaceType type, ZoneId timezone,
                            boolean geocoded,
                            Long version,
                            PlaceIdentity identity,
                            HistoryStatus historyStatus,
                            boolean historyTruncated,
                            Instant historySyncedAt,
                            boolean nameOverridden,
                            boolean categoryOverridden) {
        this.id = id;
        this.name = name;
        this.address = address;
        this.city = city;
        this.countryCode = countryCode;
        this.latitudeCentroid = latitudeCentroid;
        this.longitudeCentroid = longitudeCentroid;
        this.polygon = polygon;
        this.type = type;
        this.timezone = timezone;
        this.geocoded = geocoded;
        this.version = version;
        this.identity = identity;
        this.historyStatus = historyStatus;
        this.historyTruncated = historyTruncated;
        this.historySyncedAt = historySyncedAt;
        this.nameOverridden = nameOverridden;
        this.categoryOverridden = categoryOverridden;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getAddress() {
        return address;
    }

    public String getCountryCode() {
        return this.countryCode;
    }

    public Double getLatitudeCentroid() {
        return latitudeCentroid;
    }

    public Double getLongitudeCentroid() {
        return longitudeCentroid;
    }

    public List<GeoPoint> getPolygon() {
        return polygon;
    }

    public PlaceType getType() {
        return type;
    }

    public ZoneId getTimezone() {
        return timezone;
    }

    public boolean isGeocoded() {
        return geocoded;
    }

    public Long getVersion() {
        return version;
    }

    public PlaceIdentity getIdentity() {
        return identity;
    }

    public HistoryStatus getHistoryStatus() {
        return historyStatus;
    }

    public boolean isHistoryTruncated() {
        return historyTruncated;
    }

    public Instant getHistorySyncedAt() {
        return historySyncedAt;
    }

    public boolean isNameOverridden() {
        return nameOverridden;
    }

    public boolean isCategoryOverridden() {
        return categoryOverridden;
    }

    // Wither methods
    public SignificantPlace withGeocoded(boolean geocoded) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withName(String name) {
        return new SignificantPlace(this.id, name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withAddress(String address) {
        return new SignificantPlace(this.id, this.name, address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withCountryCode(String countryCode) {
        return new SignificantPlace(this.id, this.name, this.address, city, countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withType(PlaceType type) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withId(Long id) {
        return new SignificantPlace(id, this.name, address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withTimezone(ZoneId timezone) {
        return new SignificantPlace(this.id, this.name, address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withCity(String city) {
        return new SignificantPlace(this.id, this.name, address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withPolygon(List<GeoPoint> polygon) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withLatitudeCentroid(Double latitudeCentroid) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, latitudeCentroid, this.longitudeCentroid, this.polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withLongitudeCentroid(Double longitudeCentroid) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, longitudeCentroid, this.polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withIdentity(PlaceIdentity identity) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withHistoryStatus(HistoryStatus historyStatus) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withHistoryTruncated(boolean historyTruncated) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, historyTruncated, this.historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withHistorySyncedAt(Instant historySyncedAt) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, historySyncedAt, this.nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withNameOverridden(boolean nameOverridden) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, nameOverridden, this.categoryOverridden);
    }

    public SignificantPlace withCategoryOverridden(boolean categoryOverridden) {
        return new SignificantPlace(this.id, this.name, this.address, city, this.countryCode, this.latitudeCentroid, this.longitudeCentroid, polygon, this.type, timezone, this.geocoded, this.version, this.identity, this.historyStatus, this.historyTruncated, this.historySyncedAt, this.nameOverridden, categoryOverridden);
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) return false;
        SignificantPlace that = (SignificantPlace) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return "SignificantPlace{" +
                "id=" + id +
                ", name='" + name + '\'' +
                '}';
    }

    public String getCity() {
        return this.city;
    }

    public enum HistoryStatus {
        NONE,
        OK,
        UNSUPPORTED
    }

    public record PlaceIdentity(String osmType, Long osmId, Long osmVersion) implements Serializable {
    }

    public enum PlaceType {
        RESTAURANT("lni-restaurant", "place.type.restaurant"),
        PARK("lni-trees", "place.type.park"),
        SHOP("lni-shopping-basket", "place.type.shop"),
        HOME("lni-home", "place.type.home"),
        WORK("lni-briefcase", "place.type.work"),
        HOSPITAL("lni-hospital", "place.type.hospital"),
        SCHOOL("lni-graduation", "place.type.school"),
        AIRPORT("lni-airplane", "place.type.airport"),
        TRAIN_STATION("lni-train", "place.type.train_station"),
        GAS_STATION("lni-fuel", "place.type.gas_station"),
        HOTEL("lni-bed", "place.type.hotel"),
        BANK("lni-bank", "place.type.bank"),
        PHARMACY("lni-first-aid", "place.type.pharmacy"),
        GYM("lni-dumbbell", "place.type.gym"),
        LIBRARY("lni-library", "place.type.library"),
        CHURCH("lni-church", "place.type.church"),
        CINEMA("lni-camera", "place.type.cinema"),
        CAFE("lni-coffee-cup", "place.type.cafe"),
        MUSEUM("lni-museum", "place.type.museum"),
        LANDMARK("lni-landmark", "place.type.landmark"),
        TOURIST_ATTRACTION("lni-map", "place.type.tourist_attraction"),
        HISTORIC_SITE("lni-history", "place.type.historic_site"),
        MONUMENT("lni-monument", "place.type.monument"),
        SHOPPING_MALL("lni-shopping-basket", "place.type.shopping_mall"),
        MARKET("lni-store", "place.type.market"),
        GALLERY("lni-gallery", "place.type.gallery"),
        THEATER("lni-theater", "place.type.theater"),
        GROCERY_STORE("lni-cart", "place.type.grocery_store"),
        ATM("lni-money-location", "place.type.atm"),
        OTHER("lni-map-marker", "place.type.other");

        private final String iconClass;
        private final String messageKey;

        PlaceType(String iconClass, String messageKey) {
            this.iconClass = iconClass;
            this.messageKey = messageKey;
        }

        public String getIconClass() {
            return iconClass;
        }

        public String getMessageKey() {
            return messageKey;
        }
    }


}
