package io.github.viveksadhu9725.helpdesk.user;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Users by id and email. Email arguments must already be normalized with
 * {@link EmailNormalizer}: the queries compare exactly, which is what lets them use the unique
 * index on {@code email}.
 */
public interface UserRepository extends JpaRepository<User, Long> {

	Optional<User> findByEmail(String normalizedEmail);

	boolean existsByEmail(String normalizedEmail);

	long countByRoleAndActiveTrue(Role role);

}
