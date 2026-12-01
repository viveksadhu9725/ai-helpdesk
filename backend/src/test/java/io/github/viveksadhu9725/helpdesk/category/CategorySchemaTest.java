package io.github.viveksadhu9725.helpdesk.category;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;

/** Migration V5: the seeded categories and the rules the database enforces on its own. */
@RepositoryTest
class CategorySchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void theSixDefaultCategoriesAreSeededActiveWithADescription() {
		List<String> names = jdbc.queryForList(
				"select name from categories where active and description <> '' order by id", String.class);

		assertThat(names).containsExactly("General", "Billing / Fees", "Technical", "Academics", "Facilities",
				"Account");
	}

	@Test
	void namesAreUniqueIgnoringCase() {
		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> insert("TECHNICAL", ""))
			.withMessageContaining("categories_name_lower_key");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", " ", " Padded", "Padded " })
	void blankOrUntrimmedNamesAreRefused(String name) {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert(name, ""));
	}

	@Test
	void namesLongerThanSixtyCharactersAreRefused() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert("n".repeat(61), ""));
	}

	@ParameterizedTest
	@ValueSource(strings = { " Leading", "Trailing " })
	void untrimmedDescriptionsAreRefused(String description) {
		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> insert("Untrimmed description", description));
	}

	@Test
	void descriptionsLongerThanFiveHundredCharactersAreRefused() {
		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> insert("Long description", "d".repeat(501)));
	}

	@Test
	void aValidCategoryIsStoredActiveByDefault() {
		insert("Hostel", "Rooms, mess food and hostel fees.");

		assertThat(jdbc.queryForObject("select active from categories where name = 'Hostel'", Boolean.class)).isTrue();
	}

	private void insert(String name, String description) {
		jdbc.update("insert into categories (name, description, created_at, updated_at) values (?, ?, now(), now())",
				name, description);
	}

}
