package io.github.viveksadhu9725.helpdesk.ticket;

import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.ASSIGNED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.CATEGORY_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.CREATED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.ESCALATED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.FIELDS_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.PRIORITY_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.STATUS_CHANGED;
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Transient;

/**
 * Makes it hard to change a ticket without leaving a trace in its history. Only {@link Ticket} itself
 * can write its fields, so this test looks at all of its fields and methods:
 *
 * <ul>
 * <li>A new field fails until {@link #EVENTS_BY_FIELD} says which event goes with it.</li>
 * <li>A new method that changes a ticket fails until {@link #CHANGES} has an example of it.</li>
 * <li>Each example is run, and every field it changed must come with its event.</li>
 * </ul>
 *
 * <p>SQL that updates tickets past the entity is out of reach; only the repository is checked for it.
 */
class TicketAuditGuardTest {

	private static final Instant CREATED_AT = Instant.parse("2026-12-07T10:00:00Z");

	private static final Instant LATER = CREATED_AT.plusSeconds(3600);

	private static final Set<TicketEventType> NONE = Set.of();

	/** What must be recorded when a field changes. With several types, one of them is enough. */
	private static final Map<String, Set<TicketEventType>> EVENTS_BY_FIELD = Map.ofEntries(
			entry("title", Set.of(FIELDS_CHANGED)),
			entry("description", Set.of(FIELDS_CHANGED)),
			entry("status", Set.of(STATUS_CHANGED)),
			entry("resolvedAt", Set.of(STATUS_CHANGED)),
			entry("closedAt", Set.of(STATUS_CHANGED)),
			entry("priority", Set.of(PRIORITY_CHANGED)),
			entry("firstResponseDueAt", Set.of(PRIORITY_CHANGED)),
			entry("resolutionDueAt", Set.of(PRIORITY_CHANGED)),
			entry("firstResponseBreached", Set.of(PRIORITY_CHANGED, TicketEventType.SLA_BREACHED)),
			entry("resolutionBreached", Set.of(PRIORITY_CHANGED, TicketEventType.SLA_BREACHED)),
			entry("category", Set.of(CATEGORY_CHANGED)),
			entry("assignee", Set.of(ASSIGNED)),
			entry("escalatedAt", Set.of(ESCALATED)),
			entry("escalationReason", Set.of(ESCALATED)),
			// Follows from a status change or a public comment, which have events of their own.
			entry("firstRespondedAt", NONE),
			// Bookkeeping.
			entry("updatedAt", NONE),
			entry("version", NONE),
			// Never change after the ticket is created, or are computed by the database.
			entry("id", NONE),
			entry("number", NONE),
			entry("customer", NONE),
			entry("createdAt", NONE),
			entry("priorityRank", NONE),
			entry("statusRank", NONE));

	private static final User CUSTOMER = user(10L, "Asha Patel", Role.CUSTOMER);

	private static final User AGENT = user(20L, "Ravi Shah", Role.AGENT);

	/** An example of every method that changes a ticket. */
	private static final Map<String, Consumer<Ticket>> CHANGES = Map.of(
			"apply", ticket -> ticket.apply(
					TicketStateMachine.require(TicketStatus.OPEN, TicketStatus.IN_PROGRESS, TicketActor.AGENT), AGENT,
					LATER),
			"recordResponse", ticket -> ticket.recordResponse(AGENT, LATER),
			"touch", ticket -> ticket.touch(LATER),
			"assignTo", ticket -> ticket.assignTo(AGENT, AGENT, LATER),
			"changeText", ticket -> ticket.changeText("Wi-Fi is slow", "Only in the evening.", CUSTOMER, LATER),
			"changeCategory", ticket -> ticket.changeCategory(category(2L, "Technical"), AGENT, LATER),
			"changePriority", ticket -> ticket.changePriority(Priority.HIGH, dueAfterHours(20), AGENT, LATER),
			"markEscalated", ticket -> ticket.markEscalated("The exam is tomorrow.", CUSTOMER, LATER));

	@Test
	void everyFieldOfATicketIsAuditedOrNotOnPurpose() {
		assertThat(EVENTS_BY_FIELD.keySet())
			.as("A new field needs an entry in EVENTS_BY_FIELD: which event shows that it changed?")
			.containsExactlyInAnyOrderElementsOf(columns().map(Field::getName).toList());
	}

	@Test
	void everyMethodThatChangesATicketHasAnExample() {
		Set<String> methods = Arrays.stream(Ticket.class.getDeclaredMethods())
			.filter(method -> !method.isSynthetic() && !Modifier.isPrivate(method.getModifiers())
					&& !Modifier.isStatic(method.getModifiers()))
			.filter(method -> !method.isAnnotationPresent(PrePersist.class))
			.map(Method::getName)
			.filter(name -> !name.matches("(get|is)[A-Z].*|equals|hashCode|toString|takeChanges"))
			.collect(Collectors.toSet());

		assertThat(CHANGES.keySet()).as("A new method that changes a ticket needs an example in CHANGES")
			.containsExactlyInAnyOrderElementsOf(methods);
	}

	@ParameterizedTest
	@MethodSource("changes")
	void everyChangeOfAnAuditedFieldIsRecorded(String method) {
		Ticket ticket = breachedTicket();
		Map<String, Object> before = values(ticket);

		CHANGES.get(method).accept(ticket);

		Map<String, Object> after = values(ticket);
		List<String> changed = before.keySet()
			.stream()
			.filter(field -> !Objects.equals(before.get(field), after.get(field)))
			.toList();
		assertThat(changed).as("the example must change something").isNotEmpty();
		List<TicketEventType> recorded = ticket.takeChanges().stream().map(TicketChange::type).toList();
		for (String field : changed) {
			Set<TicketEventType> expected = EVENTS_BY_FIELD.get(field);
			if (!expected.isEmpty()) {
				assertThat(recorded).as("%s changed '%s', so it must record one of %s", method, field, expected)
					.containsAnyElementsOf(expected);
			}
		}
	}

	@Test
	void aNewTicketRecordsItsCreation() {
		Ticket ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM, null, CUSTOMER, AGENT,
				CREATED_AT, dueAfterHours(1));
		ReflectionTestUtils.setField(ticket, "id", 1001L);

		assertThat(ticket.takeChanges())
			.containsExactly(new TicketChange(1001L, CREATED, 20L, Role.AGENT, null, "OPEN", CREATED_AT));
		assertThat(ticket.takeChanges()).as("each change is handed over once").isEmpty();
	}

	/** Such a query changes rows without the entity, so nothing would be recorded. */
	@Test
	void theRepositoryHasNoBulkUpdates() {
		assertThat(TicketRepository.class.getMethods())
			.noneMatch(method -> method.isAnnotationPresent(Modifying.class));
	}

	private static Stream<String> changes() {
		return CHANGES.keySet().stream().sorted();
	}

	private static Stream<Field> columns() {
		return Arrays.stream(Ticket.class.getDeclaredFields())
			.filter(field -> !field.isSynthetic() && !Modifier.isStatic(field.getModifiers())
					&& !field.isAnnotationPresent(Transient.class));
	}

	private static Map<String, Object> values(Ticket ticket) {
		Map<String, Object> values = new HashMap<>();
		columns().forEach(field -> values.put(field.getName(), ReflectionTestUtils.getField(ticket, field.getName())));
		return values;
	}

	/** With breach marks, so that a change that removes them is noticed. */
	private static Ticket breachedTicket() {
		Ticket ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM,
				category(1L, "General"), CUSTOMER, CUSTOMER, CREATED_AT, dueAfterHours(0));
		ReflectionTestUtils.setField(ticket, "id", 1001L);
		ReflectionTestUtils.setField(ticket, "firstResponseBreached", true);
		ReflectionTestUtils.setField(ticket, "resolutionBreached", true);
		ticket.takeChanges();
		return ticket;
	}

	private static SlaDueTimes dueAfterHours(int hours) {
		Instant due = CREATED_AT.plus(Duration.ofHours(hours));
		return new SlaDueTimes(due, due);
	}

	private static User user(Long id, String name, Role role) {
		User user = new User("user-" + id + "@example.com", "hash", name, role);
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private static Category category(Long id, String name) {
		Category category = new Category(name, "About " + name);
		ReflectionTestUtils.setField(category, "id", id);
		return category;
	}

}
