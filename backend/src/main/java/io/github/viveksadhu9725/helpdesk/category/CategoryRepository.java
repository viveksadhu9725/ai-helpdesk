package io.github.viveksadhu9725.helpdesk.category;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

/**
 * Categories. The name checks compare {@code lower(name)}, the same expression as the unique
 * index, so they agree with the database about what counts as a duplicate.
 */
public interface CategoryRepository extends JpaRepository<Category, Long> {

	List<Category> findByActiveTrue();

	/**
	 * Finds a category and keeps it from being changed or deleted until the transaction ends. Used
	 * when a ticket is created with it. It is a shared lock: tickets created at the same moment with
	 * the same category don't wait for each other, only an admin changing the category does.
	 */
	@Lock(LockModeType.PESSIMISTIC_READ)
	@Query("select c from Category c where c.id = :id")
	Optional<Category> findByIdForShare(Long id);

	/**
	 * Finds a category and locks it until the transaction ends, for every edit and delete. Waits for
	 * tickets that are being created with it (see {@link #findByIdForShare}), so a delete sees them.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Category c where c.id = :id")
	Optional<Category> findByIdForUpdate(Long id);

	@Query("select count(c) > 0 from Category c where lower(c.name) = lower(:name)")
	boolean existsByNameIgnoreCase(String name);

	@Query("select count(c) > 0 from Category c where lower(c.name) = lower(:name) and c.id <> :id")
	boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

}
