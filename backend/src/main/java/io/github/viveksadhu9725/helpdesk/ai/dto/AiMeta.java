package io.github.viveksadhu9725.helpdesk.ai.dto;

import java.util.Map;

/**
 * What the AI service answers at {@code GET /v1/meta}: what it is running with.
 *
 * <p>Used at startup to write one line into the backend's own log saying which provider the service
 * it is pointed at is using. A backend talking to a service that answers from a script would
 * otherwise look exactly like one talking to a real model.
 *
 * <p>Unknown properties are ignored, so the AI service may add a field without this record having
 * to change on the same day.
 *
 * @param provider gemini, ollama or fake
 * @param models the two models it was configured with
 * @param embeddingDimensions how many numbers an embedding has, matching the database column
 * @param promptVersions the newest version of each feature's prompt, empty while there are none
 */
public record AiMeta(String provider, Models models, int embeddingDimensions, Map<String, String> promptVersions) {

	/**
	 * @param chat the model that writes
	 * @param embedding the model that turns text into numbers
	 */
	public record Models(String chat, String embedding) {
	}

	/** For a log line: the provider and the model that answers, in one short phrase. */
	public String shortDescription() {
		String chat = models == null ? null : models.chat();
		return chat == null || chat.isBlank() ? String.valueOf(provider) : provider + " (" + chat + ")";
	}

}
