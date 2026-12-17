package io.github.viveksadhu9725.helpdesk.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.kb.KbDocumentService;
import io.github.viveksadhu9725.helpdesk.kb.KbUploads;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Puts the institute's policy documents into the knowledge base, so the demo has something for the
 * AI to answer from. Only in the {@code demo} profile, and only once.
 *
 * <p>The documents are {@code resources/demo/kb/*.md} - the same eight files the repository's
 * {@code samples/kb/README.md} lists. They are resources of the application rather than loose files
 * in the repository because only what is inside the backend's resources is in the jar, and only what
 * is in the jar is in the container image the demo is deployed from.
 *
 * <p><strong>Nothing here depends on the AI service.</strong> Uploading a document stores it as
 * {@code PENDING} and publishes an event; whether anything indexes it afterwards is the AI's
 * business. The public demo runs with the AI switched off, so {@code PENDING} is where these
 * documents rest there, and that is a knowledge base an admin can see and an upload they can watch
 * rather than an error. On a deployment with the AI switched on they are indexed on the kb pool
 * after startup has finished, because the event is heard after the transaction commits and the work
 * happens on another thread: startup waits for none of it.
 *
 * <p>Runs after {@link DemoDataSeeder}, which creates the demo admin these documents are uploaded
 * by. It is separate from it rather than another step inside it, because it is a different kind of
 * work: that one writes two months of history with JDBC and must do it in one transaction, this one
 * goes through the service the API goes through, so the documents are validated and announced
 * exactly as an admin's own uploads are.
 */
@Component
@Profile("demo")
@Order(DemoKnowledgeBaseSeeder.ORDER)
class DemoKnowledgeBaseSeeder implements ApplicationRunner {

	/** After the demo data, which creates the admin named below. */
	static final int ORDER = DemoDataSeeder.ORDER + 1;

	/** Where the documents are, and the only thing that decides which ones are seeded. */
	static final String DOCUMENTS = "classpath:demo/kb/*.md";

	private static final Logger log = LoggerFactory.getLogger(DemoKnowledgeBaseSeeder.class);

	private final KbDocumentService documents;

	private final UserRepository users;

	DemoKnowledgeBaseSeeder(KbDocumentService documents, UserRepository users) {
		this.documents = documents;
		this.users = users;
	}

	@Override
	public void run(ApplicationArguments args) {
		seed();
	}

	/**
	 * Uploads every document that is not there yet, as the demo admin.
	 *
	 * <p>Idempotent in the way the rest of the demo data is: a restart finds the documents already
	 * there and changes nothing. The filename is what is compared, because that is what makes one of
	 * these documents the same document on a second run - the title and the bytes could both be
	 * edited, and would still be the same policy.
	 *
	 * @return how many documents were uploaded by this run
	 */
	int seed() {
		User admin = demoAdmin();
		if (admin == null) {
			// Nothing to upload them as. The demo data was not created - an existing database, or a
			// failure before this - and inventing an admin here would be this runner deciding
			// something that is DemoDataSeeder's to decide.
			log.info("The knowledge base was left alone, because the demo admin is not there");
			return 0;
		}
		List<String> alreadyThere = this.documents.filenames(admin.getId());
		int uploaded = 0;
		for (Resource document : found()) {
			String filename = document.getFilename();
			if (alreadyThere.contains(filename)) {
				continue;
			}
			this.documents.upload(admin.getId(), KbUploads.check(titleOf(filename), filename, "text/markdown",
					bytesOf(document)));
			uploaded++;
		}
		if (uploaded == 0) {
			log.info("The knowledge base already holds the {} demo policy documents, so nothing was changed",
					alreadyThere.size());
		}
		else {
			log.info("Put {} policy documents into the knowledge base. They are PENDING until the AI service "
					+ "indexes them, which it does on its own pool if it is switched on", uploaded);
		}
		return uploaded;
	}

	/**
	 * The demo's own admin, or null if the demo data is not there.
	 *
	 * <p>Which of the demo people is the admin comes from {@code demo/people.yml}, so there is one
	 * place that decides it and this runner cannot name somebody that file no longer calls an admin.
	 */
	private User demoAdmin() {
		return DemoContent.load()
			.people()
			.entrySet()
			.stream()
			.filter(person -> person.getValue().role() == Role.ADMIN)
			.map(person -> DemoContent.email(person.getKey()))
			.flatMap(email -> this.users.findByEmail(email).stream())
			.filter(user -> user.getRole() == Role.ADMIN)
			.findFirst()
			.orElse(null);
	}

	/**
	 * The documents, by name, so a run always uploads them in the same order.
	 *
	 * <p>A pattern rather than a list of names, so adding a ninth document is adding a file. There is
	 * nothing else in that folder: the index that describes these documents for a reader is the
	 * repository's {@code samples/kb/README.md} and deliberately stays there, so that nothing has to
	 * be filtered out here and nobody can forget to.
	 */
	private static List<Resource> found() {
		try {
			Resource[] documents = new PathMatchingResourcePatternResolver().getResources(DOCUMENTS);
			return Arrays.stream(documents)
				.sorted(Comparator.comparing(Resource::getFilename))
				.toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("The demo policy documents could not be read from " + DOCUMENTS, ex);
		}
	}

	/**
	 * What to call a document in the list: its filename without the extension, with the dashes turned
	 * back into spaces and the first letter capitalised, so {@code fees-and-refunds.md} reads as
	 * "Fees and refunds".
	 */
	private static String titleOf(String filename) {
		String name = filename.substring(0, filename.lastIndexOf('.')).replace('-', ' ');
		return Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	private static byte[] bytesOf(Resource document) {
		try {
			return document.getContentAsByteArray();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("The demo policy document " + document.getFilename() + " could not be read",
					ex);
		}
	}

}
