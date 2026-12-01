package com.dedicatedcode.reitti.service.geocoding.history;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public final class PlaceHistoryConsolidator {

    private PlaceHistoryConsolidator() {
    }

    public static List<PlaceHistoryEntry> consolidate(List<PlaceHistoryEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<PlaceHistoryEntry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing(PlaceHistoryEntry::validFrom, Comparator.nullsFirst(Comparator.naturalOrder())));

        List<PlaceHistoryEntry> result = new ArrayList<>(sorted.size());
        for (PlaceHistoryEntry entry : sorted) {
            if (!result.isEmpty() && hasSameValues(result.getLast(), entry)) {
                PlaceHistoryEntry previous = result.removeLast();
                result.add(new PlaceHistoryEntry(null, previous.placeId(), previous.validFrom(), entry.validTo(),
                        previous.name(), previous.address(), previous.city(), previous.countryCode(),
                        previous.osmSubtype(), previous.source(), entry.osmVersion(), previous.version()));
            } else {
                result.add(entry);
            }
        }
        return result;
    }

    private static boolean hasSameValues(PlaceHistoryEntry left, PlaceHistoryEntry right) {
        return Objects.equals(left.name(), right.name())
                && Objects.equals(left.address(), right.address())
                && Objects.equals(left.city(), right.city())
                && Objects.equals(left.countryCode(), right.countryCode());
    }
}
