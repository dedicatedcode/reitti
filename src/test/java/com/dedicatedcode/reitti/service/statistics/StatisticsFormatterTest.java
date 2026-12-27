package com.dedicatedcode.reitti.service.statistics;

import com.dedicatedcode.reitti.model.TimeMode;
import com.dedicatedcode.reitti.model.UnitSystem;
import com.dedicatedcode.reitti.service.I18nService;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class StatisticsFormatterTest {

    private static I18nService realI18nService() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        return new I18nService(messageSource);
    }

    @Test
    void formatsCountryNameUsingCldrInsteadOfMissingMessageKeys() {
        I18nService i18n = realI18nService();

        StatisticsFormatter enFormatter = new StatisticsFormatter(i18n, Locale.ENGLISH, UnitSystem.METRIC, TimeMode.TWENTY_FOUR_HOUR);
        assertThat(enFormatter.countryName("cn")).isEqualTo("China");
        assertThat(enFormatter.countryName("DE")).isEqualTo("Germany");

        StatisticsFormatter zhFormatter = new StatisticsFormatter(i18n, Locale.SIMPLIFIED_CHINESE, UnitSystem.METRIC, TimeMode.TWENTY_FOUR_HOUR);
        assertThat(zhFormatter.countryName("cn")).isEqualTo("中国");
    }

    @Test
    void returnsEmptyStringForNullOrBlankCountryCode() {
        StatisticsFormatter formatter = new StatisticsFormatter(realI18nService(), Locale.ENGLISH, UnitSystem.METRIC, TimeMode.TWENTY_FOUR_HOUR);
        assertThat(formatter.countryName(null)).isEmpty();
        assertThat(formatter.countryName("  ")).isEmpty();
    }
}
