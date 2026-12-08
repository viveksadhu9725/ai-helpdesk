package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.ticket.PastTicket;
import io.github.viveksadhu9725.helpdesk.ticket.Ticket;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/** The content of the demo files, without a database. */
class DemoTicketsTest {

	private static final Instant MIDNIGHT = Instant.parse("2026-12-09T00:00:00Z");

	/** Those of migration V5. */
	private static final List<String> CATEGORIES = List.of("General", "Billing / Fees", "Technical", "Academics",
			"Facilities", "Account");

	private static final PastTicket.Rules RULES = new PastTicket.Rules(DemoTicketsTest::dueTimes,
			DemoContent.AUTO_CLOSE_DAYS, DemoContent.REOPEN_DAYS);

	private static final DemoContent CONTENT = DemoContent.load();

	/** The app can be started at any time of the day, and the demo must look the same. */
	@ParameterizedTest
	@MethodSource("everyHalfHour")
	void theDemoLooksTheSameWheneverItStarts(Instant now) {
		List<Ticket> tickets = replay(now).stream().map(PastTicket::ticket).toList();

		assertThat(tickets).allSatisfy(ticket -> assertThat(ticket.getUpdatedAt()).isBeforeOrEqualTo(now));
		assertThat(count(tickets, Ticket::getStatus)).isEqualTo(count(replayedAtMidnight(), Ticket::getStatus));
	}

	@Test
	void thereAreAboutEightyTicketsOfEveryKind() {
		List<Ticket> tickets = replayedAtMidnight();

		assertThat(tickets).hasSizeBetween(78, 88);
		assertThat(count(tickets, Ticket::getStatus)).containsOnlyKeys(TicketStatus.values())
			.allSatisfy((status, count) -> assertThat(count).isGreaterThanOrEqualTo(5));
		assertThat(count(tickets, Ticket::getPriority)).containsOnlyKeys(Priority.values())
			.allSatisfy((priority, count) -> assertThat(count).isGreaterThanOrEqualTo(5));
		assertThat(count(tickets, ticket -> ticket.getCategory() == null ? "none" : ticket.getCategory().getName()))
			.hasSize(7)
			.allSatisfy((category, count) -> assertThat(count).isGreaterThanOrEqualTo(4));
		assertThat(tickets).extracting(ticket -> ticket.getCustomer().getFullName())
			.containsAll(people(Role.CUSTOMER).toList());
		assertThat(tickets).filteredOn(ticket -> ticket.getAssignee() != null)
			.extracting(ticket -> ticket.getAssignee().getFullName())
			.containsAll(people(Role.AGENT).toList());
	}

	@Test
	void someDeadlinesAreMissedButMostAreMet() {
		List<Ticket> tickets = replayedAtMidnight();

		assertThat(tickets).filteredOn(Ticket::isFirstResponseBreached).hasSizeBetween(4, 15);
		assertThat(tickets).filteredOn(Ticket::isResolutionBreached).hasSizeBetween(4, 15);
		assertThat(tickets).filteredOn(ticket -> ticket.getEscalatedAt() != null).hasSizeBetween(4, 10);
		assertThat(tickets).filteredOn(active().and(ticket -> ticket.getAssignee() == null)).hasSizeBetween(4, 12);
		assertThat(tickets).filteredOn(active().and(ticket -> ticket.isResolutionBreached())).hasSizeBetween(2, 6);
	}

	@Test
	void theLastDaysAreTheBusiest() {
		List<Instant> created = replayedAtMidnight().stream().map(Ticket::getCreatedAt).toList();

		assertThat(created).allMatch(at -> at.isAfter(MIDNIGHT.minus(Duration.ofDays(61))));
		assertThat(created).anyMatch(at -> at.isBefore(MIDNIGHT.minus(Duration.ofDays(55))));
		assertThat(created).anyMatch(at -> at.isAfter(MIDNIGHT.minus(Duration.ofHours(1))));
		assertThat(created).filteredOn(at -> at.isAfter(MIDNIGHT.minus(Duration.ofDays(3)))).hasSizeGreaterThan(20);
	}

	/** Otherwise a typing mistake would quietly leave a ticket without its category. */
	@Test
	void everyCategoryExists() {
		Stream<String> later = CONTENT.tickets()
			.stream()
			.filter(ticket -> ticket.then() != null)
			.flatMap(ticket -> ticket.then().stream())
			.filter(step -> step.action().equals("category"))
			.map(DemoTicket.Step::to);

		assertThat(later).isNotEmpty().allMatch(CATEGORIES::contains);
		assertThat(CONTENT.tickets()).extracting(DemoTicket::category)
			.filteredOn(Objects::nonNull)
			.allMatch(CATEGORIES::contains);
	}

	@Test
	void nobodyActsBeforeTheirAccountExists() {
		assertThat(CONTENT.people().values()).allMatch(person -> person.joined() > 61);
	}

	@Test
	void emailAddressesCanNeverBelongToAnyone() {
		assertThat(CONTENT.people().keySet()).extracting(DemoContent::email)
			.allMatch(email -> email.matches("[a-z]+\\.[a-z]+@northbridge\\.example"));
	}

	@ParameterizedTest
	@CsvSource({ "20m ago, 2026-12-09T07:40:00Z", "2d 4h 5m ago, 2026-12-07T03:55:00Z",
			// 8 December, half past one in the afternoon in India.
			"1d ago at 13:30, 2026-12-08T08:00:00Z" })
	void timesAreCountedBackFromNow(String when, Instant expected) {
		assertThat(DemoTimes.createdAt(when, Instant.parse("2026-12-09T08:00:00Z"))).isEqualTo(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "yesterday", "20 ago", "3d", "3d ago at 25:00", "2h ago at 10:00", "ago" })
	void aTypingMistakeInATimeIsAnError(String when) {
		assertThatIllegalArgumentException().isThrownBy(() -> DemoTimes.createdAt(when, MIDNIGHT))
			.withMessageContaining("'" + when + "'");
	}

	private static Stream<Instant> everyHalfHour() {
		return IntStream.range(0, 48).mapToObj(half -> MIDNIGHT.plus(Duration.ofMinutes(30L * half)));
	}

	private static List<Ticket> replayedAtMidnight() {
		return replay(MIDNIGHT).stream().map(PastTicket::ticket).toList();
	}

	private static List<PastTicket> replay(Instant now) {
		Map<String, User> people = new HashMap<>();
		CONTENT.people().forEach((key, person) -> {
			User user = new User(DemoContent.email(key), "hash", person.name(), person.role());
			ReflectionTestUtils.setField(user, "id", people.size() + 1L);
			people.put(key, user);
		});
		Map<String, Category> categories = new HashMap<>();
		for (String name : CATEGORIES) {
			Category category = new Category(name, "");
			ReflectionTestUtils.setField(category, "id", categories.size() + 1L);
			categories.put(name, category);
		}
		return CONTENT.tickets()
			.stream()
			.map(story -> story.replay(RULES, people, categories, now))
			.toList();
	}

	private static SlaDueTimes dueTimes(Priority priority, Instant from) {
		int[] minutes = switch (priority) {
			case LOW -> new int[] { 1440, 7200 };
			case MEDIUM -> new int[] { 480, 4320 };
			case HIGH -> new int[] { 120, 1440 };
			case URGENT -> new int[] { 30, 240 };
		};
		return new SlaDueTimes(from.plus(Duration.ofMinutes(minutes[0])), from.plus(Duration.ofMinutes(minutes[1])));
	}

	private static <K> Map<K, Long> count(List<Ticket> tickets, Function<Ticket, K> by) {
		return tickets.stream().collect(Collectors.groupingBy(by, Collectors.counting()));
	}

	private static Predicate<Ticket> active() {
		return ticket -> Arrays.asList(TicketStatus.OPEN, TicketStatus.IN_PROGRESS, TicketStatus.WAITING_ON_CUSTOMER)
			.contains(ticket.getStatus());
	}

	private static Stream<String> people(Role role) {
		return CONTENT.people().values().stream().filter(person -> person.role() == role).map(DemoContent.DemoPerson::name);
	}

}
