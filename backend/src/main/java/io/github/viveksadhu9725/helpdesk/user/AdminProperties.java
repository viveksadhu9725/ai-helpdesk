package io.github.viveksadhu9725.helpdesk.user;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Email;

/**
 * The first admin account, from {@code ADMIN_EMAIL} / {@code ADMIN_PASSWORD} (mapped to
 * {@code helpdesk.admin.*} in application.yml). Both may be empty: then no admin is created.
 * A malformed email stops startup during binding; the password rules are checked by
 * {@link InitialAdminSeeder}, which shares them with sign-up.
 */
@Validated
@ConfigurationProperties(prefix = "helpdesk.admin")
public record AdminProperties(@Email String email, String password) {

	/** True when both values are present (not null, not blank). */
	public boolean isConfigured() {
		return email != null && !email.isBlank() && password != null && !password.isBlank();
	}

	/** Records print every field by default; this one must never show the password. */
	@Override
	public String toString() {
		return "AdminProperties[email=" + email + ", password=" + (password == null ? "null" : "******") + "]";
	}

}
