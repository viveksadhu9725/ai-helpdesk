package io.github.viveksadhu9725.helpdesk.demo;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.PastTicket;
import io.github.viveksadhu9725.helpdesk.ticket.PastTicketWriter;
import io.github.viveksadhu9725.helpdesk.user.AdminProperties;
import io.github.viveksadhu9725.helpdesk.user.InitialAdminSeeder;
import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Fills an empty database with two months in the life of a fictional coaching institute, so the API, the lists
 * and the reports have something to show. Only in the {@code demo} profile, and only once.
 *
 * <p>It runs after {@link InitialAdminSeeder}. The other way round, the demo admin would count as the first
 * admin, and the real one would never be created.
 */
@Component
@Profile("demo")
@Order(DemoDataSeeder.ORDER)
class DemoDataSeeder implements ApplicationRunner {

	/** After the real admin, and before anything that needs the demo people. */
	static final int ORDER = InitialAdminSeeder.ORDER + 1;

	private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

	/** What a run did. Returned so tests can check the decision, not only its effects. */
	enum Outcome {
		CREATED, ALREADY_THERE, OTHER_TICKETS
	}

	private final DemoProperties properties;

	private final AdminProperties realAdmin;

	private final PasswordPolicy passwordPolicy;

	private final PasswordEncoder passwordEncoder;

	private final UserRepository users;

	private final CategoryRepository categories;

	private final SlaPolicyService slaPolicies;

	private final NamedParameterJdbcTemplate jdbc;

	private final TransactionTemplate transaction;

	private final Clock clock;

	private final Environment environment;

	DemoDataSeeder(DemoProperties properties, AdminProperties realAdmin, PasswordPolicy passwordPolicy,
			PasswordEncoder passwordEncoder, UserRepository users, CategoryRepository categories,
			SlaPolicyService slaPolicies, NamedParameterJdbcTemplate jdbc,
			PlatformTransactionManager transactionManager, Clock clock, Environment environment) {
		this.properties = properties;
		this.realAdmin = realAdmin;
		this.passwordPolicy = passwordPolicy;
		this.passwordEncoder = passwordEncoder;
		this.users = users;
		this.categories = categories;
		this.slaPolicies = slaPolicies;
		this.jdbc = jdbc;
		this.transaction = new TransactionTemplate(transactionManager);
		this.clock = clock;
		this.environment = environment;
	}

	@Override
	public void run(ApplicationArguments args) {
		seed();
	}

	/**
	 * Creates everything in one transaction, or nothing at all:
	 * <ol>
	 * <li>one of the demo accounts exists: the data is there already, do nothing;</li>
	 * <li>there are tickets: somebody works with this database, so leave it alone and log a warning;</li>
	 * <li>otherwise: create the people, the tickets, their comments and their history.</li>
	 * </ol>
	 *
	 * @throws IllegalStateException if a password is missing or not accepted, see {@link DemoProperties}
	 */
	Outcome seed() {
		Instant start = clock.instant();
		DemoContent content = DemoContent.load();
		List<String> emails = content.people().keySet().stream().map(DemoContent::email).toList();
		int existing = users.findByEmailIn(emails).size();
		if (existing > 0) {
			log.info("Demo data is already there ({} of {} demo accounts exist), so nothing was changed", existing,
					emails.size());
			return Outcome.ALREADY_THERE;
		}
		if (count("tickets") > 0) {
			log.warn("No demo data was created, because this database already has tickets. "
					+ "Use an empty database for the demo, or start without the demo profile.");
			return Outcome.OTHER_TICKETS;
		}
		properties.check(passwordPolicy, realAdmin.password(), environment.matchesProfiles("dev & !prod"));
		// Slow on purpose, as it must be for passwords. So once for each role, and before the transaction.
		Map<Role, String> hashes = new EnumMap<>(Map.of(Role.ADMIN, passwordEncoder.encode(properties.adminPassword()),
				Role.AGENT, passwordEncoder.encode(properties.agentPassword()), Role.CUSTOMER,
				passwordEncoder.encode(properties.customerPassword())));
		transaction.executeWithoutResult(status -> create(content, emails, hashes, start));
		log.info("Created the demo data: {} people, {} tickets, {} comments and {} history entries in {} ms", emails.size(),
				count("tickets"), count("ticket_comments"), count("ticket_events"),
				Duration.between(start, clock.instant()).toMillis());
		return Outcome.CREATED;
	}

	private void create(DemoContent content, List<String> emails, Map<Role, String> hashes, Instant now) {
		insertPeople(content, hashes, now);
		Map<String, User> byEmail = new HashMap<>();
		users.findByEmailIn(emails).forEach(user -> byEmail.put(user.getEmail(), user));
		Map<String, User> people = new HashMap<>();
		content.people().keySet().forEach(key -> people.put(key, byEmail.get(DemoContent.email(key))));
		Map<String, Category> byName = new HashMap<>();
		categories.findByActiveTrue().forEach(category -> byName.put(category.getName(), category));

		PastTicket.Rules rules = new PastTicket.Rules(slaPolicies::dueTimes, DemoContent.AUTO_CLOSE_DAYS,
				DemoContent.REOPEN_DAYS);
		List<PastTicket> tickets = content.tickets()
			.stream()
			.map(ticket -> ticket.replay(rules, people, byName, now))
			.toList();
		new PastTicketWriter(jdbc).insert(tickets);
		jdbc.update("""
				update users u set last_login_at = (select max(e.created_at) from ticket_events e where e.actor_id = u.id)
				where email in (:emails)""", Map.of("emails", emails));
	}

	/** With JDBC, because an entity can't be created in the past: it always gets the current time. */
	private void insertPeople(DemoContent content, Map<Role, String> hashes, Instant now) {
		SqlParameterSource[] rows = content.people()
			.entrySet()
			.stream()
			.map(entry -> new MapSqlParameterSource("email", DemoContent.email(entry.getKey()))
				.addValue("hash", hashes.get(entry.getValue().role()))
				.addValue("name", entry.getValue().name())
				.addValue("role", entry.getValue().role().name())
				.addValue("joined", now.minus(Duration.ofDays(entry.getValue().joined())).atOffset(ZoneOffset.UTC)))
			.toArray(SqlParameterSource[]::new);
		jdbc.batchUpdate("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (:email, :hash, :name, :role, :joined, :joined)""", rows);
	}

	private long count(String table) {
		return jdbc.getJdbcOperations().queryForObject("select count(*) from " + table, Long.class);
	}

}
