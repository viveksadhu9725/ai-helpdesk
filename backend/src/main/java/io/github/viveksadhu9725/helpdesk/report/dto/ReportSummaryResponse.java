package io.github.viveksadhu9725.helpdesk.report.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** How the helpdesk did in one period. docs/API.md says exactly which tickets each number counts. */
public record ReportSummaryResponse(
		@Schema(description = "Start of the period, included")
		Instant from,

		@Schema(description = "End of the period, not included")
		Instant to,

		@Schema(description = "What happened in the period, whenever the tickets were created")
		TicketCounts tickets,

		@Schema(description = "Tickets created in the period, by their status now",
				example = "{\"OPEN\": 3, \"IN_PROGRESS\": 4, \"WAITING_ON_CUSTOMER\": 1, \"RESOLVED\": 3, \"CLOSED\": 7}")
		Map<TicketStatus, Long> byStatus,

		@Schema(description = "Tickets created in the period, by their priority now",
				example = "{\"LOW\": 4, \"MEDIUM\": 5, \"HIGH\": 6, \"URGENT\": 3}")
		Map<Priority, Long> byPriority,

		@Schema(description = "Tickets created in the period, by their category now. Every active category, inactive "
				+ "ones with tickets, and `Uncategorised` (without an id) at the end")
		List<CategoryCount> byCategory,

		@Schema(description = "From creation to the first response, for the first responses given in the period")
		TimeTaken firstResponseTime,

		@Schema(description = "From creation to the solution, for the tickets resolved in the period")
		TimeTaken resolutionTime,

		@Schema(description = "Missed deadlines of the tickets created in the period")
		Sla sla,

		Escalations escalations,

		@Schema(description = "Unfinished tickets at this moment, whatever the period")
		CurrentTickets current,

		@Schema(description = "Every active agent and admin, by name, also those without any tickets")
		List<AgentWork> agents) {

	public record TicketCounts(
			@Schema(example = "18")
			long created,

			@Schema(description = "Resolved in the period and not reopened since", example = "8")
			long resolved,

			@Schema(description = "Closed in the period, after a solution or by cancelling", example = "7")
			long closed,

			@Schema(description = "Closed in the period without a solution", example = "3")
			long cancelled,

			@Schema(description = "Not resolved and not cancelled at the end of the period", example = "11")
			long backlog) {
	}

	public record CategoryCount(
			@Schema(description = "null for tickets without a category", example = "2", nullable = true)
			Long categoryId,

			@Schema(example = "Billing / Fees")
			String name,

			@Schema(example = "7")
			long count) {
	}

	public record TimeTaken(
			@Schema(description = "How many tickets the two times are about. When it is 0, the times are 0 too",
					example = "13")
			long count,

			@Schema(example = "267.7")
			double averageMinutes,

			@Schema(description = "Half of the tickets were faster, half slower", example = "40.0")
			double medianMinutes) {
	}

	public record Sla(BreachRate firstResponse, BreachRate resolution) {
	}

	public record BreachRate(
			@Schema(description = "Tickets that have met or missed this deadline. Not those that still have time, nor "
					+ "those cancelled in time without an answer", example = "15")
			long eligible,

			@Schema(example = "4")
			long breached,

			@Schema(description = "breached / eligible in percent, 0 when nothing is eligible", example = "26.7")
			double breachedPercent) {

		/** Counts the percentage, with one decimal. */
		public static BreachRate of(long eligible, long breached) {
			return new BreachRate(eligible, breached,
					eligible == 0 ? 0 : Math.round(1000.0 * breached / eligible) / 10.0);
		}

	}

	public record Escalations(
			@Schema(description = "Tickets that their customer escalated in the period", example = "2")
			long byCustomers,

			@Schema(description = "How often a missed deadline raised a priority in the period; can be more than once "
					+ "for a ticket", example = "4")
			long bySystem) {
	}

	public record CurrentTickets(
			@Schema(description = "OPEN, IN_PROGRESS or WAITING_ON_CUSTOMER", example = "11")
			long active,

			@Schema(description = "Active tickets that nobody has", example = "4")
			long unassigned,

			@Schema(description = "Active tickets that missed a deadline", example = "5")
			long breached) {
	}

	public record AgentWork(
			@Schema(example = "3")
			long id,

			@Schema(example = "Ravi Kumar")
			String fullName,

			@Schema(description = "Their tickets that are OPEN now", example = "1")
			long open,

			@Schema(description = "Their tickets that are IN_PROGRESS now", example = "1")
			long inProgress,

			@Schema(description = "Their tickets that are WAITING_ON_CUSTOMER now", example = "1")
			long waitingOnCustomer,

			@Schema(description = "Their tickets that were resolved in the period", example = "4")
			long resolved,

			@Schema(description = "From creation to the solution, for those resolved tickets. 0 when there are none",
					example = "975.0")
			double averageResolutionMinutes) {
	}

}
