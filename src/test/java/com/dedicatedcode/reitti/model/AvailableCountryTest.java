package com.dedicatedcode.reitti.model;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class AvailableCountryTest {

    @Test
    void resolvesLocalizedDisplayNameFromCountryCode() {
        assertThat(AvailableCountry.fromCode("cn").getDisplayName(Locale.ENGLISH)).isEqualTo("China");
        assertThat(AvailableCountry.fromCode("CN").getDisplayName(Locale.SIMPLIFIED_CHINESE)).isEqualTo("中国");
        assertThat(AvailableCountry.fromCode(" de ").getDisplayName(Locale.ENGLISH)).isEqualTo("Germany");
    }

    @Test
    void fallsBackToEnglishWhenLocaleIsNull() {
        assertThat(AvailableCountry.fromCode("us").getDisplayName(null)).isEqualTo("United States");
    }
}
