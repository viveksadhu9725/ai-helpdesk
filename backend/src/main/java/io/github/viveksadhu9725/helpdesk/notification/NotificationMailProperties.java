package io.github.viveksadhu9725.helpdesk.notification;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/**
 * Settings for emails, bound from {@code helpdesk.mail.*}. Checked at startup when emails are switched
 * on, so a missing setting doesn't show up only when the first email fails. How to talk to the mail
 * server is in {@code spring.mail.*}.
 *
 * @param enabled whether emails are sent at all ({@code MAIL_ENABLED})
 * @param host the mail server ({@code MAIL_HOST}). Only checked here, {@code spring.mail.host} is used.
 * @param from the sender ({@code MAIL_FROM}), for example {@code Helpdesk <help@example.com>}
 * @param baseUrl where people open the app ({@code APP_BASE_URL}), without a slash at the end
 * @param retryDelay how long to wait after the first failed attempt. After the second it is three
 * times as long.
 */
@ConfigurationProperties("helpdesk.mail")
record NotificationMailProperties(boolean enabled, String host, String from, String baseUrl, Duration retryDelay) {

	NotificationMailProperties {
		baseUrl = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
		if (enabled) {
			if (host == null || host.isBlank()) {
				throw new IllegalArgumentException("MAIL_HOST must be the mail server, for example smtp.example.com.");
			}
			if (!isWebAddress(baseUrl)) {
				throw new IllegalArgumentException(
						"APP_BASE_URL must be the address of the web app, for example https://help.example.com. "
								+ "Emails link to it.");
			}
			if (!isSender(from)) {
				throw new IllegalArgumentException(
						"MAIL_FROM must be an email address, for example helpdesk@example.com.");
			}
		}
	}

	private static boolean isWebAddress(String text) {
		try {
			URI uri = URI.create(text);
			return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null;
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private static boolean isSender(String text) {
		try {
			if (text == null) {
				return false;
			}
			InternetAddress[] addresses = InternetAddress.parse(text, true);
			if (addresses.length != 1) {
				return false;
			}
			// parse() accepts a name without a domain, validate() doesn't.
			addresses[0].validate();
			return true;
		}
		catch (AddressException ex) {
			return false;
		}
	}

}
