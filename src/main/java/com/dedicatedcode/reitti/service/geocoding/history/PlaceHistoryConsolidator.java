package com.dedicatedcode.reitti.service.geocoding.history;

import com.dedicatedcode.reitti.model.geo.PlaceHistoryEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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
            if (!result.isEmpty() && hasSameName(result.getLast(), entry)) {
                PlaceHistoryEntry previous = result.removeLast();
                result.add(new PlaceHistoryEntry(null, previous.placeId(), previous.validFrom(), entry.validTo(),
                        entry.name(), entry.type(), entry.address(), entry.city(), entry.countryCode(),
                        entry.osmSubtype(), previous.source(), entry.osmVersion(), previous.version()));
            } else {
                result.add(entry);
            }
        }
        return result;
    }

    private static boolean hasSameName(PlaceHistoryEntry left, PlaceHistoryEntry right) {
        return Objects.equals(normalizedName(left.name()), normalizedName(right.name()))
                && left.type() == right.type()
                && Objects.equals(normalizedName(left.city()), normalizedName(right.city()));
    }

    static String normalizedName(String name) {
        if (name == null) {
            return null;
        }
        String normalized = name
                .replace('\u00A0', ' ')
                .replace('\u2019', '\'')
                .replace('\u2018', '\'')
                .replace('\u02BC', '\'')
                .replace('\u00B4', '\'')
                .replace('`', '\'')
                .trim()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }
}
