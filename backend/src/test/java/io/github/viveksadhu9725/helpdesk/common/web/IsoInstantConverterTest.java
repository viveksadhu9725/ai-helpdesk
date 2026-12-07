package io.github.viveksadhu9725.helpdesk.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IsoInstantConverterTest {

	private final IsoInstantConverter converter = new IsoInstantConverter();

	@ParameterizedTest
	@ValueSource(strings = { "2026-12-01T00:00:00Z", "2026-12-01T05:30:00+05:30", " 2026-12-01T00:00:00.000Z " })
	void aTimestampWithATimeZoneIsConvertedToUtc(String text) {
		assertThat(converter.convert(text)).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "  " })
	void anEmptyParameterCountsAsLeftOut(String text) {
		assertThat(converter.convert(text)).isNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "2026-12-01", "2026-12-01T00:00:00", "1764547200000", "Tue, 1 Dec 2026 00:00:00 GMT" })
	void everyOtherFormatIsRefused(String text) {
		assertThatIllegalArgumentException().isThrownBy(() -> converter.convert(text));
	}

	@Test
	void yearsTheDatabaseCannotStoreAreRefused() {
		assertThat(converter.convert("0001-01-01T00:00:00Z")).isNotNull();
		assertThat(converter.convert("9999-12-31T23:59:59Z")).isNotNull();
		assertThatIllegalArgumentException().isThrownBy(() -> converter.convert("0000-12-31T23:59:59Z"));
		assertThatIllegalArgumentException().isThrownBy(() -> converter.convert("+10000-01-01T00:00:00Z"));
	}

}
