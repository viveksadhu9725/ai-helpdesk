package io.github.viveksadhu9725.helpdesk.ticket;

import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.AI_CLASSIFIED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.ASSIGNED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.CATEGORY_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.CREATED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.ESCALATED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.FIELDS_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.PRIORITY_CHANGED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketEventType.STATUS_CHANGED;
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PostLoad;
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
 * <li>Queries that update tickets past the entity are searched for in the source code.</li>
 * </ul>
 */
class TicketAuditGuardTest {

	private static final Instant CREATED_AT = Instant.parse("2026-12-07T10:00:00Z");

	private static final Instant LATER = CREATED_AT.plusSeconds(3600);

	private static final Set<TicketEventType> NONE = Set.of();

	/** Must never change once the ticket exists. */
	private static final Set<TicketEventType> FIXED = null;

	/** What must be recorded when a field changes. With several types, one of them is enough. */
	private static final Map<String, Set<TicketEventType>> EVENTS_BY_FIELD = mapOf(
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
			entry("aiSuggestedCategory", Set.of(AI_CLASSIFIED)),
			entry("aiSuggestedPriority", Set.of(AI_CLASSIFIED)),
			entry("aiConfidence", Set.of(AI_CLASSIFIED)),
			// When the AI last answered, or last tried: it moves on a failure too, which is nothing
			// that happened to the ticket and so has no event.
			entry("aiClassifiedAt", NONE),
			// What became of the AI's opinion. Not an event of its own: AI_CLASSIFIED says what was
			// suggested, AI_SUGGESTION_ACCEPTED says somebody agreed, and the rest of the states are
			// the application talking to itself.
			entry("aiSuggestionStatus", NONE),
			// Follows from a status change or a public comment, which have events of their own.
			entry("firstRespondedAt", NONE),
			// Bookkeeping.
			entry("updatedAt", NONE),
			entry("version", NONE),
			// Computed by the database, for sorting.
			entry("priorityRank", NONE),
			entry("statusRank", NONE),
			new SimpleEntry<>("id", FIXED),
			new SimpleEntry<>("number", FIXED),
			new SimpleEntry<>("customer", FIXED),
			new SimpleEntry<>("createdAt", FIXED));

	private static final User CUSTOMER = user(10L, "Asha Patel", Role.CUSTOMER);

	private static final User AGENT = user(20L, "Ravi Shah", Role.AGENT);

	/** An example of every method that changes a ticket. */
	private static final Map<String, Consumer<Ticket>> CHANGES = Map.ofEntries(
			entry("apply", (Consumer<Ticket>) ticket -> ticket.apply(
					TicketStateMachine.require(TicketStatus.OPEN, TicketStatus.IN_PROGRESS, TicketActor.AGENT), AGENT,
					LATER)),
			entry("recordResponse", ticket -> ticket.recordResponse(AGENT, LATER)),
			entry("touch", ticket -> ticket.touch(LATER)),
			entry("assignTo", ticket -> ticket.assignTo(AGENT, AGENT, LATER)),
			entry("changeText", ticket -> ticket.changeText("Wi-Fi is slow", "Only in the evening.", CUSTOMER, LATER)),
			entry("changeCategory", ticket -> ticket.changeCategory(category(2L, "Technical"), AGENT, LATER)),
			entry("changePriority", ticket -> ticket.changePriority(Priority.HIGH, dueAfterHours(20), AGENT, LATER)),
			entry("markIfMissed", ticket -> ticket.markIfMissed(SlaDeadline.RESOLUTION, LATER)),
			entry("escalateAfterBreach", ticket -> ticket.escalateAfterBreach(Priority.HIGH, dueAfterHours(-1), LATER)),
			entry("markEscalated", ticket -> ticket.markEscalated("The exam is tomorrow.", CUSTOMER, LATER)),
			entry("startClassifying", ticket -> ticket.startClassifying()),
			entry("suggestClassification", ticket -> ticket.suggestClassification(category(2L, "Technical"),
					Priority.HIGH, new BigDecimal("0.912"), LATER)),
			entry("failClassification", ticket -> ticket.failClassification(LATER)),
			entry("acceptSuggestion", ticket -> {
				// Accepting is only meaningful once something was suggested, and the suggestion is
				// what the event names - so both halves are run here, as they are in the service.
				ticket.suggestClassification(category(2L, "Technical"), Priority.HIGH, new BigDecimal("0.912"), LATER);
				ticket.acceptSuggestion(AGENT, LATER);
			}),
			entry("rejectSuggestion", ticket -> ticket.rejectSuggestion()));

	@Test
	void everyFieldOfATicketIsAuditedOrNotOnPurpose() {
		assertThat(EVENTS_BY_FIELD.keySet())
			.as("A new field needs an entry in EVENTS_BY_FIELD: which event shows that it changed?")
			.containsExactlyInAnyOrderElementsOf(columns().map(Field::getName).toList());
	}

	/** Otherwise other classes could change a ticket without calling a method of it. */
	@Test
	void fieldsArePrivateAndNotCollections() {
		assertThat(columns()).allMatch(field -> Modifier.isPrivate(field.getModifiers())
				&& !Collection.class.isAssignableFrom(field.getType()) && !Map.class.isAssignableFrom(field.getType()));
	}

	@Test
	void everyMethodThatChangesATicketHasAnExample() {
		// A list, so that a second method with the same name is noticed.
		List<String> methods = Arrays.stream(Ticket.class.getDeclaredMethods())
			.filter(method -> !method.isSynthetic() && !Modifier.isPrivate(method.getModifiers()))
			.filter(method -> !method.isAnnotationPresent(PrePersist.class)
					&& !method.isAnnotationPresent(PostLoad.class))
			.map(Method::getName)
			.filter(name -> !name.matches("(get|is)[A-Z].*|equals|hashCode|toString|takeChanges"))
			.toList();

		assertThat(CHANGES.keySet()).as("A new method that changes a ticket needs an example in CHANGES")
			.containsExactlyInAnyOrderElementsOf(methods);
	}

	@ParameterizedTest
	@MethodSource("changes")
	void everyChangeOfAnAuditedFieldIsRecorded(String method) {
		List<String> changed = new ArrayList<>(assertRecorded(method, breachedTicket(), CHANGES.get(method)));
		changed.addAll(assertRecorded(method, overdueTicket(), CHANGES.get(method)));

		assertThat(changed).as("the example must change something").isNotEmpty();
	}

	@Test
	void everyStepOfTheWorkflowIsRecorded() {
		int steps = 0;
		for (TicketStatus from : TicketStatus.values()) {
			for (TicketStatus to : TicketStatus.values()) {
				TicketTransition step;
				try {
					step = TicketStateMachine.require(from, to, TicketActor.ADMIN);
				}
				catch (InvalidStatusTransitionException ex) {
					continue;
				}
				for (Ticket ticket : List.of(breachedTicket(), overdueTicket())) {
					ReflectionTestUtils.setField(ticket, "status", from);
					ReflectionTestUtils.setField(ticket, "resolvedAt",
							from == TicketStatus.RESOLVED ? CREATED_AT : null);
					assertThat(assertRecorded(from + " to " + to, ticket, changed -> changed.apply(step, AGENT, LATER)))
						.contains("status");
				}
				steps++;
			}
		}
		assertThat(steps).isEqualTo(8);
	}

	/** @return the fields that changed */
	private static List<String> assertRecorded(String name, Ticket ticket, Consumer<Ticket> change) {
		Map<String, Object> before = values(ticket);

		change.accept(ticket);

		Map<String, Object> after = values(ticket);
		List<String> changed = before.keySet()
			.stream()
			.filter(field -> !Objects.equals(before.get(field), after.get(field)))
			.toList();
		List<TicketChange> changes = ticket.takeChanges();
		assertThat(changes).allMatch(noted -> noted.ticketId() == 1001L && noted.at().equals(LATER));
		List<TicketEventType> recorded = changes.stream().map(TicketChange::type).toList();
		for (String field : changed) {
			Set<TicketEventType> expected = EVENTS_BY_FIELD.get(field);
			assertThat(expected).as("%s changed '%s', which must never change", name, field).isNotNull();
			if (!expected.isEmpty()) {
				assertThat(recorded).as("%s changed '%s', so it must record one of %s", name, field, expected)
					.containsAnyElementsOf(expected);
			}
		}
		return changed;
	}

	@Test
	void theCurrentValueAgainIsNotRecorded() {
		Ticket ticket = breachedTicket();

		ticket.assignTo(null, AGENT, LATER);
		ticket.changeText(ticket.getTitle(), ticket.getDescription(), CUSTOMER, LATER);
		ticket.changeCategory(category(1L, "General"), AGENT, LATER);
		ticket.changePriority(Priority.MEDIUM, dueAfterHours(5), AGENT, LATER);

		assertThat(ticket.takeChanges()).isEmpty();
	}

	@Test
	void aNewTicketRecordsItsCreation() {
		Ticket ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM, null, CUSTOMER, AGENT,
				CREATED_AT, dueAfterHours(1));
		ReflectionTestUtils.setField(ticket, "id", 1001L);

		assertThat(ticket.takeChanges())
			.containsExactly(new TicketChange(1001L, CREATED, 20L, Role.AGENT, null, "OPEN", CREATED_AT, null));
		assertThat(ticket.takeChanges()).as("each change is handed over once").isEmpty();
	}

	/** Saving a comment writes COMMENTED. An edited one would do that again, which would be wrong. */
	@Test
	void commentsCannotBeEdited() {
		assertThat(TicketComment.class.getDeclaredFields())
			.filteredOn(field -> !Modifier.isStatic(field.getModifiers()) && !field.getName().equals("id"))
			.allMatch(field -> field.isAnnotationPresent(Column.class) ? !field.getAnnotation(Column.class).updatable()
					: !field.getAnnotation(JoinColumn.class).updatable());
	}

	/**
	 * Such a query changes rows without the entity, so nothing would be recorded. Load the tickets and
	 * change them one by one instead.
	 */
	@Test
	void noQueryUpdatesTicketsPastTheEntity() throws IOException {
		Pattern bulkUpdate = Pattern.compile("(?i)\\bupdate\\s+(only\\s+)?(public\\.)?\"?tickets?\\b"
				+ "|UpdateSpecification|CriteriaUpdate|JpaCriteriaUpdate");
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			List<Path> sources = files.filter(file -> file.toString().endsWith(".java")).toList();
			assertThat(sources).hasSizeGreaterThan(50);
			assertThat(sources).allSatisfy(source -> assertThat(withoutComments(Files.readString(source)))
				.doesNotContainPattern(bulkUpdate));
		}
	}

	private static String withoutComments(String source) {
		return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)^\\s*//.*$", "");
	}

	@SafeVarargs
	private static Map<String, Set<TicketEventType>> mapOf(Map.Entry<String, Set<TicketEventType>>... entries) {
		Map<String, Set<TicketEventType>> map = new HashMap<>();
		for (Map.Entry<String, Set<TicketEventType>> entry : entries) {
			assertThat(map).doesNotContainKey(entry.getKey());
			map.put(entry.getKey(), entry.getValue());
		}
		return map;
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
		Ticket ticket = overdueTicket();
		ReflectionTestUtils.setField(ticket, "firstResponseBreached", true);
		ReflectionTestUtils.setField(ticket, "resolutionBreached", true);
		ticket.rememberAuditedValues();
		return ticket;
	}

	/** Both deadlines are missed and not marked yet, so that a change that marks them is noticed. */
	private static Ticket overdueTicket() {
		Ticket ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM,
				category(1L, "General"), CUSTOMER, CUSTOMER, CREATED_AT, dueAfterHours(0));
		ReflectionTestUtils.setField(ticket, "id", 1001L);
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
