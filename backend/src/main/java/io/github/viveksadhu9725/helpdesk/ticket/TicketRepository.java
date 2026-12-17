package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

/**
 * Tickets. Every read that ends up in an API response uses an entity graph: category, customer and
 * assignee come with the tickets in one joined query. They are lazy, so without the graph each
 * ticket of a page could cost up to three more queries (the N+1 problem).
 */
public interface TicketRepository extends JpaRepository<Ticket, Long>, JpaSpecificationExecutor<Ticket> {

	/** Hibernate's value for {@code for update skip locked} ({@code Timeouts.SKIP_LOCKED_MILLI}). */
	String SKIP_LOCKED = "-2";

	@EntityGraph(attributePaths = { "category", "customer", "assignee" })
	Optional<Ticket> findWithDetailsById(Long id);

	/**
	 * The same, with the AI's suggested category as well, for the endpoints that read or decide about a
	 * suggestion. Without the graph, reading the suggested category's name would be another query per
	 * ticket, and a deleted one would come out as an exception from a lazy proxy rather than as null.
	 */
	@EntityGraph(attributePaths = { "category", "customer", "assignee", "aiSuggestedCategory" })
	Optional<Ticket> findWithAiSuggestionById(Long id);

	/** Empty both for an unknown ticket and for one that belongs to someone else. */
	@EntityGraph(attributePaths = { "category", "customer", "assignee" })
	Optional<Ticket> findByIdAndCustomerId(Long id, Long customerId);

	boolean existsByIdAndCustomerId(Long id, Long customerId);

	/**
	 * Finds a ticket and locks it until the transaction ends, for adding a comment (see
	 * {@link TicketCommentService#create}). Without the entity graph: PostgreSQL can't lock rows of an
	 * outer join.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from Ticket t where t.id = :id")
	Optional<Ticket> findByIdForUpdate(Long id);

	/** The same for a customer, who can't lock someone else's ticket. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from Ticket t where t.id = :id and t.customer.id = :customerId")
	Optional<Ticket> findByIdAndCustomerIdForUpdate(Long id, Long customerId);

	/**
	 * The same for a job, which doesn't wait. Empty when somebody else is changing the ticket, or when
	 * it no longer exists.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
	@Query("select t from Ticket t where t.id = :id")
	Optional<Ticket> findByIdForUpdateSkipLocked(Long id);

	/**
	 * Tickets with a missed deadline that is not marked yet, as {@link Ticket#markIfMissed} decides it.
	 * The statuses are written out, because PostgreSQL only uses {@code tickets_active_idx} when it sees
	 * them in the query.
	 */
	@Query("""
			select t.id from Ticket t where t.id > :afterId and t.status in (OPEN, IN_PROGRESS, WAITING_ON_CUSTOMER)
			and ((t.firstRespondedAt is null and not t.firstResponseBreached and t.firstResponseDueAt <= :now)
				or (not t.resolutionBreached and t.resolutionDueAt <= :now))
			order by t.id""")
	List<Long> findOverdueIds(Instant now, long afterId, Limit limit);

	/**
	 * Tickets that were resolved at {@code until} or before. If the customer wrote something after that,
	 * the team must also have answered it at {@code until} or before.
	 */
	@Query("""
			select t.id from Ticket t where t.id > :afterId and t.status = RESOLVED and t.resolvedAt <= :until
			and not exists (select 1 from TicketComment c
				where c.ticket = t and c.author = t.customer and c.internal = false and c.createdAt > t.resolvedAt
				and not exists (select 1 from TicketComment a where a.ticket = t and a.author <> c.author
					and a.internal = false and a.id > c.id and a.createdAt <= :until))
			order by t.id""")
	List<Long> findForgottenIds(Instant until, long afterId, Limit limit);

	@Override
	@EntityGraph(attributePaths = { "category", "customer", "assignee" })
	Page<Ticket> findAll(Specification<Ticket> filter, Pageable pageable);

	/** Whether any ticket has this category or had it suggested: the two references that block a delete. */
	@Query(nativeQuery = true, value = """
			select exists (select 1 from tickets
			where category_id = :categoryId or ai_suggested_category_id = :categoryId)""")
	boolean refersToCategory(Long categoryId);

}
