package com.dedicatedcode.reitti.model;

import java.util.Locale;

public enum Language {
    EN(Locale.ENGLISH, "\uD83C\uDDFA\uD83C\uDDF8"),
    FI(Locale.of("fi"), "\uD83C\uDDEB\uD83C\uDDEE"),
    DE(Locale.of("de"), "\uD83C\uDDE9\uD83C\uDDEA"),
    NL(Locale.of("nl"), "\uD83C\uDDF3\uD83C\uDDF1"),
    FR(Locale.FRANCE, "\uD83C\uDDEB\uD83C\uDDF7"),
    PL(Locale.of("pl"), "\uD83C\uDDF5\uD83C\uDDF1"),
    RU(Locale.of("ru"), "\uD83C\uDDF7\uD83C\uDDFA"),
    JA(Locale.of("ja"), "\uD83C\uDDEF\uD83C\uDDF5"),
    PT_BR(Locale.of("pt", "br"), "\uD83C\uDDE7\uD83C\uDDF7"),
    PT(Locale.of("pt"), "\uD83C\uDDF5\uD83C\uDDF9"),
    KO(Locale.of("ko"), "\uD83C\uDDF0\uD83C\uDDF7"),
    TR(Locale.of("tr"), "\uD83C\uDDF9\uD83C\uDDF7"),
    UK(Locale.of("uk"), "\uD83C\uDDFA\uD83C\uDDE6"),
    ZH_CN(Locale.of("zh", "cn"), "\uD83C\uDDE8\uD83C\uDDF3"),
    TW_CN(Locale.of("zh", "tw"), "\uD83C\uDDE8\uD83C\uDDF3"),
    ES(Locale.of("es"), "\uD83C\uDDEA\uD83C\uDDF8");

    private final Locale locale;
    private final String symbol;

    Language(Locale locale, String symbol) {
        this.locale = locale;
        this.symbol = symbol;
    }

    public Locale getLocale() {
        return locale;
    }

    public String getSymbol() {
        return symbol;
    }

    public String getDisplayName(Locale displayLocale) {
        return locale.getDisplayName(displayLocale);
    }
}