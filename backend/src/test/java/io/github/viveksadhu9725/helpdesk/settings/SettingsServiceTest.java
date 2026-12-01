package io.github.viveksadhu9725.helpdesk.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.settings.dto.SettingResponse;
import io.github.viveksadhu9725.helpdesk.settings.dto.UpdateSettingRequest;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

class SettingsServiceTest {

	private static final long ADMIN_ID = 1L;

	private static final Instant NOW = Instant.parse("2026-04-01T10:00:00Z");

	private final AppSettingRepository settings = mock(AppSettingRepository.class);

	private final AdminAccess adminAccess = mock(AdminAccess.class);

	private final SettingsService service = new SettingsService(settings, adminAccess, new MutableClock(NOW));

	// --- typed accessors ---

	@Test
	void aSettingWithoutARowHasItsDefault() {
		when(settings.findById("ticket.auto_close_days")).thenReturn(Optional.empty());

		assertThat(service.getInt(SettingKey.AUTO_CLOSE_DAYS)).isEqualTo(3);
	}

	@Test
	void aStoredValueWinsOverTheDefault() {
		stored(SettingKey.AUTO_CLOSE_DAYS, "10");
		stored(SettingKey.AUTO_APPLY_CLASSIFICATION, "true");

		assertThat(service.getInt(SettingKey.AUTO_CLOSE_DAYS)).isEqualTo(10);
		assertThat(service.getBoolean(SettingKey.AUTO_APPLY_CLASSIFICATION)).isTrue();
	}

	@Test
	void aStoredValueThatIsNoLongerValidFallsBackToTheDefault() {
		stored(SettingKey.REOPEN_WINDOW_DAYS, "500");

		assertThat(service.getInt(SettingKey.REOPEN_WINDOW_DAYS)).isEqualTo(7);
	}

	@Test
	void askingForTheWrongTypeIsAProgrammingError() {
		assertThatExceptionOfType(IllegalArgumentException.class)
			.isThrownBy(() -> service.getInt(SettingKey.AUTO_APPLY_CLASSIFICATION));
		assertThatExceptionOfType(IllegalArgumentException.class)
			.isThrownBy(() -> service.getBoolean(SettingKey.AUTO_CLOSE_DAYS));
	}

	// --- admin endpoints ---

	@Test
	void listShowsEveryKeyWithItsEffectiveValueAndWhetherItIsOverridden() {
		AppSetting changed = new AppSetting("ticket.auto_close_days", "10", NOW, 5L);
		when(settings.findAll()).thenReturn(List.of(changed));

		List<SettingResponse> list = service.list(ADMIN_ID);

		assertThat(list).extracting(SettingResponse::key)
			.containsExactly("ai.auto_apply_classification", "ticket.auto_close_days", "ticket.reopen_window_days");
		SettingResponse autoClose = list.get(1);
		assertThat(autoClose.value()).isEqualTo(10);
		assertThat(autoClose.defaultValue()).isEqualTo(3);
		assertThat(autoClose.overridden()).isTrue();
		assertThat(autoClose.updatedBy()).isEqualTo(5L);
		assertThat(list.get(0).value()).isEqualTo(false);
		assertThat(list.get(0).overridden()).isFalse();
		assertThat(list.get(0).updatedAt()).isNull();
	}

	@Test
	void getOfAnUnknownKeyIsNotFound() {
		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.get(ADMIN_ID, "ticket.colour"))
			.withMessage(SettingsService.UNKNOWN_SETTING);
	}

	@Test
	void updateStoresTheCanonicalValueWithTheTimeAndTheAdmin() {
		when(settings.findById("ticket.auto_close_days"))
			.thenReturn(Optional.of(new AppSetting("ticket.auto_close_days", "5", NOW, ADMIN_ID)));

		SettingResponse updated = service.update(ADMIN_ID, "ticket.auto_close_days", new UpdateSettingRequest(" 05 "));

		verify(settings).upsert("ticket.auto_close_days", "5", NOW, ADMIN_ID);
		assertThat(updated.value()).isEqualTo(5);
		assertThat(updated.overridden()).isTrue();
	}

	@Test
	void updateRefusesAnInvalidValueWithAFieldError() {
		RequestValidationException ex = catchThrowableOfType(RequestValidationException.class,
				() -> service.update(ADMIN_ID, "ticket.auto_close_days", new UpdateSettingRequest("31")));

		assertThat(ex.getErrors()).containsExactly(new FieldViolation("value", "Must be between 1 and 30."));
		verify(settings, never()).upsert(anyString(), anyString(), any(), anyLong());
	}

	@Test
	void updateOfAnUnknownKeyIsNotFound() {
		assertThatExceptionOfType(NotFoundException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, "ticket.colour", new UpdateSettingRequest("red")));
	}

	@Test
	void aFormerAdminCanNeitherReadNorChangeSettings() {
		doThrow(new ForbiddenException(AdminAccess.NO_LONGER_ADMIN)).when(adminAccess).requireActiveAdmin(ADMIN_ID);

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> service.list(ADMIN_ID));
		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.get(ADMIN_ID, "ticket.auto_close_days"));
		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(
				() -> service.update(ADMIN_ID, "ticket.auto_close_days", new UpdateSettingRequest("5")));
		verifyNoInteractions(settings);
	}

	private void stored(SettingKey key, String value) {
		when(settings.findById(key.key())).thenReturn(Optional.of(new AppSetting(key.key(), value, NOW, ADMIN_ID)));
	}

}
