package io.github.viveksadhu9725.helpdesk.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.ai.AiUnavailableException;
import io.github.viveksadhu9725.helpdesk.common.config.JsonConfig;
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
@Import({ SecurityConfig.class, JsonConfig.class, GlobalExceptionHandlerTest.ErrorTestController.class })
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
	void aiUnavailableBecomesServiceUnavailableWithItsOwnCode() {
		var result = mvc.get().uri("/test/ai-away").with(jwt());

		assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("AI_UNAVAILABLE");
	}

	@Test
	void aiUnavailableTellsTheCallerNothingAboutWhatFailedUnderneath() {
		// The exception carries its cause for the log; the body is built from the message and the
		// code alone, so the address, the class name and the stack stay out of the answer.
		var result = mvc.get().uri("/test/ai-away").with(jwt());

		assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
			.bodyText()
			.doesNotContain("ConnectException")
			.doesNotContain("127.0.0.1")
			.doesNotContain("8000")
			.doesNotContain("java.net");
	}

	@Test
	void callingTheAiWhileItIsSwitchedOffIsATreatedAsABugNotAsAnOutage() {
		// Deliberately not a 503: that says "away, try again later" and would hide a mistake in the
		// backend's own code behind a message inviting the user to retry for ever.
		var result = mvc.get().uri("/test/ai-off").with(jwt());

		assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("INTERNAL_ERROR");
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
	void aParameterOfTheWrongTypeNamesTheParameterWithoutEchoingTheValue() {
		var result = mvc.get().uri("/test/items?size=<b>many</b>").with(jwt());

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("size");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Must be a whole number.");
		assertThat(result).bodyText().doesNotContain("many");
	}

	@Test
	void anUnknownEnumInThePathListsTheAllowedValues() {
		var result = mvc.get().uri("/test/colors/PURPLE").with(jwt());

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("color");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be one of: RED, GREEN.");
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
	void malformedJsonKeepsTheGenericMessageWithoutFieldErrors() {
		var result = mvc.post().uri("/test/typed").with(jwt())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"count\": ");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson()
			.extractingPath("$.detail")
			.isEqualTo("Request body is missing or is not valid JSON.");
		assertThat(result).bodyJson().doesNotHavePath("$.errors");
	}

	@Test
	void unknownEnumValueNamesTheFieldAndTheAllowedValues() {
		var result = postTyped("""
				{"color": "PURPLE"}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Request validation failed.");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("color");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be one of: RED, GREEN.");
	}

	@Test
	void textWhereANumberBelongsNamesTheField() {
		var result = postTyped("""
				{"count": "many"}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("count");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Must be a whole number.");
	}

	@Test
	void textWhereABooleanBelongsNamesTheField() {
		var result = postTyped("""
				{"flag": "maybe"}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("flag");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Must be true or false.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "  ", "null", "true", "3" })
	void textIsNeverReadAsANumberOrABoolean(String text) {
		for (String field : List.of("count", "flag")) {
			var result = postTyped("{\"" + field + "\": \"" + text + "\"}");

			assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
			assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo(field);
		}
	}

	@Test
	void anObjectWhereTextBelongsNamesTheField() {
		var result = postTyped("""
				{"name": {"first": "Ravi"}}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("name");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be a single value, not an object or a list.");
	}

	@Test
	void aNumberTooLargeForTheFieldNamesTheField() {
		var result = postTyped("""
				{"count": 3000000000}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("count");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Is out of range.");
	}

	@Test
	void aDecimalWhereAWholeNumberBelongsIsRefusedInsteadOfCut() {
		var result = postTyped("""
				{"count": 90.9}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("count");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Must be a whole number.");
	}

	@Test
	void aPathNumberTooLargeForItsTypeIsOutOfRange() {
		var result = mvc.get().uri("/test/items?size=99999999999999999999").with(jwt());

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("size");
		assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Is out of range.");
	}

	@Test
	void nestedFieldsAndListItemsAreNamedByTheirPath() {
		var nested = postTyped("""
				{"nested": {"count": "x"}}
				""");
		var listItem = postTyped("""
				{"numbers": [1, "two"]}
				""");

		assertThat(nested).bodyJson().extractingPath("$.errors[0].field").isEqualTo("nested.count");
		assertThat(listItem).bodyJson().extractingPath("$.errors[0].field").isEqualTo("numbers[1]");
	}

	@Test
	void theRejectedValueIsNotEchoed() {
		var result = postTyped("""
				{"color": "<script>alert(1)</script>"}
				""");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(result).bodyText().doesNotContain("script", "InvalidFormatException", "tools.jackson");
	}

	@Test
	void aBodyOfTheWrongShapeKeepsTheGenericMessage() {
		var result = postTyped("[1, 2]");

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.bodyJson()
			.extractingPath("$.detail")
			.isEqualTo("Request body is missing or is not valid JSON.");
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

	private MvcTestResult postTyped(String body) {
		return mvc.post().uri("/test/typed").with(jwt()).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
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

		enum Color {

			RED, GREEN

		}

		record Nested(Integer count) {
		}

		record TypedRequest(String name, Color color, Integer count, Boolean flag, Nested nested,
				List<Integer> numbers) {
		}

		@GetMapping("/colors/{color}")
		String color(@PathVariable Color color) {
			return color.name();
		}

		@PostMapping("/typed")
		String typed(@RequestBody TypedRequest request) {
			return "ok";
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

		@GetMapping("/ai-away")
		String aiAway() {
			throw new AiUnavailableException("The AI service cannot be reached right now.",
					new java.net.ConnectException("Connection refused: no further information: localhost/127.0.0.1:8000"));
		}

		@GetMapping("/ai-off")
		String aiOff() {
			// What a feature that forgot to ask AiClient.isEnabled() would do.
			throw new IllegalStateException("The AI service was called at /v1/classify while AI_ENABLED is false.");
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
