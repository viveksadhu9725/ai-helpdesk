package io.github.viveksadhu9725.helpdesk;

import java.net.ConnectException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.angus.mail.util.MailConnectException;
import org.eclipse.angus.mail.util.SocketConnectException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import jakarta.mail.internet.MimeMessage;

/** Builds real emails but keeps them instead of connecting to a mail server. */
public class CapturingMailSender extends JavaMailSenderImpl {

	private final List<MimeMessage> sent = new CopyOnWriteArrayList<>();

	private final AtomicInteger failures = new AtomicInteger();

	private final AtomicInteger attempts = new AtomicInteger();

	@Override
	protected void doSend(MimeMessage[] messages, Object[] originals) {
		attempts.incrementAndGet();
		if (failures.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
			throw new MailSendException("Mail server connection failed", new MailConnectException(
					new SocketConnectException("Refused", new ConnectException(), "localhost", 1025, 5000)));
		}
		sent.addAll(List.of(messages));
	}

	public List<MimeMessage> sent() {
		return sent;
	}

	public int attempts() {
		return attempts.get();
	}

	/** The next attempts fail as if nobody listened on the port. */
	public void failNext(int times) {
		failures.set(times);
	}

	public void reset() {
		sent.clear();
		failures.set(0);
		attempts.set(0);
	}

}
