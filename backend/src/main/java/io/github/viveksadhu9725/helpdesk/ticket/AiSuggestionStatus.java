package io.github.viveksadhu9725.helpdesk.ticket;

/**
 * What became of the AI's opinion about a ticket. Stored in {@code tickets.ai_suggestion_status},
 * whose check constraint lists exactly these names, so a value added here needs a migration too.
 *
 * <p>The order is the order of the constraint, not the order things happen in: a ticket goes
 * {@code NONE → PENDING →} one of the last four, and never back.
 */
public enum AiSuggestionStatus {

	/** Nobody has asked the AI about this ticket. Also what a deployment with the AI switched off shows. */
	NONE,

	/**
	 * The AI has been asked and has not answered yet. Written and committed before the call goes out, so
	 * that a crash in the middle of one can be told apart from a ticket nobody ever asked about.
	 */
	PENDING,

	/** The AI answered and an agent has not decided about it yet. */
	SUGGESTED,

	/** The category and priority on the ticket are the ones the AI chose. */
	ACCEPTED,

	/**
	 * An agent looked at the suggestion and did not want it. The suggested values are kept, so the
	 * ticket can still show what was turned down - and so the share of suggestions people accept can
	 * be counted.
	 */
	REJECTED,

	/** The AI was asked and could not answer. Nothing on the ticket was changed. */
	FAILED;

	/** Whether an agent can still accept or reject this. */
	public boolean isOpenForDecision() {
		return this == SUGGESTED;
	}

}
