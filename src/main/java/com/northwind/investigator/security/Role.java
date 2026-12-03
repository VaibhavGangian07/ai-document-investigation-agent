package com.northwind.investigator.security;

import com.northwind.investigator.document.Classification;

import java.util.EnumSet;
import java.util.Set;

/**
 * Application roles and the document classifications each role may read.
 */
public enum Role {

    EMPLOYEE(EnumSet.of(Classification.PUBLIC)),
    HR(EnumSet.of(Classification.PUBLIC, Classification.RESTRICTED));

    private final Set<Classification> readable;

    Role(Set<Classification> readable) {
        this.readable = readable;
    }

    public Set<Classification> readableClassifications() {
        return EnumSet.copyOf(readable);
    }

    /** Spring Security authority name, e.g. {@code ROLE_HR}. */
    public String authority() {
        return "ROLE_" + name();
    }
}
