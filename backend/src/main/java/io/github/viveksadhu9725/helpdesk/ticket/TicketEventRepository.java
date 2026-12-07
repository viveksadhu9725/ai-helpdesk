package io.github.viveksadhu9725.helpdesk.ticket;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Reads the history of tickets. There is nothing to change or delete it with, on purpose. */
public interface TicketEventRepository extends Repository<TicketEvent, Long> {

	/** With the actors in the same query, so a page doesn't need one more query per event. */
	@EntityGraph(attributePaths = "actor")
	Page<TicketEvent> findByTicketId(Long ticketId, Pageable pageable);

}
