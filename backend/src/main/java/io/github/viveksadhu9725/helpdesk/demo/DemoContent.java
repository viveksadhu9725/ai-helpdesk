package io.github.viveksadhu9725.helpdesk.demo;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.config.YamlMapFactoryBean;
import org.springframework.core.io.ClassPathResource;

import io.github.viveksadhu9725.helpdesk.user.Role;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the files in {@code resources/demo} say.
 *
 * @param people by their key, which the tickets use to refer to them
 */
record DemoContent(Map<String, DemoPerson> people, List<DemoTicket> tickets) {

	/** @param joined how many days ago the account was created */
	record DemoPerson(String name, Role role, int joined) {
	}

	/**
	 * How long a resolved ticket stayed open at the institute. Not the setting: with another number, a ticket
	 * could be closed before the story goes on, for example before its customer reopens it.
	 */
	static final int AUTO_CLOSE_DAYS = 3;

	/** How long its customers could reopen a resolved ticket. Not the setting, for the same reason. */
	static final int REOPEN_DAYS = 7;

	/** Nobody can register a domain that ends with .example (RFC 2606). */
	private static final String DOMAIN = "@northbridge.example";

	static DemoContent load() {
		YamlMapFactoryBean yaml = new YamlMapFactoryBean();
		yaml.setResources(new ClassPathResource("demo/people.yml"), new ClassPathResource("demo/tickets.yml"));
		// Strict, so that a typing mistake in a file is an error and not a missing value.
		return JsonMapper.builder()
			.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build()
			.convertValue(yaml.getObject(), DemoContent.class);
	}

	static String email(String key) {
		return key + DOMAIN;
	}

}
