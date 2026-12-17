package io.github.viveksadhu9725.helpdesk.ai.dto;

import java.util.List;

/**
 * What the backend asks {@code POST /v1/classify}: one ticket and every category it could be put in.
 *
 * <p>The categories are sent with the request rather than being known to the AI service, because they
 * belong to this database and an admin can add one at any moment. It also means the AI service holds
 * no copy of them that could go stale, and the ids it may answer with are exactly the ids that were
 * sent.
 *
 * @param title the ticket's title, as the customer wrote it
 * @param description the ticket's description, unchanged
 * @param categories the active categories. An empty list is legal and means no category can be
 * chosen; the AI service answers that without calling a model at all
 */
public record ClassifyRequest(String title, String description, List<Choice> categories) {

	/**
	 * One category the ticket may be put in.
	 *
	 * @param description what belongs in it. This is what the model reads to choose, which is why the
	 * column exists
	 */
	public record Choice(Long id, String name, String description) {
	}

}
