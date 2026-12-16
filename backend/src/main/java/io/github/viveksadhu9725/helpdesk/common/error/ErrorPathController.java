package io.github.viveksadhu9725.helpdesk.common.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;

import io.swagger.v3.oas.annotations.Hidden;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers the servlet container's error dispatch the way the rest of the API answers: a
 * {@link ProblemDetail} with a {@code code} and a correlation id.
 *
 * <p>Almost every failure is turned into a problem detail by {@link GlobalExceptionHandler} and never
 * comes here. This is for the few that go round it - a {@code sendError} from a filter, or a failure
 * raised before any controller was chosen. Spring Boot's own answer for those was
 * {@code {"timestamp":"...","status":999,"error":"None"}}: not a problem detail, not
 * {@code application/problem+json}, no {@code code} for a client to read, and a status of 999 that
 * means nothing to anybody.
 *
 * <p>Implementing {@link ErrorController} is what replaces it: Boot's own controller is declared
 * {@code @ConditionalOnMissingBean(ErrorController.class)}, so this bean takes the path over.
 *
 * <p>The body is built from the status alone. None of the error attributes the container provides -
 * the message, the exception, the stack trace - is read here, so there is nothing to leak and
 * nothing that a later configuration change could start leaking.
 *
 * <p>Hidden from the API documentation on purpose: {@code /error} is somewhere the container forwards
 * to, not somewhere a client calls, and listing it would invite exactly that.
 */
@Hidden
@RestController
class ErrorPathController implements ErrorController {

	private static final Logger log = LoggerFactory.getLogger(ErrorPathController.class);

	@RequestMapping("${server.error.path:/error}")
	ResponseEntity<ProblemDetail> answerTheErrorDispatch(HttpServletRequest request) {
		HttpStatus status = statusOf(request);
		log.debug("Answering an error dispatch with {}", status.value());
		ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detailFor(status));
		body.setProperty("code", ErrorCode.fromStatus(status).name());
		String correlationId = CorrelationId.current();
		if (correlationId != null) {
			body.setProperty(CorrelationId.MDC_KEY, correlationId);
		}
		return ResponseEntity.status(status).body(body);
	}

	/**
	 * The status of the failure that caused the dispatch. A request sent straight to {@code /error}
	 * carries no such attribute, and is answered 500 rather than with Boot's 999: the path is an
	 * internal forward target, so arriving here without a failure is itself not a normal thing.
	 */
	private static HttpStatus statusOf(HttpServletRequest request) {
		if (request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer code) {
			HttpStatus resolved = HttpStatus.resolve(code);
			if (resolved != null) {
				return resolved;
			}
		}
		return HttpStatus.INTERNAL_SERVER_ERROR;
	}

	/** Deliberately says nothing about the cause; the correlation id is how a cause gets looked up. */
	private static String detailFor(HttpStatus status) {
		return status.is5xxServerError() ? "An unexpected error occurred." : "The request could not be handled.";
	}

}
