package io.github.viveksadhu9725.helpdesk.notification;

import org.springframework.web.util.HtmlUtils;

/**
 * An email about a ticket. The two templates are here and nowhere else.
 *
 * <p>It has no text from the conversation: that stays in the app, where only the right people can read
 * it. The link only works for somebody who is signed in.
 *
 * @param message the text of the notification, also used as the subject
 * @param ticketTitle written by the customer
 */
record NotificationEmail(Person recipient, String message, String ticketTitle, long ticketId) {

	/** Greeting, message, title of the ticket, link. */
	private static final String TEXT = """
			Hi %1$s,

			%2$s

			Ticket: %3$s
			%4$s

			You get this email because you are involved in this ticket. Please don't reply to it: answer in the app.
			""";

	/** The same values, already escaped. */
	private static final String HTML = """
			<!DOCTYPE html>
			<html lang="en">
			<body style="font-family: Arial, sans-serif; color: #1f2937; line-height: 1.5;">
			<p>Hi %1$s,</p>
			<p>%2$s</p>
			<p>Ticket: <strong>%3$s</strong></p>
			<p><a href="%4$s">Open the ticket</a><br>
			<span style="color: #6b7280; font-size: 13px;">%4$s</span></p>
			<p style="color: #6b7280; font-size: 13px;">You get this email because you are involved in this ticket. \
			Please don't reply to it: answer in the app.</p>
			</body>
			</html>
			""";

	String text(String baseUrl) {
		return TEXT.formatted(oneLine(recipient.fullName()), message, oneLine(ticketTitle), link(baseUrl));
	}

	String html(String baseUrl) {
		return HTML.formatted(escape(oneLine(recipient.fullName())), escape(message), escape(oneLine(ticketTitle)),
				escape(link(baseUrl)));
	}

	private String link(String baseUrl) {
		return baseUrl + "/tickets/" + ticketId;
	}

	/**
	 * For names and titles, which people write themselves. With line breaks in them they could look like
	 * a part of our text, or like another header of the email.
	 */
	static String oneLine(String text) {
		return text.replaceAll("[\\p{Cc}\\u2028\\u2029]+", " ");
	}

	/** With UTF-8 only the characters that mean something in HTML are replaced. */
	private static String escape(String text) {
		return HtmlUtils.htmlEscape(text, "UTF-8");
	}

	/** Leaves out the customer's own words, so an email can be logged safely. */
	@Override
	public String toString() {
		return "NotificationEmail[recipient=" + recipient + ", ticketId=" + ticketId + "]";
	}

}
