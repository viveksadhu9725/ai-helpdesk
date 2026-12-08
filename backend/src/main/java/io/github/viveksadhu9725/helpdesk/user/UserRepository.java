package io.github.viveksadhu9725.helpdesk.user;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

/**
 * Users by id and email. Email arguments must already be normalized with
 * {@link EmailNormalizer}: the queries compare exactly, which is what lets them use the unique
 * index on {@code email}. Filtered lists use specifications (see {@link UserSpecifications}).
 */
public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

	Optional<User> findByEmail(String normalizedEmail);

	List<User> findByEmailIn(Collection<String> normalizedEmails);

	boolean existsByEmail(String normalizedEmail);

	long countByRoleAndActiveTrue(Role role);

	/**
	 * Finds a user and locks the row until the transaction ends, so two admins editing the same
	 * user, or a password change racing an admin edit, run one after the other.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.id = :id")
	Optional<User> findByIdForUpdate(Long id);

	/**
	 * Locks every active user with the given role, always in id order. User admin calls this
	 * with {@code ADMIN} before any change that could remove an admin: two such changes then run
	 * one after the other, and the second one sees the result of the first. The fixed order means
	 * two transactions never wait for each other in a circle (a deadlock).
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.role = :role and u.active = true order by u.id")
	List<User> lockActiveByRole(Role role);

}
