package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EmailNormalizerTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"asha@example.com       | asha@example.com",
			"Asha.Rao@Example.COM   | asha.rao@example.com",
			"'  asha@example.com  ' | asha@example.com",
			"'\tASHA@example.com\n' | asha@example.com",
	})
	void trimsAndLowercases(String input, String expected) {
		assertThat(EmailNormalizer.normalize(input)).isEqualTo(expected);
	}

	@Test
	void lowercasesNonAsciiLetters() {
		assertThat(EmailNormalizer.normalize("RENÉ@Example.com")).isEqualTo("rené@example.com");
	}

	@Test
	void ignoresTheDefaultLocale() {
		Locale original = Locale.getDefault();
		try {
			// In Turkish, uppercase I lowercases to a dotless "ı".
			Locale.setDefault(Locale.forLanguageTag("tr-TR"));

			assertThat(EmailNormalizer.normalize("ADMIN@EXAMPLE.COM")).isEqualTo("admin@example.com");
		}
		finally {
			Locale.setDefault(original);
		}
	}

	@Test
	void keepsWhitespaceInsideTheAddress() {
		// Not a valid address, but normalizing must not hide that from validation.
		assertThat(EmailNormalizer.normalize("a sha@example.com")).isEqualTo("a sha@example.com");
	}

	@Test
	void rejectsNull() {
		assertThatNullPointerException().isThrownBy(() -> EmailNormalizer.normalize(null));
	}

}
