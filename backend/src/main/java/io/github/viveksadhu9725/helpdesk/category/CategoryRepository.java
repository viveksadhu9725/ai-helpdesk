package io.github.viveksadhu9725.helpdesk.category;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * Categories. The name checks compare {@code lower(name)}, the same expression as the unique
 * index, so they agree with the database about what counts as a duplicate.
 */
public interface CategoryRepository extends JpaRepository<Category, Long> {

	List<Category> findByActiveTrue();

	@Query("select count(c) > 0 from Category c where lower(c.name) = lower(:name)")
	boolean existsByNameIgnoreCase(String name);

	@Query("select count(c) > 0 from Category c where lower(c.name) = lower(:name) and c.id <> :id")
	boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

}
