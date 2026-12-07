package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

class TicketTest {

	private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");

	@Test
	void ticketsAreEqualWhenTheyAreTheSameRow() {
		assertThat(withId(1001L)).isEqualTo(withId(1001L)).hasSameHashCodeAs(withId(1001L));
		assertThat(withId(1001L)).isNotEqualTo(withId(1002L));
	}

	@Test
	void unsavedTicketsAreOnlyEqualToThemselves() {
		Ticket unsaved = withId(null);

		assertThat(unsaved).isEqualTo(unsaved).isNotEqualTo(withId(null));
	}

	@Test
	void customerTextIsLeftOutOfLogs() {
		assertThat(withId(1001L).toString()).contains("1001", "OPEN").doesNotContain("secret");
		assertThat(new CreateTicketRequest("A secret title", "A secret description", 3L, null, null).toString())
			.contains("categoryId=3")
			.doesNotContain("secret");
	}

	private static Ticket withId(Long id) {
		User customer = new User("asha@example.com", "hash", "Asha", Role.CUSTOMER);
		Ticket ticket = new Ticket("A secret title", "A secret description", Priority.LOW, null, customer, customer,
				NOW, new SlaDueTimes(NOW, NOW));
		ReflectionTestUtils.setField(ticket, "id", id);
		return ticket;
	}

}
