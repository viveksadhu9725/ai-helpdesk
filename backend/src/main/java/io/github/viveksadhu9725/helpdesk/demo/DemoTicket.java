package io.github.viveksadhu9725.helpdesk.demo;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.PastTicket;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * The story of one ticket, as it is written in {@code demo/tickets.yml}.
 *
 * @param when see {@link DemoTimes#createdAt}
 * @param by the agent who created it for the customer; null when the customer did it
 * @param category its name, or null
 * @param priority only when an agent created it; null for MEDIUM
 * @param then what happened next; null for nothing
 */
record DemoTicket(String customer, String when, String by, String category, Priority priority, String title,
		String text, List<Step> then) {

	/**
	 * @param after since the ticket was created, see {@link DemoTimes#duration}
	 * @param by null for the customer
	 * @param action {@code start}, {@code wait}, {@code resolve}, {@code reopen}, {@code close}, {@code reply},
	 * {@code note} (internal), {@code assign}, {@code priority}, {@code category} or {@code escalate}
	 * @param to the person, priority or category, for the actions that need one
	 * @param text a public comment, the internal note or the reason for the escalation
	 */
	record Step(String after, String by, @JsonProperty("do") String action, String to, String text) {
	}

	/**
	 * @param people by key
	 * @param categories by name. One that is missing here leaves the ticket without a category
	 * @throws RuntimeException if the story breaks a rule of the helpdesk, or goes on after {@code now}
	 */
	PastTicket replay(PastTicket.Rules rules, Map<String, User> people, Map<String, Category> categories, Instant now) {
		User owner = find(people, customer);
		Instant createdAt = DemoTimes.createdAt(when, now);
		PastTicket ticket = new PastTicket(rules, title, text, Objects.requireNonNullElse(priority, Priority.MEDIUM),
				categories.get(category), owner, by == null ? owner : find(people, by), createdAt);
		for (Step step : Objects.requireNonNullElse(then, List.<Step>of())) {
			User actor = step.by() == null ? owner : find(people, step.by());
			take(step, actor, ticket, people, categories, createdAt.plus(DemoTimes.duration(step.after())));
		}
		ticket.runJobsUntil(now);
		return ticket;
	}

	private static void take(Step step, User by, PastTicket ticket, Map<String, User> people,
			Map<String, Category> categories, Instant at) {
		switch (step.action()) {
			case "start", "reopen" -> ticket.move(by, TicketStatus.IN_PROGRESS, step.text(), at);
			case "wait" -> ticket.move(by, TicketStatus.WAITING_ON_CUSTOMER, step.text(), at);
			case "resolve" -> ticket.move(by, TicketStatus.RESOLVED, step.text(), at);
			case "close" -> ticket.move(by, TicketStatus.CLOSED, step.text(), at);
			case "reply" -> ticket.comment(by, step.text(), false, at);
			case "note" -> ticket.comment(by, step.text(), true, at);
			case "assign" -> ticket.assign(by, find(people, step.to()), at);
			case "priority" -> ticket.changePriority(by, Priority.valueOf(step.to().toUpperCase(Locale.ROOT)), at);
			case "category" -> {
				if (categories.containsKey(step.to())) {
					ticket.changeCategory(by, categories.get(step.to()), at);
				}
			}
			case "escalate" -> ticket.escalate(step.text(), at);
			default -> throw new IllegalArgumentException("Unknown action in the demo files: " + step.action());
		}
	}

	private static User find(Map<String, User> people, String key) {
		return Objects.requireNonNull(people.get(key), () -> "Unknown person in the demo files: " + key);
	}

}
