package io.github.viveksadhu9725.helpdesk.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class PageResponseTest {

	@Test
	void copiesThePageNumbersAndMapsTheContent() {
		var page = new PageImpl<>(List.of(1, 2), PageRequest.of(1, 2), 5);

		PageResponse<String> response = PageResponse.from(page, number -> "#" + number);

		assertThat(response.content()).containsExactly("#1", "#2");
		assertThat(response.page()).isEqualTo(1);
		assertThat(response.size()).isEqualTo(2);
		assertThat(response.totalElements()).isEqualTo(5);
		assertThat(response.totalPages()).isEqualTo(3);
	}

	@Test
	void anEmptyResultHasNoPages() {
		var page = new PageImpl<Integer>(List.of(), PageRequest.of(0, 20), 0);

		PageResponse<Integer> response = PageResponse.from(page, number -> number);

		assertThat(response.content()).isEmpty();
		assertThat(response.totalElements()).isZero();
		assertThat(response.totalPages()).isZero();
	}

}
