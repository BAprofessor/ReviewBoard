package com.reviewboard.domain.enums;

public enum Severity {
    BLOCKER, SUGGESTION, INFO;

    public int weight() {
        return ordinal();
    }

    public static int rank(String name) {
        if (BLOCKER.name().equals(name)) return 0;
        return SUGGESTION.name().equals(name) ? 1 : 2;
    }
}
