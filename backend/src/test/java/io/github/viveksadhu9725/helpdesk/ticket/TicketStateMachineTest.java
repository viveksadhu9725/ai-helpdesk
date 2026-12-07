package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.viveksadhu9725.helpdesk.common.error.ErrorCode;
import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;

class TicketStateMachineTest {

	/**
	 * Who may move a ticket from the status of the row to the status of the column: C = the customer
	 * it belongs to, A = agent, D = admin, S = the system itself, - = nobody. Other customers never.
	 *
	 * <p>Written by hand, apart from the code under test. Every pair of statuses needs a cell here: a
	 * new status fails the test until its row and column are filled in.
	 */
	private static final String DECISIONS = """
			from                 OPEN  IN_PROGRESS  WAITING_ON_CUSTOMER  RESOLVED  CLOSED
			OPEN                 -     AD           -                    -         CD
			IN_PROGRESS          -     -            AD                   AD        -
			WAITING_ON_CUSTOMER  -     ADS          -                    AD        -
			RESOLVED             -     CAD          -                    -         CDS
			CLOSED               -     -            -                    -         -
			""";

	@ParameterizedTest(name = "{2}: {0} -> {1}")
	@MethodSource("everyStatusPairAndActor")
	void everyMoveIsAllowedOrRefusedAsDecided(TicketStatus from, TicketStatus to, TicketActor actor) {
		if (isAllowed(from, to, actor)) {
			TicketTransition transition = TicketStateMachine.require(from, to, actor);

			assertThat(transition.from()).isEqualTo(from);
			assertThat(transition.to()).isEqualTo(to);
		}
		else {
			assertThatExceptionOfType(InvalidStatusTransitionException.class)
				.isThrownBy(() -> TicketStateMachine.require(from, to, actor))
				.satisfies(ex -> assertThat(ex.getCode()).isEqualTo(ErrorCode.INVALID_STATUS_TRANSITION));
		}
	}

	static Stream<Arguments> everyStatusPairAndActor() {
		return Arrays.stream(TicketStatus.values())
			.flatMap(from -> Arrays.stream(TicketStatus.values())
				.flatMap(to -> Arrays.stream(TicketActor.values()).map(actor -> Arguments.of(from, to, actor))));
	}

	@Test
	void aRefusalSaysWhatIsAllowedInstead() {
		assertThatExceptionOfType(InvalidStatusTransitionException.class)
			.isThrownBy(() -> TicketStateMachine.require(TicketStatus.RESOLVED, TicketStatus.OPEN, TicketActor.ADMIN))
			.withMessage("A ticket can't go from RESOLVED to OPEN. From RESOLVED you can move it to: "
					+ "IN_PROGRESS, CLOSED.");
		assertThatExceptionOfType(InvalidStatusTransitionException.class)
			.isThrownBy(() -> TicketStateMachine.require(TicketStatus.OPEN, TicketStatus.CLOSED, TicketActor.AGENT))
			.withMessage("You can't move a ticket from OPEN to CLOSED. From OPEN you can move it to: IN_PROGRESS.");
		assertThatExceptionOfType(InvalidStatusTransitionException.class)
			.isThrownBy(() -> TicketStateMachine.require(TicketStatus.CLOSED, TicketStatus.OPEN, TicketActor.ADMIN))
			.withMessage("A ticket can't go from CLOSED to OPEN. From CLOSED you can't move it.");
	}

	private static boolean isAllowed(TicketStatus from, TicketStatus to, TicketActor actor) {
		List<List<String>> table = DECISIONS.lines().map(line -> List.of(line.split("\\s+"))).toList();
		int column = table.getFirst().indexOf(to.name());
		List<String> row = table.stream().filter(line -> line.getFirst().equals(from.name())).findFirst().orElse(null);
		assertThat(row != null && column > 0).as("DECISIONS must say who may move a ticket from %s to %s", from, to)
			.isTrue();
		return switch (actor) {
			case OWNER -> row.get(column).contains("C");
			case OTHER_CUSTOMER -> false;
			case AGENT -> row.get(column).contains("A");
			case ADMIN -> row.get(column).contains("D");
			case SYSTEM -> row.get(column).contains("S");
		};
	}

}
