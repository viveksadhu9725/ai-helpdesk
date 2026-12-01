package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@IntegrationTest
class ApiDocsTest {

	@Autowired
	private MockMvcTester mvc;

	@Test
	void openApiDocumentHasProjectTitle() {
		assertThat(mvc.get().uri("/v3/api-docs"))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.info.title")
			.isEqualTo("AI Helpdesk API");
	}

	@Test
	void documentDeclaresBearerJwtAuthenticationForEveryOperation() {
		var docs = mvc.get().uri("/v3/api-docs").exchange();

		assertThat(docs).bodyJson().extractingPath("$.components.securitySchemes.bearerAuth.type").isEqualTo("http");
		assertThat(docs).bodyJson().extractingPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer");
		assertThat(docs).bodyJson()
			.extractingPath("$.components.securitySchemes.bearerAuth.bearerFormat")
			.isEqualTo("JWT");
		assertThat(docs).bodyJson().extractingPath("$.security[0].bearerAuth").asArray().isEmpty();
	}

	@Test
	void signUpAndLoginAreMarkedPublic() {
		var docs = mvc.get().uri("/v3/api-docs").exchange();

		assertThat(docs).bodyJson().extractingPath("$.paths['/api/v1/auth/register'].post.security").asArray().isEmpty();
		assertThat(docs).bodyJson().extractingPath("$.paths['/api/v1/auth/login'].post.security").asArray().isEmpty();
		// No own entry: the operation inherits the global bearer requirement.
		assertThat(docs).bodyJson().doesNotHavePath("$.paths['/api/v1/auth/me'].get.security");
	}

	@Test
	void swaggerUiPathRedirectsToTheUi() {
		assertThat(mvc.get().uri("/swagger-ui.html"))
			.hasStatus3xxRedirection()
			.redirectedUrl()
			.contains("/swagger-ui/index.html");
	}

}
