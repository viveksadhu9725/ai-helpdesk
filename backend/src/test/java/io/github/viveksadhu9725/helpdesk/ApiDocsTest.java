package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ProblemDetail;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ErrorCode;
import io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AiClassificationResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import jakarta.validation.Validator;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The OpenAPI document, which Swagger UI shows. */
@IntegrationTest
class ApiDocsTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private Validator validator;

	private JsonNode docs;

	@BeforeEach
	void loadDocument() {
		var result = mvc.get().uri("/v3/api-docs").exchange();
		assertThat(result).hasStatusOk();
		docs = json.readTree(result.getResponse().getContentAsByteArray());
	}

	@Test
	void documentHasTheProjectTitle() {
		assertThat(docs.at("/info/title").asString()).isEqualTo("AI Helpdesk API");
	}

	@Test
	void everyOperationNeedsTheBearerToken() {
		JsonNode scheme = docs.at("/components/securitySchemes/bearerAuth");

		assertThat(scheme.get("type").asString()).isEqualTo("http");
		assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
		assertThat(scheme.get("bearerFormat").asString()).isEqualTo("JWT");
		assertThat(docs.at("/security/0/bearerAuth").isArray()).isTrue();
	}

	@Test
	void onlyTheFourWaysToStartAndEndASessionArePublic() {
		List<String> publicOperations = new ArrayList<>();
		// Without its own entry an operation inherits the bearer token.
		forEachOperation((name, operation) -> {
			if (operation.has("security")) {
				assertThat(operation.get("security")).as(name).isEmpty();
				publicOperations.add(name);
			}
		});

		assertThat(publicOperations).containsExactlyInAnyOrder("POST /api/v1/auth/register", "POST /api/v1/auth/login",
				"POST /api/v1/auth/refresh", "POST /api/v1/auth/logout");
	}

	@Test
	void tagsAreInAUsefulOrder() {
		List<String> tags = docs.get("tags").valueStream().map(tag -> tag.get("name").asString()).toList();

		assertThat(tags).containsExactly("Authentication", "Users", "Tickets", "Comments", "AI", "Knowledge base",
				"Categories", "SLA policies", "Settings", "Notifications", "Reports");
		assertThat(docs.get("tags")).allSatisfy(tag -> assertThat(tag.get("description").asString()).isNotBlank());
		forEachOperation((name, operation) -> assertThat(operation.get("tags")).as(name)
			.hasSize(1)
			.allSatisfy(tag -> assertThat(tags).contains(tag.asString())));
	}

	/** With unknown fields refused: an example of an older version of the API must not stay unnoticed. */
	@Test
	void examplesFitTheApi() {
		var requests = Map.of("POST /api/v1/auth/login", LoginRequest.class, "POST /api/v1/tickets",
				CreateTicketRequest.class, "POST /api/v1/tickets/{id}/status", ChangeStatusRequest.class,
				"POST /api/v1/tickets/{ticketId}/comments", CreateCommentRequest.class);
		var responses = Map.of("POST /api/v1/auth/login 200", AuthResponse.class, "POST /api/v1/tickets 201",
				TicketResponse.class, "POST /api/v1/tickets/{id}/status 200", TicketResponse.class,
				"POST /api/v1/tickets/{ticketId}/comments 201", CommentResponse.class,
				"GET /api/v1/reports/summary 200", ReportSummaryResponse.class,
				"GET /api/v1/tickets/{ticketId}/ai/classification 200", AiClassificationResponse.class,
				"POST /api/v1/tickets/{ticketId}/ai/classification/accept 200", AiClassificationResponse.class,
				"POST /api/v1/tickets/{ticketId}/ai/classification/reject 200", AiClassificationResponse.class,
				"POST /api/v1/kb/documents 201", KbDocumentResponse.class, "GET /api/v1/kb/documents/{id} 200",
				KbDocumentResponse.class);
		JsonMapper strict = json.rebuild().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

		requests.forEach((name, type) -> {
			JsonNode examples = operation(name).at("/requestBody/content/application~1json/examples");
			assertThat(examples).as(name).isNotEmpty();
			assertThat(examples).allSatisfy(
					example -> assertThat(validator.validate((Object) strict.treeToValue(example.get("value"), type)))
						.isEmpty());
		});
		responses.forEach((name, type) -> {
			JsonNode example = example(name);
			// Reading and writing it changes nothing, so no field is missing or has another form.
			assertThat(strict.writeValueAsString(strict.treeToValue(example, type))).as(name).isEqualTo(example.toString());
		});
		JsonNode tickets = example("GET /api/v1/tickets 200");
		assertThat(tickets.get("content")).isNotEmpty()
			.allSatisfy(ticket -> strict.treeToValue(ticket, TicketResponse.class));
	}

	@Test
	void everyErrorHasAnExampleThatLooksLikeTheRealOne() {
		forEachOperation((name, operation) -> operation.get("responses").properties().forEach(response -> {
			int status = Integer.parseInt(response.getKey());
			if (status >= 400) {
				JsonNode example = example(name + " " + status);
				assertThat(json.treeToValue(example, ProblemDetail.class).getStatus()).as(name).isEqualTo(status);
				assertThat(ErrorCode.valueOf(example.get("code").asString()).status().value()).as(name).isEqualTo(status);
			}
		}));
		assertThat(example("PATCH /api/v1/tickets/{id} 400").get("errors")).isNotEmpty();
	}

	/** What the API really sends: no "properties" object, but a code. */
	@Test
	void errorsAreDescribedAsTheyAreSent() {
		JsonNode problem = docs.at("/components/schemas/ProblemDetail");

		assertThat(problem.get("properties").propertyNames()).containsExactlyInAnyOrder("title", "status", "detail",
				"code", "errors");
		assertThat(problem.at("/properties/code/enum")).hasSize(ErrorCode.values().length);
	}

	/** Swagger UI sends the example of a parameter, so a first try would use every filter at once. */
	@Test
	void optionalFiltersAreNotFilledIn() {
		forEachOperation((name, operation) -> operation.path("parameters").forEach(parameter -> {
			if (parameter.get("in").asString().equals("query")) {
				assertThat(parameter.has("example") || parameter.get("schema").has("example")).as(name + parameter).isFalse();
			}
		}));
		assertThat(parameter("GET /api/v1/tickets", "sort").get("description").asString()).contains("resolutionDueAt",
				"`priority,desc`");
	}

	@ParameterizedTest
	@CsvSource({ "GET /api/v1/tickets, page, 0", "GET /api/v1/tickets, size, 20", "GET /api/v1/users, size, 20",
			"GET /api/v1/notifications, size, 20" })
	void pagingHasDefaults(String operation, String name, int value) {
		JsonNode parameter = parameter(operation, name);

		assertThat(parameter.at("/schema/default").asInt()).isEqualTo(value);
		assertThat(parameter.path("required").asBoolean(false)).isFalse();
		assertThat(parameter.get("description").asString()).isNotBlank();
	}

	@Test
	void fieldsSayWhetherTheyCanBeLeftOut() {
		JsonNode request = docs.at("/components/schemas/CreateTicketRequest");
		JsonNode assignee = docs.at("/components/schemas/TicketResponse/properties/assignee");

		assertThat(request.get("required")).extracting(JsonNode::asString)
			.containsExactlyInAnyOrder("title", "description");
		assertThat(request.at("/properties/priority/enum")).extracting(JsonNode::asString)
			.contains("LOW", "MEDIUM", "HIGH", "URGENT");
		// An object or null. Both on one level would mean that it is always null.
		assertThat(assignee.has("type")).isFalse();
		assertThat(assignee.at("/oneOf/0/$ref").asString()).endsWith("/TicketAssignee");
		assertThat(assignee.at("/oneOf/1/type").asString()).isEqualTo("null");
	}

	@Test
	void swaggerUiPathRedirectsToTheUi() {
		assertThat(mvc.get().uri("/swagger-ui.html"))
			.hasStatus3xxRedirection()
			.redirectedUrl()
			.contains("/swagger-ui/index.html");
	}

	private void forEachOperation(BiConsumer<String, JsonNode> check) {
		docs.get("paths")
			.properties()
			.forEach(path -> path.getValue()
				.properties()
				.forEach(method -> check.accept(method.getKey().toUpperCase() + " " + path.getKey(), method.getValue())));
	}

	private JsonNode operation(String name) {
		String[] parts = name.split(" ");
		return docs.get("paths").get(parts[1]).get(parts[0].toLowerCase());
	}

	/** @param name for example {@code GET /api/v1/tickets 200} */
	private JsonNode example(String name) {
		JsonNode content = operation(name).get("responses").get(name.split(" ")[2]).get("content");
		assertThat(content).as(name).hasSize(1);
		JsonNode example = content.iterator().next().get("example");
		assertThat(example).as(name).isNotNull();
		return example;
	}

	private JsonNode parameter(String operation, String name) {
		return operation(operation).get("parameters")
			.valueStream()
			.filter(parameter -> parameter.get("name").asString().equals(name))
			.findFirst()
			.orElseThrow();
	}

}
