package io.github.viveksadhu9725.helpdesk;

import java.util.TimeZone;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class HelpdeskApplication {

	public static void main(String[] args) {
		// The PostgreSQL driver sends the JVM time zone when it connects. Using UTC keeps
		// timestamps consistent and avoids host-specific zone names (Windows reports
		// "Asia/Calcutta", which newer PostgreSQL images no longer accept).
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
		SpringApplication.run(HelpdeskApplication.class, args);
	}

}
