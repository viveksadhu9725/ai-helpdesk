package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.MailAuthenticationException;

import io.github.viveksadhu9725.helpdesk.CapturingMailSender;
import io.github.viveksadhu9725.helpdesk.user.Role;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;

/** What an email about a ticket looks like, and when it is sent. */
class NotificationMailerTest {

	private static final String LINK = "https://help.example.com/tickets/1042";

	private final CapturingMailSender server = new CapturingMailSender();

	private final NotificationMailer mailer = new NotificationMailer(server, new SyncTaskExecutor(), settings(true));

	@Test
	void anEmailSaysWhatHappenedAndLinksToTheTicket() throws Exception {
		mailer.send(email("Asha Patel", "Wi-Fi is down"));

		MimeMessage mail = onlyMail();
		assertThat(mail.getSubject()).isEqualTo("Ravi replied to your ticket HD-1042.");
		assertThat(mail.getFrom()).extracting(Object::toString).containsExactly("helpdesk@example.com");
		assertThat(mail.getRecipients(Message.RecipientType.TO)).extracting(Object::toString)
			.containsExactly("asha@example.com");
		assertThat(mail.getAllRecipients()).hasSize(1);
		for (String type : new String[] { "text/plain", "text/html" }) {
			assertThat(body(mail, type)).contains("Hi Asha Patel,", "Ravi replied to your ticket HD-1042.",
					"Wi-Fi is down", LINK);
		}
		assertThat(body(mail, "text/html")).contains("href=\"" + LINK + "\"");
	}

	/** Out-of-office replies would come back to us. */
	@Test
	void anEmailSaysThatNoPersonWroteIt() throws Exception {
		mailer.send(email("Asha", "Wi-Fi is down"));

		assertThat(onlyMail().getHeader("Auto-Submitted")).containsExactly("auto-generated");
	}

	@Test
	void textFromUsersIsEscapedInHtml() throws Exception {
		mailer.send(email("<b>Asha</b>", "</p><script>alert('x')</script><a href=\"https://evil.example\">Login</a>"));

		String html = body(onlyMail(), "text/html");
		assertThat(html).doesNotContain("<b>", "<script>", "https://evil.example\"");
		assertThat(html).contains("&lt;b&gt;Asha&lt;/b&gt;",
				"&lt;/p&gt;&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;&lt;a href=&quot;https://evil.example&quot;&gt;");
		assertThat(body(onlyMail(), "text/plain")).as("plain text needs no escaping").contains("<b>Asha</b>");
	}

	/** Otherwise a title could look like the rest of our email. */
	@Test
	void textFromUsersStaysOnOneLine() throws Exception {
		mailer.send(email("Asha\r\nPatel", "Wi-Fi\n\nYour account is locked:\u2028call 12345"));

		assertThat(body(onlyMail(), "text/plain")).contains("Hi Asha Patel,",
				"Wi-Fi Your account is locked: call 12345");
	}

	@Test
	void otherAlphabetsAndEmojiArriveAsTheyAre() throws Exception {
		mailer.send(email("आशा", "Wi-Fi 100% kaputt %s 😀"));

		assertThat(body(onlyMail(), "text/html")).contains("आशा", "Wi-Fi 100% kaputt %s 😀");
		assertThat(body(onlyMail(), "text/plain")).contains("आशा", "Wi-Fi 100% kaputt %s 😀");
	}

	@Test
	void nothingIsSentWhenEmailsAreSwitchedOff() {
		new NotificationMailer(server, new SyncTaskExecutor(), settings(false)).send(email("Asha", "Wi-Fi is down"));

		assertThat(server.attempts()).isZero();
	}

	/** A wrong password is still wrong two seconds later. */
	@Test
	void onlyFailuresThatCanPassAreTriedAgain() {
		int[] attempts = { 0 };
		CapturingMailSender refusing = new CapturingMailSender() {
			@Override
			protected void doSend(MimeMessage[] messages, Object[] originals) {
				attempts[0]++;
				throw new MailAuthenticationException("Wrong password");
			}
		};

		new NotificationMailer(refusing, new SyncTaskExecutor(), settings(true)).send(email("Asha", "Wi-Fi is down"));

		assertThat(attempts[0]).isEqualTo(1);
	}

	@Test
	void aFullQueueIsNotAProblemOfTheCaller() {
		NotificationMailer full = new NotificationMailer(server, task -> {
			throw new TaskRejectedException("The queue is full");
		}, settings(true));

		assertThatCode(() -> full.send(email("Asha", "Wi-Fi is down"))).doesNotThrowAnyException();
	}

	// --- settings ---

	@Test
	void aSlashAtTheEndOfTheAddressDoesNotMatter() {
		assertThat(settings(true, "helpdesk@example.com", "https://help.example.com/").baseUrl())
			.isEqualTo("https://help.example.com");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "help.example.com", "ftp://help.example.com", "https://", "not a url" })
	void emailsNeedAnAddressForTheirLinks(String baseUrl) {
		assertThatIllegalArgumentException().isThrownBy(() -> settings(true, "helpdesk@example.com", baseUrl))
			.withMessageContaining("APP_BASE_URL");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "help desk", "@example.com" })
	void emailsNeedASender(String from) {
		assertThatIllegalArgumentException().isThrownBy(() -> settings(true, from, "https://help.example.com"))
			.withMessageContaining("MAIL_FROM");
	}

	@Test
	void theLocalSenderAndASenderWithANameAreFine() {
		assertThatCode(() -> settings(true, "helpdesk@localhost", "http://localhost:5173")).doesNotThrowAnyException();
		assertThatCode(() -> settings(true, "Helpdesk <help@example.com>", "https://help.example.com"))
			.doesNotThrowAnyException();
	}

	@Test
	void withoutEmailsTheOtherSettingsDoNotMatter() {
		assertThatCode(() -> settings(false, "", "")).doesNotThrowAnyException();
	}

	// --- helpers ---

	private static NotificationEmail email(String name, String title) {
		return new NotificationEmail(new Person(7, "asha@example.com", name, Role.CUSTOMER, true),
				"Ravi replied to your ticket HD-1042.", title, 1042);
	}

	private static NotificationMailProperties settings(boolean enabled) {
		return settings(enabled, "helpdesk@example.com", "https://help.example.com");
	}

	private static NotificationMailProperties settings(boolean enabled, String from, String baseUrl) {
		return new NotificationMailProperties(enabled, from, baseUrl, Duration.ofMillis(1));
	}

	/** As it would arrive: written to bytes and read again. */
	private MimeMessage onlyMail() throws Exception {
		assertThat(server.sent()).hasSize(1);
		return new MimeMessage(server.sent().getFirst());
	}

	private static String body(Part part, String type) throws Exception {
		if (part.isMimeType(type)) {
			return (String) part.getContent();
		}
		if (part.getContent() instanceof Multipart parts) {
			for (int i = 0; i < parts.getCount(); i++) {
				String found = body(parts.getBodyPart(i), type);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

}
