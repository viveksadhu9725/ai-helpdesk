package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * {@code ai.llm_calls}, from migration V16. The AI service writes these rows; the backend only owns
 * the migration, so that the database keeps a single history. The tests are here because the shape
 * of the table is a promise the two services share, and a promise nobody checks is a guess.
 */
@IntegrationTest
@Transactional
class LlmCallsTableTest {

	private static final String INSERT = """
			insert into ai.llm_calls
			    (feature, provider, model, prompt_version, latency_ms, input_tokens, output_tokens, success, error)
			values (?, ?, ?, ?, ?, ?, ?, ?, ?)""";

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void aCallIsRecordedWithEverythingNeededToExplainIt() {
		jdbc.update(INSERT, "classify", "gemini", "gemini-3.5-flash-lite", "classify_v1", 742, 310, 48, true, null);

		Map<String, Object> row = jdbc.queryForMap("select * from ai.llm_calls order by id desc limit 1");

		assertThat(row).containsEntry("feature", "classify")
			.containsEntry("provider", "gemini")
			.containsEntry("model", "gemini-3.5-flash-lite")
			.containsEntry("prompt_version", "classify_v1")
			.containsEntry("latency_ms", 742)
			.containsEntry("input_tokens", 310)
			.containsEntry("output_tokens", 48)
			.containsEntry("success", true)
			.containsEntry("error", null);
		assertThat(row.get("created_at")).isNotNull();
	}

	/** An embedding call has no prompt and no answer to count tokens in, so most of it is empty. */
	@Test
	void aCallWithNothingToCountIsStillRecorded() {
		jdbc.update(INSERT, "embed", "ollama", "nomic-embed-text", null, 95, null, null, true, null);

		Map<String, Object> row = jdbc.queryForMap("select * from ai.llm_calls order by id desc limit 1");

		assertThat(row).containsEntry("prompt_version", null)
			.containsEntry("input_tokens", null)
			.containsEntry("output_tokens", null);
	}

	@Test
	void aFailedCallIsRecordedWithWhatWentWrong() {
		jdbc.update(INSERT, "chat", "fake", "scripted", "assistant_v1", 20_000, null, null, false, "timeout");

		Map<String, Object> row = jdbc.queryForMap("select * from ai.llm_calls order by id desc limit 1");

		assertThat(row).containsEntry("success", false).containsEntry("error", "timeout");
	}

	/**
	 * A row saying only that something failed explains nothing, and the whole point of the table is
	 * to explain. The AI service always has a reason, because it is the thing that caught the error.
	 */
	@Test
	void aFailureWithoutAReasonIsRefused() {
		assertThatThrownBy(
				() -> jdbc.update(INSERT, "chat", "fake", "scripted", null, 12, null, null, false, null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("llm_calls_error_check");
	}

	/** A successful call has nothing to explain, so an error on one means the writer is confused. */
	@Test
	void aSuccessWithAReasonIsRefused() {
		assertThatThrownBy(
				() -> jdbc.update(INSERT, "chat", "fake", "scripted", null, 12, null, null, true, "timeout"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("llm_calls_error_check");
	}

	@Test
	void aFeatureTheServiceDoesNotHaveIsRefused() {
		assertThatThrownBy(
				() -> jdbc.update(INSERT, "translate", "fake", "scripted", null, 12, null, null, true, null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("llm_calls_feature_check");
	}

	@Test
	void everyFeatureTheServiceHasIsAccepted() {
		for (String feature : List.of("classify", "suggest_reply", "summarize", "chat", "embed")) {
			jdbc.update(INSERT, feature, "fake", "scripted", null, 12, null, null, true, null);
		}

		Integer recorded = jdbc.queryForObject("select count(*) from ai.llm_calls", Integer.class);

		assertThat(recorded).isEqualTo(5);
	}

	@Test
	void aProviderTheServiceCannotUseIsRefused() {
		assertThatThrownBy(
				() -> jdbc.update(INSERT, "chat", "openai", "gpt", null, 12, null, null, true, null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("llm_calls_provider_check");
	}

	/** Negative time, or negative tokens, means the writer is broken rather than the model slow. */
	@Test
	void aCallThatTookLessThanNoTimeIsRefused() {
		assertThatThrownBy(
				() -> jdbc.update(INSERT, "chat", "fake", "scripted", null, -1, null, null, true, null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("llm_calls_latency_ms_check");
	}

	@Test
	void theTimeOfACallIsStoredWithItsTimeZone() {
		String type = jdbc.queryForObject("""
				select data_type from information_schema.columns
				where table_schema = 'ai' and table_name = 'llm_calls' and column_name = 'created_at'""",
				String.class);

		assertThat(type).isEqualTo("timestamp with time zone");
	}

}
