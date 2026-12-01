package io.github.viveksadhu9725.helpdesk.common.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * Metadata shown at the top of the OpenAPI document and Swagger UI, and the bearer-token scheme
 * behind Swagger UI's "Authorize" button.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

	static final String BEARER_SCHEME = "bearerAuth";

	/**
	 * The version comes from the Maven build (build-info.properties). When the app runs
	 * without a Maven build, for example straight from some IDEs, it falls back to "dev".
	 */
	@Bean
	public OpenAPI helpdeskOpenApi(ObjectProvider<BuildProperties> buildProperties) {
		BuildProperties build = buildProperties.getIfAvailable();
		String version = build != null ? build.getVersion() : "dev";
		return new OpenAPI().info(new Info()
			.title("AI Helpdesk API")
			.version(version)
			.description("REST API of AI Helpdesk: support tickets with SLA workflows, "
					+ "a knowledge base and AI-assisted replies.")
			.license(new License().name("MIT").url("https://opensource.org/license/mit")))
			.components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
				.type(SecurityScheme.Type.HTTP)
				.scheme("bearer")
				.bearerFormat("JWT")
				.description("Access token from POST /api/v1/auth/login or /register. Paste the token only, "
						+ "without the word Bearer.")))
			// Every operation needs the token, except those marked with an empty @SecurityRequirements.
			.addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
	}

}
