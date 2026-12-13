package io.github.viveksadhu9725.helpdesk;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Full application context against a real PostgreSQL (with pgvector) in Docker.
 *
 * <p>Spring caches a context per unique configuration, so every test that uses exactly this set of
 * annotations shares one context and one database container instead of starting a new one per test
 * class. A test that needs something this cannot give - a real port for {@code BadQueryStringTest}
 * and {@code ForwardedHeadersTest}, because a Tomcat valve is not run by MockMvc - declares its own
 * annotations and pays for a context of its own. Keep those few; everything else belongs here.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, TestUsers.class })
public @interface IntegrationTest {
}
