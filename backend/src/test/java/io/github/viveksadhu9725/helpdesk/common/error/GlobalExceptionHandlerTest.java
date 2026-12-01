package io.github.viveksadhu9725.helpdesk.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.SecurityConfig;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * Error responses through the real security configuration. Requests carry a mock token from
 * {@code jwt()}, which skips decoding, so the decoder is only a placeholder here.
 */
@WebMvcTest(GlobalExceptionHandlerTest.ErrorTestController.class)
@Import({ SecurityConfig.class, GlobalExceptionHandlerTest.ErrorTestController.class })
class GlobalExceptionHandlerTest {

	@Autowired
	private MockMvcTester mvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@Test
	void requestWithoutTokenGetsUnauthorizedProblem() {
		var result = mvc.get().uri("/test/missing");

		assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("UNAUTHORIZED");
		assertThat(result).bodyJson()
			.extractingPath("$.detail")
			.isEqualTo("Authentication is required to access this resource.");
	}

	@Test
	void roleWithoutPermissionGetsForbiddenProblem() {
		var result = mvc.get().uri("/test/admin-only").with(jwt().authorities(() -> "ROLE_CUSTOMER"));

		assertThat(result).hasStatus(HttpStatus.FORBIDDEN)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("FORBIDDEN");
	}

	@Test
	void allowedRolePassesMethodSecurity() {
		assertThat(mvc.get().uri("/test/admin-only").with(jwt().authorities(() -> "ROLE_ADMIN"))).hasStatusOk();
	}

	@Test
	void serverSideAuthenticationFailureIsAnInternalError() {
		var result = mvc.get().uri("/test/auth-backend-down").with(jwt());

		assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("INTERNAL_ERROR");
	}

	@Test
	void requestValidationExceptionListsItsFieldErrors() {
		var result = mvc.get().uri("/test/weak-password").with(jwt());

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("password");
	}

	@Test
	void rateLimitedExceptionSetsRetryAfterInWholeSeconds() {
		var result = mvc.get().uri("/test/slow-down").with(jwt());

		assertThat(result).hasStatus(HttpStatus.TOO_MANY_REQUESTS)
			.hasHeader(HttpHeaders.RETRY_AFTER, "3")
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("RATE_LIMITED");
	}

	@Test
	void invalidRequestBodyReturnsValidationFailedWithFieldErrors() {
		var result = mvc.post().uri("/test/items").with(jwt())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"title": "", "email": "not-an-email"}
					""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("title", "email");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.asString()
			.isNotBlank();
	}

	@Test
	void invalidRequestParameterReturnsValidationFailedWithParameterName() {
		var result = mvc.get().uri("/test/items?size=0").with(jwt());

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].field")
			.isEqualTo("size");
	}

	@Test
	void malformedJsonReturnsValidationFailed() {
		var result = mvc.post().uri("/test/items").with(jwt())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{ this is not json");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyText().doesNotContain("JsonParseException", "Unexpected character");
	}

	@Test
	void apiExceptionUsesItsStatusCodeAndMessage() {
		var result = mvc.get().uri("/test/missing").with(jwt());

		assertThat(result).hasStatus(HttpStatus.NOT_FOUND)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("NOT_FOUND");
		assertThat(result).bodyJson()
			.extractingPath("$.detail")
			.isEqualTo("Item 42 not found");
	}

	@Test
	void unexpectedExceptionReturnsGenericInternalError() {
		var result = mvc.get().uri("/test/boom").with(jwt());

		assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("INTERNAL_ERROR");
		assertThat(result).bodyText()
			.doesNotContain("database password is hunter2", "IllegalStateException", "trace", "\tat ");
	}

	@Test
	void unknownPathReturnsNotFoundCode() {
		var result = mvc.get().uri("/test/no-such-path").with(jwt());

		assertThat(result).hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("NOT_FOUND");
	}

	@Test
	void unsupportedMethodReturnsBadRequestCode() {
		var result = mvc.delete().uri("/test/items").with(jwt());

		assertThat(result).hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("BAD_REQUEST");
	}

	/**
	 * Endpoints that fail on purpose. Only registered in this test.
	 *
	 * <p>No {@code @Validated} here, like real controllers: Spring MVC validates the
	 * {@code @Min} parameter itself. {@code @Validated} would switch to proxy-based validation,
	 * which throws a different exception.
	 */
	@RestController
	@RequestMapping("/test")
	static class ErrorTestController {

		record CreateItemRequest(@NotBlank String title, @Email String email) {
		}

		@PostMapping("/items")
		String create(@Valid @RequestBody CreateItemRequest request) {
			return "created";
		}

		@GetMapping("/items")
		String list(@RequestParam @Min(1) int size) {
			return "ok";
		}

		@GetMapping("/missing")
		String missing() {
			throw new ItemNotFoundException(42);
		}

		@GetMapping("/admin-only")
		@PreAuthorize("hasRole('ADMIN')")
		String adminOnly() {
			return "ok";
		}

		@GetMapping("/weak-password")
		String weakPassword() {
			throw new RequestValidationException(List.of(new FieldViolation("password", "Too short.")));
		}

		@GetMapping("/slow-down")
		String slowDown() {
			throw new RateLimitedException("Slow down.", Duration.ofMillis(2001));
		}

		@GetMapping("/auth-backend-down")
		String authBackendDown() {
			throw new AuthenticationServiceException("Could not reach the user store");
		}

		@GetMapping("/boom")
		String boom() {
			throw new IllegalStateException("database password is hunter2");
		}

	}

	static class ItemNotFoundException extends ApiException {

		ItemNotFoundException(long id) {
			super(ErrorCode.NOT_FOUND, "Item " + id + " not found");
		}

	}

}
