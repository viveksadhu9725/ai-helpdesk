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
	void swaggerUiPathRedirectsToTheUi() {
		assertThat(mvc.get().uri("/swagger-ui.html"))
			.hasStatus3xxRedirection()
			.redirectedUrl()
			.contains("/swagger-ui/index.html");
	}

}
