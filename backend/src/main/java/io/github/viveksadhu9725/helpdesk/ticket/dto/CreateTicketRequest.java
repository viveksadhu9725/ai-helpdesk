package io.github.viveksadhu9725.helpdesk.ticket.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * A new ticket. Surrounding whitespace is removed from both texts before validation, so a blank
 * text fails the length rule. The service decides who may send {@code priority} and
 * {@code customerId}.
 *
 * <p>Lengths are counted in code points, not with {@code @Size}: PostgreSQL counts an emoji as one
 * character, {@code String.length()} as two, and both sides must agree on what is too short.
 */
public record CreateTicketRequest(
		@Schema(example = "Fee receipt shows the wrong amount", minLength = 5, maxLength = 150)
		@NotNull(message = "Title is required.")
		@CodePointLength(min = 5, max = 150, message = "Title must be 5 to 150 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Title must not contain invalid characters.")
		String title,

		@Schema(example = "I paid 12,000 on 1 December, but the receipt says 10,000.", minLength = 10, maxLength = 5000)
		@NotNull(message = "Description is required.")
		@CodePointLength(min = 10, max = 5000, message = "Description must be 10 to 5000 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Description must not contain invalid characters.")
		String description,

		@Schema(example = "2", nullable = true, description = "An active category. Leave it out when unsure.")
		Long categoryId,

		@Schema(example = "HIGH", nullable = true,
				description = "Agents and admins only; a customer who sends it gets a 400. MEDIUM if left out.")
		Priority priority,

		@Schema(example = "7", nullable = true, description = "Agents and admins only, and required for them: the "
				+ "active customer the ticket is for. A customer who sends it gets a 400.")
		Long customerId) {

	/**
	 * PostgreSQL can't store U+0000 in text. Half of a surrogate pair (an emoji cut in two) is not a
	 * character either and would be saved as a question mark; whole emoji match.
	 */
	public static final String STORABLE = "[^\\x00\\x{D800}-\\x{DFFF}]*";

	public CreateTicketRequest {
		title = title == null ? null : title.strip();
		description = description == null ? null : description.strip();
	}

	/** Leaves out the customer's own words, so a request can be logged safely. */
	@Override
	public String toString() {
		return "CreateTicketRequest[categoryId=" + categoryId + ", priority=" + priority + ", customerId=" + customerId
				+ "]";
	}

}
