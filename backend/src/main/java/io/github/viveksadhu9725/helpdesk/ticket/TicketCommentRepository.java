package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/**
 * Comments. Every read for a caller takes {@code withInternal}, so no caller can forget to decide whether internal
 * notes belong in the answer. That is why this is not a {@code JpaRepository}: its {@code findAll} and
 * {@code findById} would return them to everyone. Authors come with the comments in one joined query.
 */
public interface TicketCommentRepository extends Repository<TicketComment, Long> {

	TicketComment save(TicketComment comment);

	@EntityGraph(attributePaths = "author")
	@Query("select c from TicketComment c where c.ticket.id = :ticketId and (c.internal = false or :withInternal = true)")
	Page<TicketComment> findVisible(Long ticketId, boolean withInternal, Pageable pageable);

	@EntityGraph(attributePaths = "author")
	@Query("""
			select c from TicketComment c where c.id = :id and c.ticket.id = :ticketId
			and (c.internal = false or :withInternal = true)""")
	Optional<TicketComment> findVisibleById(Long ticketId, Long id, boolean withInternal);

	/**
	 * Whether the customer wrote something after the ticket was resolved and the team has not answered it,
	 * or only after {@code answeredUntil}. Only public comments count. The same condition is in
	 * {@link TicketRepository#findForgottenIds}.
	 */
	@Query("""
			select count(c) > 0 from TicketComment c
			where c.ticket.id = :ticketId and c.author = c.ticket.customer and c.internal = false
			and c.createdAt > c.ticket.resolvedAt
			and not exists (select 1 from TicketComment a where a.ticket = c.ticket and a.author <> c.author
				and a.internal = false and a.id > c.id and a.createdAt <= :answeredUntil)""")
	boolean hasOpenReply(Long ticketId, Instant answeredUntil);

	/** One query for a whole page of tickets. Tickets without comments are missing from the result. */
	@Query("""
			select new io.github.viveksadhu9725.helpdesk.ticket.TicketCommentRepository$CommentCount(c.ticket.id, count(c))
			from TicketComment c where c.ticket.id in :ticketIds and (c.internal = false or :withInternal = true)
			group by c.ticket.id""")
	List<CommentCount> countVisible(Collection<Long> ticketIds, boolean withInternal);

	record CommentCount(Long ticketId, Long comments) {
	}

}
