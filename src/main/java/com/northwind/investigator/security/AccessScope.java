package com.northwind.investigator.security;

import com.northwind.investigator.document.Classification;

import java.util.EnumSet;
import java.util.Set;

/**
 * What a caller is allowed to read. Fixed once at authentication time and passed to
 * every later stage, so no component decides access on its own.
 */
public record AccessScope(String username, Role role, Set<Classification> classifications) {

    public AccessScope {
        classifications = classifications.isEmpty()
                ? EnumSet.noneOf(Classification.class)
                : EnumSet.copyOf(classifications);
    }

    public static AccessScope of(String username, Role role) {
        return new AccessScope(username, role, role.readableClassifications());
    }

    public boolean canRead(Classification classification) {
        return classifications.contains(classification);
    }
}
