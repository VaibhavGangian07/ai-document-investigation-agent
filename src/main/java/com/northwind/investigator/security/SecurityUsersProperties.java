package com.northwind.investigator.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Demo user accounts, bound from {@code investigator.security.users}.
 * Passwords are hashed with BCrypt at startup and never stored or logged in plain text.
 * Real deployments would replace this with an identity provider.
 */
@Validated
@ConfigurationProperties(prefix = "investigator.security")
public record SecurityUsersProperties(@NotEmpty List<@Valid UserAccount> users) {

    public record UserAccount(@NotBlank String username, @NotBlank String password, @NotNull Role role) {
    }
}
