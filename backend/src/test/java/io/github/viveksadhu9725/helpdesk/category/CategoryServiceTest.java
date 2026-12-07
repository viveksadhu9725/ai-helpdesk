package io.github.viveksadhu9725.helpdesk.category;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.category.dto.CategoryResponse;
import io.github.viveksadhu9725.helpdesk.category.dto.CreateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.category.dto.UpdateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

class CategoryServiceTest {

	private static final long ADMIN_ID = 1L;

	private final CategoryRepository categories = mock(CategoryRepository.class);

	private final AdminAccess adminAccess = mock(AdminAccess.class);

	private final CategoryUsage usage = mock(CategoryUsage.class);

	private final CategoryService service = new CategoryService(categories, adminAccess, usage);

	@BeforeEach
	void setUp() {
		when(categories.saveAndFlush(any(Category.class))).thenAnswer(invocation -> {
			Category saved = invocation.getArgument(0);
			if (saved.getId() == null) {
				ReflectionTestUtils.setField(saved, "id", 50L);
			}
			return saved;
		});
	}

	// --- list ---

	@Test
	void listSortsByNameIgnoringCaseThenById() {
		Category beta = category(3L, "beta");
		Category alpha = category(4L, "Alpha");
		Category charlie = category(1L, "CHARLIE");
		Category sameName = category(2L, "ALPHA");
		when(categories.findByActiveTrue()).thenReturn(List.of(beta, alpha, charlie, sameName));

		assertThat(service.list(false)).extracting(CategoryResponse::id).containsExactly(2L, 4L, 3L, 1L);
	}

	@Test
	void listWithInactiveReadsEveryCategory() {
		when(categories.findAll()).thenReturn(List.of(category(1L, "Old")));

		assertThat(service.list(true)).extracting(CategoryResponse::name).containsExactly("Old");
		verify(categories, never()).findByActiveTrue();
	}

	// --- create ---

	@Test
	void createStoresAnActiveCategory() {
		CategoryResponse created = service.create(ADMIN_ID, new CreateCategoryRequest("Hostel", "Rooms and mess."));

		assertThat(created.id()).isEqualTo(50L);
		assertThat(created.name()).isEqualTo("Hostel");
		assertThat(created.description()).isEqualTo("Rooms and mess.");
		assertThat(created.active()).isTrue();
	}

	@Test
	void createWithoutADescriptionStoresAnEmptyOne() {
		assertThat(service.create(ADMIN_ID, new CreateCategoryRequest("Hostel", null)).description()).isEmpty();
	}

	@Test
	void createRefusesANameThatExistsInAnyCase() {
		when(categories.existsByNameIgnoreCase("hostel")).thenReturn(true);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.create(ADMIN_ID, new CreateCategoryRequest("hostel", null)))
			.withMessage(CategoryService.NAME_TAKEN);
		verify(categories, never()).saveAndFlush(any());
	}

	@Test
	void createTurnsALostRaceOnTheUniqueNameIntoAConflict() {
		when(categories.saveAndFlush(any(Category.class))).thenThrow(violation("categories_name_lower_key"));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.create(ADMIN_ID, new CreateCategoryRequest("Hostel", null)));
	}

	@Test
	void createLetsOtherIntegrityErrorsThrough() {
		when(categories.saveAndFlush(any(Category.class))).thenThrow(violation("categories_name_check"));

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> service.create(ADMIN_ID, new CreateCategoryRequest("Hostel", null)));
	}

	@Test
	void createIsRefusedForAFormerAdmin() {
		doThrow(new ForbiddenException(AdminAccess.NO_LONGER_ADMIN)).when(adminAccess).requireActiveAdmin(ADMIN_ID);

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.create(ADMIN_ID, new CreateCategoryRequest("Hostel", null)));
		verifyNoInteractions(categories);
	}

	// --- update ---

	@Test
	void updateChangesOnlyTheGivenFields() {
		Category category = stored(7L, "Hostel", "Rooms.");

		CategoryResponse updated = service.update(ADMIN_ID, 7L, new UpdateCategoryRequest(null, "Rooms and mess.", null));

		assertThat(updated.name()).isEqualTo("Hostel");
		assertThat(updated.description()).isEqualTo("Rooms and mess.");
		assertThat(updated.active()).isTrue();
		assertThat(category.getDescription()).isEqualTo("Rooms and mess.");
	}

	@Test
	void updateCanDeactivateAndReactivate() {
		Category category = stored(7L, "Hostel", "");

		service.update(ADMIN_ID, 7L, new UpdateCategoryRequest(null, null, false));
		assertThat(category.isActive()).isFalse();

		service.update(ADMIN_ID, 7L, new UpdateCategoryRequest(null, null, true));
		assertThat(category.isActive()).isTrue();
	}

	@Test
	void updateRefusesTheNameOfAnotherCategory() {
		stored(7L, "Hostel", "");
		when(categories.existsByNameIgnoreCaseAndIdNot("technical", 7L)).thenReturn(true);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, 7L, new UpdateCategoryRequest("technical", null, null)));
	}

	@Test
	void updateAllowsChangingTheCaseOfItsOwnName() {
		Category category = stored(7L, "Hostel", "");

		service.update(ADMIN_ID, 7L, new UpdateCategoryRequest("HOSTEL", null, null));

		assertThat(category.getName()).isEqualTo("HOSTEL");
	}

	@Test
	void updateTurnsALostRaceOnTheUniqueNameIntoAConflict() {
		stored(7L, "Hostel", "");
		when(categories.saveAndFlush(any(Category.class))).thenThrow(violation("categories_name_lower_key"));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, 7L, new UpdateCategoryRequest("Mess", null, null)));
	}

	@Test
	void updateOfAnUnknownCategoryIsNotFound() {
		when(categories.findById(99L)).thenReturn(Optional.empty());

		assertThatExceptionOfType(NotFoundException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, 99L, new UpdateCategoryRequest("X", null, null)))
			.withMessage(CategoryService.NOT_FOUND);
	}

	@Test
	void updateIsRefusedForAFormerAdmin() {
		doThrow(new ForbiddenException(AdminAccess.NO_LONGER_ADMIN)).when(adminAccess).requireActiveAdmin(ADMIN_ID);

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.update(ADMIN_ID, 7L, new UpdateCategoryRequest("X", null, null)));
		verifyNoInteractions(categories);
	}

	// --- delete ---

	@Test
	void deleteRemovesAnUnusedCategory() {
		Category category = storedForDelete(7L);

		service.delete(ADMIN_ID, 7L);

		verify(categories).delete(category);
	}

	@Test
	void deleteDeactivatesACategoryInUse() {
		Category category = storedForDelete(7L);
		when(usage.isInUse(7L)).thenReturn(true);

		service.delete(ADMIN_ID, 7L);

		assertThat(category.isActive()).isFalse();
		verify(categories, never()).delete(any());
	}

	@Test
	void deleteOfAnUnknownCategoryIsNotFound() {
		when(categories.findByIdForUpdate(99L)).thenReturn(Optional.empty());

		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.delete(ADMIN_ID, 99L));
	}

	@Test
	void deleteIsRefusedForAFormerAdmin() {
		doThrow(new ForbiddenException(AdminAccess.NO_LONGER_ADMIN)).when(adminAccess).requireActiveAdmin(ADMIN_ID);

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> service.delete(ADMIN_ID, 7L));
		verifyNoInteractions(categories);
	}

	// --- get ---

	@Test
	void getOfAnUnknownCategoryIsNotFound() {
		when(categories.findById(99L)).thenReturn(Optional.empty());

		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.get(99L));
	}

	private static Category category(long id, String name) {
		Category category = new Category(name, "");
		ReflectionTestUtils.setField(category, "id", id);
		return category;
	}

	private Category storedForDelete(long id) {
		Category category = category(id, "Hostel");
		when(categories.findByIdForUpdate(id)).thenReturn(Optional.of(category));
		return category;
	}

	private Category stored(long id, String name, String description) {
		Category category = new Category(name, description);
		ReflectionTestUtils.setField(category, "id", id);
		when(categories.findById(id)).thenReturn(Optional.of(category));
		return category;
	}

	private static DataIntegrityViolationException violation(String constraint) {
		return new DataIntegrityViolationException("could not execute statement",
				new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"), constraint));
	}

}
