package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Map;
import java.util.Set;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * The fields a client may sort tickets by, and what the database really sorts by. Priority, status
 * and number are stored as text, whose alphabetical order means nothing: HIGH would come before
 * LOW, and HD-10000 before HD-9999.
 */
final class TicketSorting {

	/** The names used in the {@code sort} parameter. Anything else is a 400. */
	static final Set<String> SORTABLE_FIELDS = Set.of("createdAt", "updatedAt", "priority", "status", "number",
			"firstResponseDueAt", "resolutionDueAt");

	static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");

	/** The number is built from the id, so the id has the same order. */
	private static final Map<String, String> ENTITY_PROPERTIES = Map.of("priority", "priorityRank", "status",
			"statusRank", "number", "id");

	private TicketSorting() {
	}

	/** The same page, with each API field name replaced by the entity property that gives its order. */
	static Pageable toEntitySort(Pageable pageable) {
		Sort sort = Sort.by(pageable.getSort()
			.stream()
			.map(order -> order.withProperty(ENTITY_PROPERTIES.getOrDefault(order.getProperty(), order.getProperty())))
			.toList());
		return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
	}

}
