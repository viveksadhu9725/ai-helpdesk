package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.sla.dto.SlaPolicyResponse;
import io.github.viveksadhu9725.helpdesk.sla.dto.UpdateSlaPolicyRequest;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

class SlaPolicyServiceTest {

	private static final long ADMIN_ID = 1L;

	private final SlaPolicyRepository policies = mock(SlaPolicyRepository.class);

	private final AdminAccess adminAccess = mock(AdminAccess.class);

	private final SlaPolicyService service = new SlaPolicyService(policies, adminAccess);

	@BeforeEach
	void setUp() {
		when(policies.saveAndFlush(any(SlaPolicy.class))).thenAnswer(invocation -> invocation.getArgument(0));
	}

	@Test
	void listReturnsThePoliciesFromLowestToHighestPriority() {
		when(policies.findAll()).thenReturn(List.of(new SlaPolicy(Priority.HIGH, 120, 1440),
				new SlaPolicy(Priority.URGENT, 30, 240), new SlaPolicy(Priority.LOW, 1440, 7200),
				new SlaPolicy(Priority.MEDIUM, 480, 4320)));

		assertThat(service.list()).extracting(SlaPolicyResponse::priority)
			.containsExactly(Priority.LOW, Priority.MEDIUM, Priority.HIGH, Priority.URGENT);
	}

	@Test
	void updateStoresTheNewMinutes() {
		SlaPolicy policy = stored(Priority.HIGH, 120, 1440);

		SlaPolicyResponse updated = service.update(ADMIN_ID, Priority.HIGH, new UpdateSlaPolicyRequest(60, 720));

		assertThat(updated.firstResponseMinutes()).isEqualTo(60);
		assertThat(updated.resolutionMinutes()).isEqualTo(720);
		assertThat(policy.getFirstResponseMinutes()).isEqualTo(60);
		verify(policies).saveAndFlush(policy);
	}

	@ParameterizedTest
	@CsvSource({ "720, 720", "800, 720" })
	void updateRefusesAFirstResponseThatIsNotBeforeTheResolution(int firstResponse, int resolution) {
		stored(Priority.HIGH, 120, 1440);

		RequestValidationException ex = catchThrowableOfType(
				RequestValidationException.class,
				() -> service.update(ADMIN_ID, Priority.HIGH, new UpdateSlaPolicyRequest(firstResponse, resolution)));

		assertThat(ex.getErrors()).containsExactly(
				new FieldViolation("firstResponseMinutes", SlaPolicyService.FIRST_RESPONSE_NOT_BEFORE_RESOLUTION));
		verify(policies, never()).saveAndFlush(any());
	}

	@Test
	void updateIsRefusedForAFormerAdmin() {
		doThrow(new ForbiddenException(AdminAccess.NO_LONGER_ADMIN)).when(adminAccess).requireActiveAdmin(ADMIN_ID);

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, Priority.HIGH, new UpdateSlaPolicyRequest(60, 720)));
		verifyNoInteractions(policies);
	}

	@Test
	void dueTimesUseTheStoredPolicyForThePriority() {
		stored(Priority.URGENT, 30, 240);
		Instant from = Instant.parse("2026-05-10T08:00:00Z");

		SlaDueTimes due = service.dueTimes(Priority.URGENT, from);

		assertThat(due).isEqualTo(new SlaDueTimes(Instant.parse("2026-05-10T08:30:00Z"),
				Instant.parse("2026-05-10T12:00:00Z")));
	}

	@Test
	void aMissingPolicyIsAnInternalError() {
		when(policies.findById(Priority.LOW)).thenReturn(Optional.empty());

		assertThatExceptionOfType(IllegalStateException.class)
			.isThrownBy(() -> service.dueTimes(Priority.LOW, Instant.EPOCH));
	}

	private SlaPolicy stored(Priority priority, int firstResponse, int resolution) {
		SlaPolicy policy = new SlaPolicy(priority, firstResponse, resolution);
		when(policies.findById(priority)).thenReturn(Optional.of(policy));
		return policy;
	}

}
