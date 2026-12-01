package io.github.viveksadhu9725.helpdesk;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class HelpdeskApplicationTests {

	@Test
	void contextLoads() {
	}

}
