package io.github.viveksadhu9725.helpdesk.sla;

import org.springframework.data.jpa.repository.JpaRepository;

/** The four SLA policies, looked up by priority. */
public interface SlaPolicyRepository extends JpaRepository<SlaPolicy, Priority> {
}
