package io.github.viveksadhu9725.helpdesk.notification;

import java.time.Instant;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.NativeQuery;
import org.springframework.data.repository.Repository;

/**
 * Notifications. Every method takes the user, so nobody can get to somebody else's. That is why this is
 * not a {@code JpaRepository}.
 */
public interface NotificationRepository extends Repository<Notification, Long> {

	Page<Notification> findByUserId(Long userId, Pageable pageable);

	Page<Notification> findByUserIdAndReadAtIsNull(Long userId, Pageable pageable);

	/** Answered from the index {@code notifications_user_id_read_at_created_at_idx}. */
	long countByUserIdAndReadAtIsNull(Long userId);

	boolean existsByIdAndUserId(Long id, Long userId);

	/** Keeps the time of the first reading. */
	@Modifying
	@NativeQuery("update notifications set read_at = :now where id = :id and user_id = :userId and read_at is null")
	int markRead(Long id, Long userId, Instant now);

	@Modifying
	@NativeQuery("update notifications set read_at = :now where user_id = :userId and read_at is null")
	int markAllRead(Long userId, Instant now);

}
