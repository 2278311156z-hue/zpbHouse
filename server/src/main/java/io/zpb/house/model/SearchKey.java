package io.zpb.house.model;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class SearchKey {
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

    private SearchKey() {}

    public static String normalize(String value) {
        return SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .replaceAll("")
                .toLowerCase(Locale.ROOT);
    }
}
