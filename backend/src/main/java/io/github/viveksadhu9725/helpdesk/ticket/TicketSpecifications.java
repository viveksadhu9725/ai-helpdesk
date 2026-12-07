package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.PredicateSpecification;

import io.github.viveksadhu9725.helpdesk.common.persistence.LikePatterns;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import jakarta.persistence.criteria.Predicate;

/** The filters of the ticket list, as specifications that can be combined freely. */
final class TicketSpecifications {

	/** A ticket number or the start of one, with or without the letters. */
	private static final Pattern NUMBER = Pattern.compile("(?:HD-)?(\\d+)", Pattern.CASE_INSENSITIVE);

	/** Also splits at the non-breaking spaces that come along when text is copied from a web page. */
	private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");

	private TicketSpecifications() {
	}

	/** Tickets that match every filter that is set. */
	static PredicateSpecification<Ticket> matching(TicketFilter filter) {
		List<PredicateSpecification<Ticket>> all = new ArrayList<>();
		if (!filter.statuses().isEmpty()) {
			all.add(hasStatusIn(filter.statuses()));
		}
		if (!filter.priorities().isEmpty()) {
			all.add(hasPriorityIn(filter.priorities()));
		}
		if (filter.categoryId() != null) {
			all.add(hasCategory(filter.categoryId()));
		}
		if (filter.assigneeId() != null) {
			all.add(hasAssignee(filter.assigneeId()));
		}
		if (filter.unassigned() != null) {
			all.add(isUnassigned(filter.unassigned()));
		}
		if (filter.customerId() != null) {
			all.add(hasCustomer(filter.customerId()));
		}
		if (filter.breached() != null) {
			all.add(isBreached(filter.breached()));
		}
		if (filter.createdFrom() != null) {
			all.add(createdFrom(filter.createdFrom()));
		}
		if (filter.createdTo() != null) {
			all.add(createdBefore(filter.createdTo()));
		}
		if (filter.q() != null) {
			Arrays.stream(SPACES.split(filter.q()))
				.filter(word -> !word.isEmpty())
				.forEach(word -> all.add(containsWord(word)));
		}
		return PredicateSpecification.allOf(all);
	}

	static PredicateSpecification<Ticket> hasStatusIn(Set<TicketStatus> statuses) {
		return (ticket, builder) -> ticket.get("status").in(statuses);
	}

	static PredicateSpecification<Ticket> hasPriorityIn(Set<Priority> priorities) {
		return (ticket, builder) -> ticket.get("priority").in(priorities);
	}

	static PredicateSpecification<Ticket> hasCategory(long categoryId) {
		return (ticket, builder) -> builder.equal(ticket.get("category").get("id"), categoryId);
	}

	static PredicateSpecification<Ticket> hasCustomer(long customerId) {
		return (ticket, builder) -> builder.equal(ticket.get("customer").get("id"), customerId);
	}

	static PredicateSpecification<Ticket> hasAssignee(long assigneeId) {
		return (ticket, builder) -> builder.equal(ticket.get("assignee").get("id"), assigneeId);
	}

	static PredicateSpecification<Ticket> isUnassigned(boolean unassigned) {
		return (ticket, builder) -> unassigned ? builder.isNull(ticket.get("assignee"))
				: builder.isNotNull(ticket.get("assignee"));
	}

	/** Whether the ticket missed at least one of its two deadlines. */
	static PredicateSpecification<Ticket> isBreached(boolean breached) {
		return (ticket, builder) -> {
			if (breached) {
				return builder.or(builder.isTrue(ticket.get("firstResponseBreached")),
						builder.isTrue(ticket.get("resolutionBreached")));
			}
			return builder.and(builder.isFalse(ticket.get("firstResponseBreached")),
					builder.isFalse(ticket.get("resolutionBreached")));
		};
	}

	static PredicateSpecification<Ticket> createdFrom(Instant from) {
		return (ticket, builder) -> builder.greaterThanOrEqualTo(ticket.get("createdAt"), from);
	}

	static PredicateSpecification<Ticket> createdBefore(Instant end) {
		return (ticket, builder) -> builder.lessThan(ticket.get("createdAt"), end);
	}

	/**
	 * The title or the description contains the word, ignoring case, also inside a longer word.
	 * Digits, with or without {@code HD-} in front, also match the start of the ticket number.
	 *
	 * <p>Uses PostgreSQL's {@code ILIKE}, which JPA doesn't have: the trigram index
	 * {@code tickets_text_search_idx} supports it directly on the columns. With JPA's
	 * {@code lower(title) like ...} that index could not be used.
	 */
	static PredicateSpecification<Ticket> containsWord(String word) {
		String anywhere = LikePatterns.contains(word);
		Matcher number = NUMBER.matcher(word);
		String startOfNumber = number.matches() ? "HD-" + number.group(1) + "%" : null;
		return (ticket, builder) -> {
			HibernateCriteriaBuilder hibernate = (HibernateCriteriaBuilder) builder;
			List<Predicate> places = new ArrayList<>();
			places.add(hibernate.ilike(ticket.get("title"), anywhere, LikePatterns.ESCAPE));
			places.add(hibernate.ilike(ticket.get("description"), anywhere, LikePatterns.ESCAPE));
			if (startOfNumber != null) {
				places.add(builder.like(ticket.get("number"), startOfNumber, LikePatterns.ESCAPE));
			}
			return builder.or(places);
		};
	}

}
