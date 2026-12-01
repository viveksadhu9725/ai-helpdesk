package io.github.viveksadhu9725.helpdesk.common.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

/**
 * Turns the {@code page}, {@code size} and {@code sort} query parameters of a list endpoint into a
 * {@link Pageable}, accepting only what the endpoint allows.
 *
 * <p>I parse these myself instead of letting Spring bind a {@code Pageable}: Spring passes any
 * {@code sort} value through to the query, and an unknown property only fails inside the
 * repository, as a 500. Here an unknown field is a clear 400 before any query runs, and a client
 * can't sort by a column it shouldn't see (such as the password hash).
 */
public final class PageRequests {

	public static final int DEFAULT_SIZE = 20;

	/** Larger requests are capped, so one call can't load a whole table. */
	public static final int MAX_SIZE = 100;

	/** Every sort ends with the id, so rows with the same value keep a stable order across pages. */
	static final String TIE_BREAKER = "id";

	private PageRequests() {
	}

	/**
	 * @param page the page number, 0 or greater
	 * @param size the page size, 1 or greater; values above {@link #MAX_SIZE} are capped
	 * @param sort {@code field} or {@code field,asc|desc} (direction in any case, ascending by
	 * default), or null / blank for {@code defaultSort}
	 * @param sortableFields the entity properties a client may sort by
	 * @throws RequestValidationException listing every invalid parameter
	 */
	public static Pageable of(int page, int size, String sort, Set<String> sortableFields, Sort defaultSort) {
		List<FieldViolation> errors = new ArrayList<>();
		if (page < 0) {
			errors.add(new FieldViolation("page", "Page must be 0 or greater."));
		}
		if (size < 1) {
			errors.add(new FieldViolation("size", "Size must be at least 1."));
		}
		int cappedSize = Math.min(size, MAX_SIZE);
		// Spring Data passes the row offset (page x size) to the query as an int.
		if (page > 0 && size > 0 && (long) page * cappedSize > Integer.MAX_VALUE) {
			errors.add(new FieldViolation("page", "Page is too large."));
		}
		Sort.Order order = null;
		if (sort == null || sort.isBlank()) {
			order = Objects.requireNonNull(defaultSort.iterator().next(), "defaultSort must not be empty");
		}
		else {
			try {
				order = parse(sort, sortableFields);
			}
			catch (IllegalArgumentException ex) {
				errors.add(new FieldViolation("sort", ex.getMessage()));
			}
		}
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}
		Sort fullSort = Sort.by(order, new Sort.Order(order.getDirection(), TIE_BREAKER));
		return PageRequest.of(page, cappedSize, fullSort);
	}

	private static Sort.Order parse(String sort, Set<String> sortableFields) {
		String[] parts = sort.split(",", -1);
		if (parts.length > 2) {
			throw new IllegalArgumentException("Sort must look like 'field' or 'field,asc' or 'field,desc'.");
		}
		String field = parts[0].strip();
		if (!sortableFields.contains(field)) {
			throw new IllegalArgumentException("Unknown sort field '" + field + "'. Allowed: "
					+ String.join(", ", new TreeSet<>(sortableFields)) + ".");
		}
		Direction direction = Direction.ASC;
		if (parts.length == 2) {
			direction = switch (parts[1].strip().toLowerCase(Locale.ROOT)) {
				case "asc" -> Direction.ASC;
				case "desc" -> Direction.DESC;
				default -> throw new IllegalArgumentException("Sort direction must be 'asc' or 'desc'.");
			};
		}
		return new Sort.Order(direction, field);
	}

}
