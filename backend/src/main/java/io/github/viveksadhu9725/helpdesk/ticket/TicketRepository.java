package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

/**
 * Tickets. Every read that ends up in an API response uses an entity graph: category, customer and
 * assignee come with the tickets in one joined query. They are lazy, so without the graph each
 * ticket of a page could cost up to three more queries (the N+1 problem).
 */
public interface TicketRepository extends JpaRepository<Ticket, Long>, JpaSpecificationExecutor<Ticket> {

	@EntityGraph(attributePaths = { "category", "customer", "assignee" })
	Optional<Ticket> findWithDetailsById(Long id);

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

	@Override
	@EntityGraph(attributePaths = { "category", "customer", "assignee" })
	Page<Ticket> findAll(Specification<Ticket> filter, Pageable pageable);

	/** Whether any ticket has this category or had it suggested: the two references that block a delete. */
	@Query(nativeQuery = true, value = """
			select exists (select 1 from tickets
			where category_id = :categoryId or ai_suggested_category_id = :categoryId)""")
	boolean refersToCategory(Long categoryId);

}
