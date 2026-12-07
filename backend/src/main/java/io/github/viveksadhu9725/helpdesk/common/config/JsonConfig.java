package io.github.viveksadhu9725.helpdesk.common.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/** JSON rules that {@code application.yml} has no setting for, or that only work together with one. */
@Configuration
public class JsonConfig {

	/**
	 * Text is never read as a number or a boolean. By default Jackson accepts {@code "3"} for a
	 * number, and turns {@code ""}, {@code "  "} and {@code "null"} into null. Null means "leave it as
	 * it is" or "unassign" in this API, so an empty form field would change a ticket by accident.
	 * Switching off scalar coercion alone still lets blank text through.
	 */
	@Bean
	JsonMapperBuilderCustomizer textIsNotANumber() {
		return builder -> builder.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
			.withCoercionConfig(LogicalType.Integer,
					config -> config.setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail))
			.withCoercionConfig(LogicalType.Boolean,
					config -> config.setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail));
	}

}
