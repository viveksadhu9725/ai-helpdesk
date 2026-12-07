package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.viveksadhu9725.helpdesk.sla.Priority;

/**
 * Which tickets a list request asks for. Null (or an empty set, or a blank {@code q}) means "don't
 * filter by this". A ticket must match every filter that is set.
 *
 * @param statuses the ticket has any of these
 * @param priorities the ticket has any of these
 * @param unassigned true for tickets without an assignee, false for tickets with one
 * @param breached true for tickets that missed a deadline, false for tickets that missed none
 * @param q words that must all appear in the ticket (see {@link TicketSpecifications#containsWord})
 * @param createdFrom the first moment of the period
 * @param createdTo the first moment after the period
 */
public record TicketFilter(Set<TicketStatus> statuses, Set<Priority> priorities, Long categoryId, Long assigneeId,
		Boolean unassigned, Long customerId, Boolean breached, String q, Instant createdFrom, Instant createdTo) {

	/** For lists that show everything the caller may see. */
	public static final TicketFilter NONE = new TicketFilter(Set.of(), Set.of(), null, null, null, null, null, null,
			null, null);

	/**
	 * Each word is searched in every ticket that the other filters leave over. 100 characters could
	 * be 50 one-letter words, which no index can help with.
	 */
	static final int MAX_WORDS = 10;

	/** Also splits at the non-breaking spaces that come along when text is copied from a web page. */
	private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");

	/** The words of {@link #q}; empty when there is nothing to search for. */
	List<String> words() {
		return q == null ? List.of() : SPACES.splitAsStream(q).filter(word -> !word.isEmpty()).toList();
	}

	/** Spring turns an empty value among several ({@code status=OPEN&status=}) into a null in the list. */
	static <T> Set<T> withoutNulls(Collection<T> values) {
		return values == null ? Set.of()
				: values.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
	}

}
