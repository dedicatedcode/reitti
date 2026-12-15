package com.dedicatedcode.reitti.model.geocoding;

public enum GeocoderType {
    PHOTON(false),
    PAIKKA(true),
    GEO_APIFY(false),
    NOMINATIM(false),
    GEOCODE_JSON(false);

    private final boolean historyEnabled;

    GeocoderType(boolean historyEnabled) {
        this.historyEnabled = historyEnabled;
    }

    public boolean isHistoryEnabled() {
        return historyEnabled;
    }
}
