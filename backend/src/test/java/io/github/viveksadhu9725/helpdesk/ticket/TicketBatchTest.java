package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.CannotCreateTransactionException;

import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;
import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Summary;

class TicketBatchTest {

	private final TicketBatch batch = new TicketBatch("Test job", 2, Outcome.CLOSED, Outcome.BUSY);

	private final List<Long> handled = new ArrayList<>();

	private final List<Integer> pages = new ArrayList<>();

	@Test
	void handlesEveryTicketOnceInPagesOfTheGivenSize() {
		Summary summary = batch.run(tickets(5), id -> {
			handled.add(id);
			return List.of(Outcome.CLOSED);
		}).orElseThrow();

		assertThat(handled).containsExactly(1L, 2L, 3L, 4L, 5L);
		assertThat(pages).containsExactly(2, 2, 1);
		assertThat(summary.checked()).isEqualTo(5);
		assertThat(summary.count(Outcome.CLOSED)).isEqualTo(5);
	}

	/** A whole page of them must not stop the pages after it either. */
	@Test
	void goesOnAfterTicketsThatFail() {
		Summary summary = batch.run(tickets(5), id -> {
			if (id <= 3) {
				throw new IllegalStateException("broken");
			}
			return List.of(Outcome.CLOSED);
		}).orElseThrow();

		assertThat(summary.failed()).isEqualTo(3);
		assertThat(summary.count(Outcome.CLOSED)).isEqualTo(2);
	}

	/** Waiting for a connection once per ticket could take hours. */
	@Test
	void givesUpWhenTheDatabaseIsGone() {
		assertThatExceptionOfType(CannotCreateTransactionException.class)
			.isThrownBy(() -> batch.run(tickets(5), id -> {
				handled.add(id);
				throw new CannotCreateTransactionException("no connection");
			}));

		assertThat(handled).containsExactly(1L);
		assertThat(batch.run(tickets(0), id -> List.of())).as("the next run can start").isPresent();
	}

	/** Otherwise nobody could see which ticket it is, or how far the run came. */
	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void theLogNamesBusyTicketsAndARunThatStopped(CapturedOutput output) {
		assertThatIllegalStateException().isThrownBy(() -> batch.run((afterId, limit) -> {
			if (afterId > 0) {
				throw new IllegalStateException("the search failed");
			}
			return List.of(1L, 7L);
		}, id -> List.of(id == 7 ? Outcome.BUSY : Outcome.CLOSED)));

		assertThat(output).contains("Test job: somebody is changing the ticket with id 7")
			.contains("Test job: stopped early. So far: checked 2, closed 1, busy 1, failed 0");
	}

	@Test
	void aSecondRunDoesNotStartWhileOneIsRunning() {
		List<Optional<Summary>> second = new ArrayList<>();

		batch.run(tickets(1), id -> {
			second.add(batch.run(tickets(1), other -> List.of(Outcome.CLOSED)));
			return List.of();
		});

		assertThat(second).containsExactly(Optional.empty());
		assertThat(batch.run(tickets(1), id -> List.of())).isPresent();
	}

	@Test
	void theSummaryCountsWhatTheJobDoes() {
		Summary summary = batch
			.run(tickets(3), id -> List.of(id == 2 ? Outcome.BUSY : Outcome.CLOSED))
			.orElseThrow();

		assertThat(summary.text()).isEqualTo("checked 3, closed 2, busy 1, failed 0");
	}

	@Test
	void thePageSizeMustBePositive() {
		assertThatIllegalArgumentException().isThrownBy(() -> new TicketBatch("Test job", 0))
			.withMessageContaining("helpdesk.jobs.page-size");
	}

	private TicketBatch.Finder tickets(int count) {
		return (afterId, limit) -> {
			List<Long> page = LongStream.rangeClosed(afterId + 1, count).limit(limit).boxed().toList();
			pages.add(page.size());
			return page;
		};
	}

}
