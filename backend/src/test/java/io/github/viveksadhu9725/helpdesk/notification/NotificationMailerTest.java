package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessagePreparator;

import io.github.viveksadhu9725.helpdesk.CapturingMailSender;
import io.github.viveksadhu9725.helpdesk.user.Role;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;

/** What an email about a ticket looks like, and when it is sent. */
@ExtendWith(OutputCaptureExtension.class)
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
		mailer.send(email("<b>Asha</b>", "</p><script>alert('x')</script><a href=\"https://evil.example\">Login</a>",
				"<i>Ravi</i> replied."));

		String html = body(onlyMail(), "text/html");
		assertThat(html).doesNotContain("<b>", "<script>", "https://evil.example\"", "<i>");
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

	/**
	 * Proven at the socket rather than at the sender: a mail server is listening, and with emails
	 * switched off nobody ever knocks on its door. It matters for the public demo, whose hosting
	 * platform blocks the SMTP ports outright: an attempt there does not fail fast, it hangs until
	 * it times out, and it would do that for every single notification.
	 */
	@Test
	void nothingConnectsToAMailServerWhenEmailsAreSwitchedOff() throws IOException {
		try (ServerSocket smtp = listening(2_000)) {
			NotificationMailer off = new NotificationMailer(senderFor(smtp), new SyncTaskExecutor(), settings(false));

			off.send(email("Asha", "Wi-Fi is down"));

			assertThatExceptionOfType(SocketTimeoutException.class).isThrownBy(smtp::accept);
		}
	}

	/** The check above is worth nothing unless the same listening socket does see a real attempt. */
	@Test
	void theSameSocketSeesTheAttemptWhenEmailsAreSwitchedOn() throws IOException {
		try (ServerSocket smtp = listening(10_000)) {
			NotificationMailer on = new NotificationMailer(senderFor(smtp), inADaemonThread(), settings(true));

			on.send(email("Asha", "Wi-Fi is down"));

			// accept() returning at all is the result; without a connection it throws the timeout
			// the test above expects. The address says the caller was the mailer on this machine.
			try (Socket attempt = smtp.accept()) {
				assertThat(attempt.getInetAddress()).isEqualTo(InetAddress.getLoopbackAddress());
			}
		}
	}

	/** Mail servers repeat the address in their answer. The log says who it was by id. */
	@Test
	void theLogSaysWhyAnEmailFailedButNotTheAddress(CapturedOutput log) {
		sendWith(new MailSendException("550 5.1.1 <Asha@Example.com> User unknown",
				new IllegalStateException("asha@example.com")));

		assertThat(log).contains("Could not send", "id=7", "ticketId=1042", "MailSendException", "User unknown")
			.doesNotContainIgnoringCase("asha@example.com");
	}

	@Test
	void evenABrokenLibraryEndsUpInTheLog(CapturedOutput log) {
		sendWith(new NoClassDefFoundError("jakarta/mail/Something"));

		assertThat(log).contains("Could not send", "ticketId=1042", "jakarta/mail/Something");
	}

	/** A wrong password is still wrong two seconds later. */
	@Test
	void onlyFailuresThatCanPassAreTriedAgain() {
		assertThat(sendWith(new MailAuthenticationException("Wrong password"))).isEqualTo(1);
	}

	/**
	 * The server may have taken the email and only failed to say so. Trying again could send it twice.
	 * And an unknown address stays unknown.
	 */
	@Test
	void anEmailThatMayHaveArrivedIsNotSentAgain() {
		assertThat(sendWith(new MailSendException("Read timed out"))).isEqualTo(1);
	}

	/** With the real mail sender, because the retry depends on what exactly it throws. */
	@Test
	void aServerThatCannotBeReachedIsTriedThreeTimes() throws IOException {
		int[] attempts = { 0 };
		JavaMailSenderImpl real = new JavaMailSenderImpl() {
			@Override
			protected Transport connectTransport() throws MessagingException {
				attempts[0]++;
				return super.connectTransport();
			}
		};
		real.setHost("localhost");
		try (ServerSocket socket = new ServerSocket(0)) {
			real.setPort(socket.getLocalPort());
		}

		new NotificationMailer(real, new SyncTaskExecutor(), settings(true)).send(email("Asha", "Wi-Fi is down"));

		assertThat(attempts[0]).isEqualTo(3);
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
	@ValueSource(strings = { "", "help desk", "@example.com", "helpdesk", "Helpdesk <help>" })
	void emailsNeedASender(String from) {
		assertThatIllegalArgumentException().isThrownBy(() -> settings(true, from, "https://help.example.com"))
			.withMessageContaining("MAIL_FROM");
	}

	@Test
	void emailsNeedAMailServer() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new NotificationMailProperties(true, "", "helpdesk@example.com",
					"https://help.example.com", Duration.ZERO))
			.withMessageContaining("MAIL_HOST");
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

	/** A mail server's port with nothing behind it: only the connection itself is of interest here. */
	private static ServerSocket listening(int acceptTimeoutMillis) throws IOException {
		ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
		socket.setSoTimeout(acceptTimeoutMillis);
		return socket;
	}

	private static JavaMailSenderImpl senderFor(ServerSocket smtp) {
		JavaMailSenderImpl sender = new JavaMailSenderImpl();
		sender.setHost(smtp.getInetAddress().getHostAddress());
		sender.setPort(smtp.getLocalPort());
		// This server never greets its caller, and JavaMail's own default is to wait for that forever.
		sender.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "2000");
		sender.getJavaMailProperties().setProperty("mail.smtp.timeout", "2000");
		return sender;
	}

	/** So send() returns while the attempt is still being made, and no thread outlives the test. */
	private static Executor inADaemonThread() {
		return task -> {
			Thread thread = new Thread(task, "mail-test");
			thread.setDaemon(true);
			thread.start();
		};
	}

	/** @return how often it was tried */
	private static int sendWith(Throwable failure) {
		JavaMailSender failing = mock(JavaMailSender.class);
		doThrow(failure).when(failing).send(any(MimeMessagePreparator.class));
		new NotificationMailer(failing, new SyncTaskExecutor(), settings(true)).send(email("Asha", "Wi-Fi is down"));
		return mockingDetails(failing).getInvocations().size();
	}

	private static NotificationEmail email(String name, String title) {
		return email(name, title, "Ravi replied to your ticket HD-1042.");
	}

	private static NotificationEmail email(String name, String title, String message) {
		return new NotificationEmail(new Person(7, "asha@example.com", name, Role.CUSTOMER, true), message, title,
				1042);
	}

	private static NotificationMailProperties settings(boolean enabled) {
		return settings(enabled, "helpdesk@example.com", "https://help.example.com");
	}

	private static NotificationMailProperties settings(boolean enabled, String from, String baseUrl) {
		return new NotificationMailProperties(enabled, "localhost", from, baseUrl, Duration.ofMillis(1));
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
