package io.github.viveksadhu9725.helpdesk.category;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.category.dto.CategoryResponse;
import io.github.viveksadhu9725.helpdesk.category.dto.CreateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.category.dto.UpdateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.persistence.ConstraintViolations;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

/**
 * Ticket categories. Everyone signed in can read them; only admins change them, and every change
 * first checks in the database that the caller is still an active admin ({@link AdminAccess}).
 */
@Service
public class CategoryService {

	static final String NOT_FOUND = "Category not found";

	static final String NAME_TAKEN = "A category with this name already exists";

	/** The unique index on {@code lower(name)} (migration V5). */
	private static final String NAME_UNIQUE_INDEX = "categories_name_lower_key";

	/**
	 * Sorted here rather than in SQL: the database orders text by its collation, which differs
	 * between installations, and the list is short.
	 */
	private static final Comparator<Category> BY_NAME = Comparator
		.comparing(Category::getName, String.CASE_INSENSITIVE_ORDER)
		.thenComparing(Category::getId);

	private static final Logger log = LoggerFactory.getLogger(CategoryService.class);

	private final CategoryRepository categories;

	private final AdminAccess adminAccess;

	private final CategoryUsage usage;

	public CategoryService(CategoryRepository categories, AdminAccess adminAccess, CategoryUsage usage) {
		this.categories = categories;
		this.adminAccess = adminAccess;
		this.usage = usage;
	}

	/**
	 * All categories sorted by name, ignoring case.
	 *
	 * @param includeInactive also return deactivated categories. Only admins may ask for them; the
	 * controller checks that.
	 */
	@Transactional(readOnly = true)
	public List<CategoryResponse> list(boolean includeInactive) {
		List<Category> found = includeInactive ? categories.findAll() : categories.findByActiveTrue();
		return found.stream().sorted(BY_NAME).map(CategoryMapper::toResponse).toList();
	}

	/**
	 * One category, active or not: tickets keep showing their category after it is deactivated.
	 *
	 * @throws NotFoundException if there is no such category
	 */
	@Transactional(readOnly = true)
	public CategoryResponse get(long id) {
		return CategoryMapper.toResponse(find(id));
	}

	/**
	 * Creates an active category.
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws ConflictException if the name is taken, ignoring case
	 */
	@Transactional
	public CategoryResponse create(long actorId, CreateCategoryRequest request) {
		adminAccess.requireActiveAdmin(actorId);
		if (categories.existsByNameIgnoreCase(request.name())) {
			throw new ConflictException(NAME_TAKEN);
		}
		Category category = saveCheckingName(new Category(request.name(), request.description()));
		log.info("Admin {} created category {} ({})", actorId, category.getId(), category.getName());
		return CategoryMapper.toResponse(category);
	}

	/**
	 * Changes the name, description and/or active flag; null fields stay as they are. A category
	 * may change the case of its own name ("hostel" to "Hostel").
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws NotFoundException if there is no such category
	 * @throws ConflictException if another category already has the new name, ignoring case
	 */
	@Transactional
	public CategoryResponse update(long actorId, long id, UpdateCategoryRequest request) {
		adminAccess.requireActiveAdmin(actorId);
		Category category = findForUpdate(id);
		List<String> changed = new ArrayList<>();
		if (request.name() != null && !request.name().equals(category.getName())) {
			if (categories.existsByNameIgnoreCaseAndIdNot(request.name(), id)) {
				throw new ConflictException(NAME_TAKEN);
			}
			changed.add("name was '" + category.getName() + "'");
			category.rename(request.name());
		}
		if (request.description() != null && !request.description().equals(category.getDescription())) {
			category.describe(request.description());
			changed.add("description");
		}
		if (request.active() != null && request.active() != category.isActive()) {
			if (request.active()) {
				category.activate();
			}
			else {
				category.deactivate();
			}
			changed.add(request.active() ? "activated" : "deactivated");
		}
		saveCheckingName(category);
		if (!changed.isEmpty()) {
			log.info("Admin {} changed category {} ({}): {}", actorId, id, category.getName(),
					String.join(", ", changed));
		}
		return CategoryMapper.toResponse(category);
	}

	/**
	 * Deletes a category, or deactivates it when a ticket refers to it, so that old tickets keep
	 * their category. The row is locked first: a ticket created with this category at the same
	 * moment is either seen here or refused there.
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws NotFoundException if there is no such category
	 */
	@Transactional
	public void delete(long actorId, long id) {
		adminAccess.requireActiveAdmin(actorId);
		Category category = findForUpdate(id);
		if (usage.isInUse(id)) {
			category.deactivate();
			log.info("Admin {} deleted category {} ({}): still used by tickets, so it was deactivated instead",
					actorId, id, category.getName());
			return;
		}
		categories.delete(category);
		log.info("Admin {} deleted category {} ({})", actorId, id, category.getName());
	}

	/** Locks the row, so an edit and a delete at the same moment run one after the other. */
	private Category findForUpdate(long id) {
		return categories.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException(NOT_FOUND));
	}

	private Category find(long id) {
		return categories.findById(id).orElseThrow(() -> new NotFoundException(NOT_FOUND));
	}

	/**
	 * Saves and flushes at once, so that a parallel request that took the same name in the
	 * meantime fails here, inside the try, and becomes a 409 instead of a 500.
	 */
	private Category saveCheckingName(Category category) {
		try {
			return categories.saveAndFlush(category);
		}
		catch (DataIntegrityViolationException ex) {
			if (ConstraintViolations.violates(ex, NAME_UNIQUE_INDEX)) {
				throw new ConflictException(NAME_TAKEN);
			}
			throw ex;
		}
	}

}
