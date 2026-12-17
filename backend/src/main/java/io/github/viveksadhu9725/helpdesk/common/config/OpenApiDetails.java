package io.github.viveksadhu9725.helpdesk.common.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.common.error.ErrorCode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.tags.Tag;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finishes the OpenAPI document that springdoc builds from the controllers: the order of the groups, what an
 * error looks like, and examples. Those of the main operations are in {@code openapi/examples.json}, because
 * as annotations they would be longer than the controllers.
 */
@Component
class OpenApiDetails implements OpenApiCustomizer {

	/** In the order in which somebody new would look at them. */
	private static final List<String> TAGS = List.of("Authentication", "Users", "Tickets", "Comments", "AI",
			"Knowledge base", "Categories", "SLA policies", "Settings", "Notifications", "Reports");

	private static final String REQUEST = "request";

	private static final String PROBLEM_JSON = org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	/**
	 * By operation ({@code POST /api/v1/tickets}), then by {@code request} or the status of the response. A
	 * request has several examples with a name each.
	 *
	 * <p>These are served by every Swagger UI alike, on a laptop and on the public address, so a value that
	 * suits only one environment does not belong here. The login examples carry the demo agent's and
	 * customer's passwords, which are published on purpose (D64) and must stay equal to the defaults in
	 * {@code application-dev.yml} and {@code .env.example}; {@code DemoPropertiesTest} holds all three
	 * together, because they drifted apart once and a visitor's first click answered {@code 401}.
	 */
	private final Map<String, Map<String, Map<String, Object>>> examples;

	OpenApiDetails(JsonMapper json) throws IOException {
		try (InputStream file = new ClassPathResource("openapi/examples.json").getInputStream()) {
			this.examples = json.readValue(file, new TypeReference<>() {
			});
		}
	}

	@Override
	public void customise(OpenAPI api) {
		api.getTags().sort(Comparator.comparingInt((Tag tag) -> TAGS.indexOf(tag.getName())));
		api.getComponents().getSchemas().values().forEach(OpenApiDetails::allowNullReferences);
		api.getComponents().addSchemas("ProblemDetail", problemDetail());
		api.getPaths()
			.forEach((path, item) -> item.readOperationsMap()
				.forEach((method, operation) -> describe(operation, examplesOf(method, path))));
	}

	private Map<String, Map<String, Object>> examplesOf(PathItem.HttpMethod method, String path) {
		return examples.getOrDefault(method + " " + path, Map.of());
	}

	private static void describe(Operation operation, Map<String, Map<String, Object>> examples) {
		if (operation.getParameters() != null) {
			operation.getParameters().forEach(OpenApiDetails::moveExampleToDescription);
		}
		if (examples.containsKey(REQUEST)) {
			MediaType body = operation.getRequestBody().getContent().values().iterator().next();
			examples.get(REQUEST).forEach((name, value) -> body.addExamples(name, new Example().value(value)));
		}
		operation.getResponses().forEach((status, response) -> {
			Content content = response.getContent();
			if (examples.containsKey(status)) {
				content.values().forEach(type -> type.setExample(examples.get(status)));
			}
			else if (content != null && content.containsKey(PROBLEM_JSON)) {
				content.values().forEach(type -> type.setExample(error(Integer.parseInt(status), response)));
			}
		});
	}

	/**
	 * Swagger UI fills in the example of a parameter. For a filter that is wrong: the first try would use all of
	 * them at once and find nothing.
	 */
	private static void moveExampleToDescription(Parameter parameter) {
		Object example = parameter.getExample() != null ? parameter.getExample() : parameter.getSchema().getExample();
		if ("query".equals(parameter.getIn()) && example != null) {
			parameter.setDescription(parameter.getDescription() + ". Example: `" + example + "`");
			parameter.setExample(null);
			parameter.getSchema().setExample(null);
			// Otherwise the document says "example": null.
			parameter.getSchema().setExampleSetFlag(false);
		}
	}

	/** The text is general; the real one says what is wrong. */
	private static Map<String, Object> error(int status, ApiResponse response) {
		ErrorCode code = Arrays.stream(ErrorCode.values())
			.filter(candidate -> candidate.status().value() == status
					&& response.getDescription().contains(candidate.name()))
			.findFirst()
			.orElse(ErrorCode.fromStatus(HttpStatus.valueOf(status)));
		Map<String, Object> error = new LinkedHashMap<>();
		error.put("title", HttpStatus.valueOf(status).getReasonPhrase());
		error.put("status", status);
		error.put("detail", switch (code) {
			case VALIDATION_FAILED -> "Request validation failed.";
			case UNAUTHORIZED -> "Authentication is required to access this resource.";
			case FORBIDDEN -> "You do not have permission to perform this action.";
			case NOT_FOUND -> "Not found";
			case RATE_LIMITED -> "Too many login attempts. Please wait and try again.";
			case UPLOAD_TOO_LARGE -> "The file is larger than this application accepts.";
			default -> "This is not possible in the current state.";
		});
		error.put("code", code.name());
		if (code == ErrorCode.VALIDATION_FAILED) {
			error.put("errors", List.of(Map.of("field", "name of the field", "message", "What is wrong with it.")));
		}
		return error;
	}

	/** Spring's class has a "properties" map. In JSON its entries are fields of the error itself. */
	private static Schema<?> problemDetail() {
		StringSchema code = new StringSchema();
		Arrays.stream(ErrorCode.values()).map(Enum::name).forEach(code::addEnumItem);
		Schema<?> field = new ObjectSchema().addProperty("field", new StringSchema())
			.addProperty("message", new StringSchema());
		return new ObjectSchema().description("An error (RFC 9457)")
			.addProperty("title", new StringSchema().description("The name of the status"))
			.addProperty("status", new IntegerSchema())
			.addProperty("detail", new StringSchema().description("What went wrong, for people"))
			.addProperty("code", code.description("What went wrong, for programs"))
			.addProperty("errors", new ArraySchema().items(field)
				.description("Only with VALIDATION_FAILED, and only if single fields are wrong"))
			.required(List.of("title", "status", "detail", "code"));
	}

	/**
	 * For a field that is an object or null, springdoc writes the reference and "type": "null" next to each
	 * other. Both must be true then, so the field would always be null.
	 */
	private static void allowNullReferences(Schema<?> schema) {
		if (schema.getProperties() == null) {
			return;
		}
		schema.getProperties().replaceAll((name, property) -> {
			if (property.get$ref() == null || property.getTypes() == null || !property.getTypes().contains("null")) {
				return property;
			}
			Schema<Object> nullType = new Schema<>();
			nullType.setTypes(Set.of("null"));
			Schema<Object> either = new Schema<>();
			either.setDescription(property.getDescription());
			either.setOneOf(List.of(new Schema<>().$ref(property.get$ref()), nullType));
			return either;
		});
	}

}
