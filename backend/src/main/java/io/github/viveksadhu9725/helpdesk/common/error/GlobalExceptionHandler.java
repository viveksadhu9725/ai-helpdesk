package io.github.viveksadhu9725.helpdesk.common.error;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.ResolvableType;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import org.springframework.web.servlet.resource.NoResourceFoundException;

import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;

/**
 * Turns every exception thrown by a controller into an RFC 9457 {@code ProblemDetail}
 * with an extra {@code code} property (see {@link ErrorCode}).
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} lets Spring keep the right status for its
 * own errors (unknown URL, wrong method, bad JSON, ...). This class adds the {@code code},
 * the {@code errors} list for validation failures, and a safe 500 for anything unexpected.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	/**
	 * The largest file this application accepts, read from
	 * {@code spring.servlet.multipart.max-file-size} so that the sentence an oversized upload is
	 * answered with cannot drift away from the limit that refused it.
	 */
	private final DataSize maxFileSize;

	public GlobalExceptionHandler(@Value("${spring.servlet.multipart.max-file-size}") DataSize maxFileSize) {
		this.maxFileSize = maxFileSize;
	}

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private static final String VALIDATION_DETAIL = "Request validation failed.";

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
		log.debug("Request failed with {}: {}", ex.getCode(), ex.getMessage());
		ProblemDetail body = problem(ex.getStatus(), ex.getMessage(), ex.getCode());
		return ResponseEntity.status(ex.getStatus()).body(body);
	}

	/**
	 * Waiting for a row lock was given up on, because the connection sets {@code lock_timeout}.
	 * PostgreSQL waits for ever by default, so without that setting this request would have sat there
	 * until the socket timeout killed the connection minutes later and the caller got no answer at
	 * all. A row somebody else is mid-change is the same situation as a row somebody else has just
	 * changed, so it gets the same 409: try again.
	 *
	 * <p>{@code CannotAcquireLockException} is a subclass of this, so both arrive here.
	 */
	@ExceptionHandler(PessimisticLockingFailureException.class)
	public ResponseEntity<ProblemDetail> handleLockWaitGivenUp(PessimisticLockingFailureException ex) {
		log.warn("Gave up waiting for a database lock while handling a request");
		log.debug("Where the lock wait was given up", ex);
		return handleApiException(new ConflictException(ConflictException.STILL_BUSY));
	}

	/**
	 * Two requests changed the same row at the same moment, and this one came second. Nothing was
	 * saved. If this is logged again and again for the same row, it is not a coincidence but a bug:
	 * code that changes a row behind Hibernate's back and then saves the entity it loaded before.
	 */
	@ExceptionHandler(OptimisticLockingFailureException.class)
	public ResponseEntity<ProblemDetail> handleOptimisticLock(OptimisticLockingFailureException ex) {
		log.info("Refused an update because the row had changed since it was read: {}", ex.getMessage());
		log.debug("Where the update was refused", ex);
		return handleApiException(new ConflictException(ConflictException.CHANGED_MEANWHILE));
	}

	/** Validation outside bean validation, for example the password rules. Same shape as annotation failures. */
	@ExceptionHandler(RequestValidationException.class)
	public ResponseEntity<ProblemDetail> handleRequestValidation(RequestValidationException ex) {
		return ResponseEntity.badRequest().body(validationProblem(ex.getErrors()));
	}

	/**
	 * Tomcat could not decode the query string, for example {@code ?q=100%} with a bare percent sign.
	 * Its own message repeats what was sent, so the client gets a fixed one.
	 */
	@ExceptionHandler(InvalidParameterException.class)
	public ResponseEntity<ProblemDetail> handleInvalidQueryString(InvalidParameterException ex) {
		log.debug("Query string could not be decoded");
		return ResponseEntity.badRequest()
			.body(problem(HttpStatus.BAD_REQUEST,
					"The query string is not valid. Special characters must be encoded, for example % as %25.",
					ErrorCode.VALIDATION_FAILED));
	}

	/** Adds {@code Retry-After} (in seconds), so clients know when to try again. */
	@ExceptionHandler(RateLimitedException.class)
	public ResponseEntity<ProblemDetail> handleRateLimited(RateLimitedException ex) {
		ProblemDetail body = problem(ex.getStatus(), ex.getMessage(), ex.getCode());
		return ResponseEntity.status(ex.getStatus())
			.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
			.body(body);
	}

	/**
	 * No valid access token. Reached from the security filters through
	 * {@code ProblemDetailSecurityHandler}. The detail stays generic: the exact reason (expired,
	 * bad signature, ...) would only help someone forging tokens.
	 */
	@ExceptionHandler(AuthenticationException.class)
	public ResponseEntity<ProblemDetail> handleAuthentication(AuthenticationException ex) {
		if (ex instanceof AuthenticationServiceException) {
			// The server could not check the credentials (for example a failing dependency).
			// That is our fault, not the client's, so it must not hide behind a 401.
			return handleUnexpected(ex);
		}
		log.debug("Authentication failed: {}", ex.getMessage());
		String detail = ex instanceof InvalidBearerTokenException ? "The access token is invalid or has expired."
				: "Authentication is required to access this resource.";
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
			.body(problem(HttpStatus.UNAUTHORIZED, detail, ErrorCode.UNAUTHORIZED));
	}

	/** Authenticated, but the role is not allowed (URL rules or {@code @PreAuthorize}). */
	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
		log.debug("Access denied: {}", ex.getMessage());
		return ResponseEntity.status(HttpStatus.FORBIDDEN)
			.body(problem(HttpStatus.FORBIDDEN, "You do not have permission to perform this action.",
					ErrorCode.FORBIDDEN));
	}

	/** Last resort. The real cause goes to the log only; the client gets a generic message. */
	@ExceptionHandler(Exception.class)
	public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
		log.error("Unexpected error while handling a request", ex);
		ProblemDetail body = problem(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.",
				ErrorCode.INTERNAL_ERROR);
		return ResponseEntity.internalServerError().body(body);
	}

	/** {@code @Valid @RequestBody} failed. */
	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		List<FieldViolation> errors = new ArrayList<>();
		ex.getBindingResult().getFieldErrors().forEach(error -> errors.add(toViolation(error)));
		ex.getBindingResult()
			.getGlobalErrors()
			.forEach(error -> errors.add(new FieldViolation(error.getObjectName(), error.getDefaultMessage())));
		return handleExceptionInternal(ex, validationProblem(errors), headers, status, request);
	}

	/** Constraints directly on controller parameters failed, for example {@code @RequestParam @Min(1) int size}. */
	@Override
	protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		List<FieldViolation> errors = new ArrayList<>();
		ex.getParameterValidationResults().forEach(result -> {
			if (result instanceof ParameterErrors parameterErrors) {
				parameterErrors.getFieldErrors().forEach(error -> errors.add(toViolation(error)));
			}
			else {
				String parameter = result.getMethodParameter().getParameterName();
				for (MessageSourceResolvable error : result.getResolvableErrors()) {
					errors.add(new FieldViolation(parameter, error.getDefaultMessage()));
				}
			}
		});
		return handleExceptionInternal(ex, validationProblem(errors), headers, status, request);
	}

	/**
	 * The body could not be turned into the request object. When the JSON is fine but one field has
	 * a value of the wrong kind (an unknown enum constant, text where a number belongs, ...), the
	 * answer names that field like any other validation error. Malformed or missing JSON gets one
	 * generic message. The parser's own message is never returned: it can echo the rejected value
	 * and internal class names.
	 */
	@Override
	protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		FieldViolation violation = ValueTypeErrors.fromJson(ex);
		ProblemDetail body = violation != null ? validationProblem(List.of(violation))
				: problem(HttpStatus.BAD_REQUEST, "Request body is missing or is not valid JSON.",
						ErrorCode.VALIDATION_FAILED);
		return handleExceptionInternal(ex, body, headers, status, request);
	}

	/**
	 * A path or query parameter could not be converted, for example {@code ?size=many} or an unknown
	 * enum constant in the path. Spring's own message repeats the rejected value; this one names the
	 * parameter and what it must look like instead.
	 */
	@Override
	protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		String name = ex instanceof MethodArgumentTypeMismatchException mismatch ? mismatch.getName()
				: ex.getPropertyName();
		if (name == null) {
			return super.handleTypeMismatch(ex, headers, status, request);
		}
		FieldViolation violation = new FieldViolation(name,
				ValueTypeErrors.parameterMessage(expectedType(ex), ex.getValue(), ex.getMostSpecificCause()));
		return handleExceptionInternal(ex, validationProblem(List.of(violation)), headers, status, request);
	}

	/** For a list parameter ({@code ?status=OPEN&status=DONE}) the type of its elements: one of them is wrong. */
	private static Class<?> expectedType(TypeMismatchException ex) {
		if (ex instanceof MethodArgumentTypeMismatchException mismatch && ex.getRequiredType() != null
				&& Collection.class.isAssignableFrom(ex.getRequiredType())) {
			return ResolvableType.forMethodParameter(mismatch.getParameter()).asCollection().resolveGeneric(0);
		}
		return ex.getRequiredType();
	}

	/**
	 * An unknown path under the API. Spring reaches this through its static-resource handling, so its
	 * own message is "No static resource api/v1/nope." - which both describes machinery the caller has
	 * no business knowing about and echoes the path back. The answer here says only that there is
	 * nothing at that path.
	 */
	@Override
	protected ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		log.debug("No endpoint for {} {}", ex.getHttpMethod(), ex.getResourcePath());
		return handleExceptionInternal(ex, problem(HttpStatus.NOT_FOUND, "There is nothing at this path.",
				ErrorCode.NOT_FOUND), headers, HttpStatus.NOT_FOUND, request);
	}

	/**
	 * An upload past {@code spring.servlet.multipart.max-file-size}, refused while the body was being
	 * read.
	 *
	 * <p>An override and not a second {@code @ExceptionHandler}: the parent class already claims this
	 * exception, and a method here claiming it as well is two handlers for one type, which Spring
	 * refuses outright - the whole context fails to start, not just this path.
	 *
	 * <p>Worth overriding because the parent's answer carries no {@code detail} a person can act on. It
	 * says the limit, since a limit a client cannot see is one a client can only find by trying.
	 *
	 * <p>The number comes from the setting and <strong>not</strong> from
	 * {@code ex.getMaxUploadSize()}, which looks like the obvious source and is not one. Tomcat
	 * reports no size with the failure, so Spring builds the exception with {@code -1} and that method
	 * answers {@code -1} - which, divided into megabytes and floored at one, reads as a confident "the
	 * limit is 1 MB" while the limit is ten times that. A test caught it; nothing else would have.
	 */
	@Override
	protected ResponseEntity<Object> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		log.info("Refused an upload larger than the {} limit", this.maxFileSize);
		ProblemDetail body = problem(ErrorCode.UPLOAD_TOO_LARGE.status(),
				"The file is larger than the " + describe(this.maxFileSize) + " this application accepts.",
				ErrorCode.UPLOAD_TOO_LARGE);
		return handleExceptionInternal(ex, body, headers, ErrorCode.UPLOAD_TOO_LARGE.status(), request);
	}

	/** "10 MB" rather than "10485760 bytes" or {@code DataSize}'s own {@code 10485760B}. */
	private static String describe(DataSize size) {
		long megabytes = size.toBytes() / (1024 * 1024);
		return megabytes > 0 ? megabytes + " MB" : Math.max(1, size.toBytes() / 1024) + " KB";
	}

	/** Every response built by the parent class passes through here, so all of them get a code. */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
			HttpStatusCode statusCode, WebRequest request) {
		if (statusCode.is5xxServerError()) {
			log.error("Server error while handling a request", ex);
		}
		ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
		if (response != null && response.getBody() instanceof ProblemDetail problem) {
			if (!hasCode(problem)) {
				problem.setProperty("code", ErrorCode.fromStatus(statusCode).name());
			}
			withCorrelationId(problem);
		}
		return response;
	}

	private static ProblemDetail validationProblem(List<FieldViolation> errors) {
		ProblemDetail body = problem(HttpStatus.BAD_REQUEST, VALIDATION_DETAIL, ErrorCode.VALIDATION_FAILED);
		body.setProperty("errors", errors);
		return body;
	}

	private static ProblemDetail problem(HttpStatusCode status, String detail, ErrorCode code) {
		ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
		body.setProperty("code", code.name());
		return withCorrelationId(body);
	}

	/**
	 * So that somebody reporting an error can quote one word that finds every log line behind it.
	 * The same value is in the {@code X-Correlation-Id} response header; it is repeated in the body
	 * because that is what gets pasted into a bug report or read out over the phone.
	 */
	private static ProblemDetail withCorrelationId(ProblemDetail body) {
		String correlationId = CorrelationId.current();
		if (correlationId != null) {
			body.setProperty(CorrelationId.MDC_KEY, correlationId);
		}
		return body;
	}

	private static FieldViolation toViolation(FieldError error) {
		return new FieldViolation(error.getField(), error.getDefaultMessage());
	}

	private static boolean hasCode(ProblemDetail problem) {
		return problem.getProperties() != null && problem.getProperties().containsKey("code");
	}

}
