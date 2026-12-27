package com.dedicatedcode.reitti.model;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class AvailableCountryTest {

    @Test
    void resolvesLocalizedDisplayNameFromCountryCode() {
        assertThat(AvailableCountry.getDisplayName("cn", Locale.ENGLISH)).isEqualTo("China");
        assertThat(AvailableCountry.getDisplayName("CN", Locale.SIMPLIFIED_CHINESE)).isEqualTo("中国");
        assertThat(AvailableCountry.getDisplayName(" de ", Locale.ENGLISH)).isEqualTo("Germany");
    }

    @Test
    void fallsBackToEnglishWhenLocaleIsNull() {
        assertThat(AvailableCountry.getDisplayName("us", null)).isEqualTo("United States");
    }

    @Test
    void returnsNullForNullOrBlankCountryCode() {
        assertThat(AvailableCountry.getDisplayName(null, Locale.ENGLISH)).isNull();
        assertThat(AvailableCountry.getDisplayName("   ", Locale.ENGLISH)).isNull();
    }
}
