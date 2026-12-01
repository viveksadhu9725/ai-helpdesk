package io.github.viveksadhu9725.helpdesk.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

class PageRequestsTest {

	private static final Set<String> FIELDS = Set.of("createdAt", "email", "fullName");

	private static final Sort DEFAULT = Sort.by(Direction.DESC, "createdAt");

	@Test
	void usesTheDefaultSortWithAnIdTieBreakerWhenNoSortIsGiven() {
		Pageable pageable = PageRequests.of(2, 10, null, FIELDS, DEFAULT);

		assertThat(pageable.getPageNumber()).isEqualTo(2);
		assertThat(pageable.getPageSize()).isEqualTo(10);
		assertThat(pageable.getSort()).containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
	}

	@Test
	void blankSortCountsAsNoSort() {
		assertThat(PageRequests.of(0, 20, "  ", FIELDS, DEFAULT).getSort())
			.containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
	}

	@Test
	void sortsByAnAllowedFieldAscendingByDefault() {
		assertThat(PageRequests.of(0, 20, "fullName", FIELDS, DEFAULT).getSort())
			.containsExactly(Sort.Order.asc("fullName"), Sort.Order.asc("id"));
	}

	@Test
	void acceptsTheDirectionInAnyCase() {
		assertThat(PageRequests.of(0, 20, "email,DESC", FIELDS, DEFAULT).getSort())
			.containsExactly(Sort.Order.desc("email"), Sort.Order.desc("id"));
		assertThat(PageRequests.of(0, 20, " email , asc ", FIELDS, DEFAULT).getSort())
			.containsExactly(Sort.Order.asc("email"), Sort.Order.asc("id"));
	}

	@Test
	void capsThePageSizeAtOneHundred() {
		assertThat(PageRequests.of(0, 5000, null, FIELDS, DEFAULT).getPageSize()).isEqualTo(PageRequests.MAX_SIZE);
	}

	@Test
	void rejectsAnUnknownSortField() {
		assertViolation(() -> PageRequests.of(0, 20, "passwordHash,asc", FIELDS, DEFAULT), "sort",
				"Unknown sort field 'passwordHash'. Allowed: createdAt, email, fullName.");
	}

	@Test
	void rejectsAnUnknownDirection() {
		assertViolation(() -> PageRequests.of(0, 20, "email,up", FIELDS, DEFAULT), "sort",
				"Sort direction must be 'asc' or 'desc'.");
	}

	@Test
	void rejectsTooManySortParts() {
		assertViolation(() -> PageRequests.of(0, 20, "email,asc,fullName", FIELDS, DEFAULT), "sort",
				"Sort must look like 'field' or 'field,asc' or 'field,desc'.");
	}

	@Test
	void rejectsANegativePage() {
		assertViolation(() -> PageRequests.of(-1, 20, null, FIELDS, DEFAULT), "page", "Page must be 0 or greater.");
	}

	@Test
	void rejectsAPageWhoseOffsetDoesNotFitAnInt() {
		assertViolation(() -> PageRequests.of(30_000_000, 100, null, FIELDS, DEFAULT), "page", "Page is too large.");
	}

	@Test
	void acceptsTheLargestPageWhoseOffsetFits() {
		assertThat(PageRequests.of(Integer.MAX_VALUE / 100, 100, null, FIELDS, DEFAULT).getOffset())
			.isLessThanOrEqualTo(Integer.MAX_VALUE);
	}

	@Test
	void rejectsASizeBelowOne() {
		assertViolation(() -> PageRequests.of(0, 0, null, FIELDS, DEFAULT), "size", "Size must be at least 1.");
	}

	@Test
	void reportsEveryProblemAtOnce() {
		assertThatThrownBy(() -> PageRequests.of(-1, 0, "nope", FIELDS, DEFAULT))
			.isInstanceOfSatisfying(RequestValidationException.class, ex -> assertThat(ex.getErrors())
				.extracting(FieldViolation::field)
				.containsExactly("page", "size", "sort"));
	}

	private static void assertViolation(Runnable call, String field, String message) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(RequestValidationException.class,
				ex -> assertThat(ex.getErrors()).containsExactly(new FieldViolation(field, message)));
	}

}
