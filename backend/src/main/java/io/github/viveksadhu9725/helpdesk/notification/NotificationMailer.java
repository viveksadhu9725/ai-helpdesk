package io.github.viveksadhu9725.helpdesk.notification;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.mail.javamail.MimeMessagePreparator;
import org.springframework.stereotype.Component;

/**
 * Sends emails in the background. A failed one is tried twice more, then logged and given up: the
 * notification is in the app anyway.
 */
@Component
class NotificationMailer {

	private static final Logger log = LoggerFactory.getLogger(NotificationMailer.class);

	private static final int MAX_RETRIES = 2;

	private final JavaMailSender server;

	private final Executor executor;

	private final NotificationMailProperties settings;

	private final RetryTemplate retries;

	NotificationMailer(JavaMailSender server, @Qualifier(NotificationConfig.MAIL_EXECUTOR) Executor executor,
			NotificationMailProperties settings) {
		this.server = server;
		this.executor = executor;
		this.settings = settings;
		// Not for a wrong password or a broken email, which would fail again.
		this.retries = new RetryTemplate(RetryPolicy.builder()
			.includes(MailSendException.class)
			.maxRetries(MAX_RETRIES)
			.delay(settings.retryDelay())
			.multiplier(5)
			.build());
	}

	/** Returns at once and never fails. Does nothing when emails are switched off. */
	void send(NotificationEmail email) {
		if (!settings.enabled()) {
			return;
		}
		try {
			executor.execute(() -> deliver(email));
		}
		catch (RejectedExecutionException ex) {
			log.error("Too many emails are waiting, so this one is not sent: {}", email, ex);
		}
	}

	private void deliver(NotificationEmail email) {
		try {
			retries.invoke(() -> server.send(message(email)));
			log.debug("Sent {}", email);
		}
		catch (RuntimeException ex) {
			log.error("Could not send {}", email, ex);
		}
	}

	private MimeMessagePreparator message(NotificationEmail email) {
		return message -> {
			MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
			helper.setFrom(settings.from());
			helper.setTo(email.recipient().email());
			helper.setSubject(email.message());
			helper.setText(email.text(settings.baseUrl()), email.html(settings.baseUrl()));
			// Tells mail servers not to answer, for example with an out-of-office reply.
			message.setHeader("Auto-Submitted", "auto-generated");
		};
	}

}
