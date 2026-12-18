package com.reviewboard.domain.enums;

import java.util.Locale;

public enum ReviewRole {
    ARCH, SECURITY, PERF, TEST;

    public String configKey() {
        return name().toLowerCase(Locale.ROOT);
    }
}
