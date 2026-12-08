package io.github.viveksadhu9725.helpdesk;

import java.util.TimeZone;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import io.github.viveksadhu9725.helpdesk.common.config.RequiredSettings;

@SpringBootApplication
@ConfigurationPropertiesScan
public class HelpdeskApplication {

	public static void main(String[] args) {
		// The PostgreSQL driver sends the JVM time zone when it connects. Using UTC keeps
		// timestamps consistent and avoids host-specific zone names (Windows reports
		// "Asia/Calcutta", which newer PostgreSQL images no longer accept).
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
		application().run(args);
	}

	/**
	 * The application as a real start sets it up: the jar, {@code spring-boot:run} and the
	 * container all come through here, tests don't.
	 *
	 * <p>{@link RequiredSettings} is added as a listener and not as a bean, because it has to run
	 * before the first bean is created. Tests bring their own settings and don't need it.
	 */
	static SpringApplication application() {
		SpringApplication application = new SpringApplication(HelpdeskApplication.class);
		application.addListeners(new RequiredSettings());
		return application;
	}

}
