package io.github.viveksadhu9725.helpdesk.notification;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.mail.javamail.MimeMessagePreparator;
import org.springframework.stereotype.Component;

/**
 * Sends emails in the background. When the mail server can't be reached, it is tried twice more. After
 * that the email is logged and given up: the notification is in the app anyway.
 */
@Component
class NotificationMailer {

	private static final Logger log = LoggerFactory.getLogger(NotificationMailer.class);

	private static final int MAX_RETRIES = 2;

	/** How {@code JavaMailSenderImpl} starts its message when it got no connection. It has no type for it. */
	private static final String NO_CONNECTION = "Mail server connection failed";

	private static final Pattern EMAIL_ADDRESS = Pattern.compile("\\S+@\\S+");

	private final JavaMailSender server;

	private final Executor executor;

	private final NotificationMailProperties settings;

	private final RetryTemplate retries;

	NotificationMailer(JavaMailSender server, @Qualifier(NotificationConfig.MAIL_EXECUTOR) Executor executor,
			NotificationMailProperties settings) {
		this.server = server;
		this.executor = executor;
		this.settings = settings;
		// Only without a connection, because then the email was surely not sent. After any other failure it
		// may have arrived already, or the server refused it and would do so again.
		this.retries = new RetryTemplate(RetryPolicy.builder()
			.predicate(NotificationMailer::isWithoutConnection)
			.maxRetries(MAX_RETRIES)
			.delay(settings.retryDelay())
			.multiplier(3)
			.build());
		log.info("Emails about tickets are switched {}", settings.enabled() ? "on" : "off");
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
			log.error("Not sent, because the queue is full or the app is stopping: {}", email, ex);
		}
	}

	private void deliver(NotificationEmail email) {
		try {
			retries.invoke(() -> server.send(message(email)));
			log.debug("Sent {}", email);
		}
		catch (MailException ex) {
			log.error("Could not send {}: {}", email, reason(ex));
		}
		catch (RuntimeException | Error ex) {
			log.error("Could not send {}", email, ex);
		}
	}

	private static boolean isWithoutConnection(Throwable ex) {
		return ex instanceof MailSendException && ex.getMessage() != null
				&& ex.getMessage().startsWith(NO_CONNECTION);
	}

	/** Without the stack trace: mail servers repeat the address in their answer, and it has no place in a log. */
	private static String reason(MailException ex) {
		String text = ex.getClass().getSimpleName() + ": " + ex.getMessage() + " / "
				+ NestedExceptionUtils.getMostSpecificCause(ex).getMessage();
		return EMAIL_ADDRESS.matcher(text).replaceAll("***").replaceAll("\\s+", " ");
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
