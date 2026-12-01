package io.github.viveksadhu9725.helpdesk.common.error;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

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

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private static final String VALIDATION_DETAIL = "Request validation failed.";

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
		log.debug("Request failed with {}: {}", ex.getCode(), ex.getMessage());
		ProblemDetail body = problem(ex.getStatus(), ex.getMessage(), ex.getCode());
		return ResponseEntity.status(ex.getStatus()).body(body);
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

	/** Missing or malformed JSON body. The parser message is not returned: it can echo internals. */
	@Override
	protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ProblemDetail body = problem(HttpStatus.BAD_REQUEST, "Request body is missing or is not valid JSON.",
				ErrorCode.VALIDATION_FAILED);
		return handleExceptionInternal(ex, body, headers, status, request);
	}

	/** Every response built by the parent class passes through here, so all of them get a code. */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
			HttpStatusCode statusCode, WebRequest request) {
		if (statusCode.is5xxServerError()) {
			log.error("Server error while handling a request", ex);
		}
		ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
		if (response != null && response.getBody() instanceof ProblemDetail problem && !hasCode(problem)) {
			problem.setProperty("code", ErrorCode.fromStatus(statusCode).name());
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
		return body;
	}

	private static FieldViolation toViolation(FieldError error) {
		return new FieldViolation(error.getField(), error.getDefaultMessage());
	}

	private static boolean hasCode(ProblemDetail problem) {
		return problem.getProperties() != null && problem.getProperties().containsKey("code");
	}

}
