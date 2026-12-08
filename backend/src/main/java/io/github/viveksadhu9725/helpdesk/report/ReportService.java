package io.github.viveksadhu9725.helpdesk.report;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.report.ReportRepository.Changes;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportTrendResponse;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportTrendResponse.TrendBucket;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;

/**
 * The reports for agents and admins.
 *
 * <p>Each report runs several queries. With {@code REPEATABLE_READ} all of them see the database as it was
 * at the first one. Otherwise a ticket that arrives in between would be in some numbers and not in others.
 */
@Service
public class ReportService {

	static final String STAFF_ONLY = "Only agents and admins can read reports.";

	private final ReportRepository reports;

	private final UserAccess userAccess;

	private final Clock clock;

	public ReportService(ReportRepository reports, UserAccess userAccess, Clock clock) {
		this.reports = reports;
		this.userAccess = userAccess;
		this.clock = clock;
	}

	/**
	 * The numbers of one period, and a few about this moment.
	 *
	 * @param from null for the default, see {@link ReportPeriod#of}
	 * @param to null for now
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws ForbiddenException if the caller is a customer
	 * @throws RequestValidationException if the period ends before it starts, or is too long
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReportSummaryResponse summary(long actorId, Instant from, Instant to) {
		requireStaff(actorId);
		ReportPeriod period = ReportPeriod.of(from, to, clock.instant());
		return new ReportSummaryResponse(period.from(), period.to(), reports.ticketCounts(period),
				reports.createdByStatus(period), reports.createdByPriority(period), reports.createdByCategory(period),
				reports.firstResponseTime(period), reports.resolutionTime(period), reports.sla(period),
				reports.escalations(period), reports.current(), reports.agents(period));
	}

	/**
	 * Created, resolved and cancelled tickets for each day or week, and the backlog at its end.
	 *
	 * <p>The backlog is counted once, at the start of the period. From there each bucket adds what came in
	 * and subtracts what was finished.
	 *
	 * @param interval {@code day} or {@code week}
	 * @throws RequestValidationException also if the interval is unknown; everything else is as in
	 * {@link #summary}
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReportTrendResponse trend(long actorId, Instant from, Instant to, String interval) {
		requireStaff(actorId);
		ReportPeriod period = ReportPeriod.of(from, to, clock.instant());
		TrendInterval step = TrendInterval.of(interval);

		long backlog = reports.backlogAt(period.from());
		Map<Instant, Changes> changes = reports.changes(period, step);
		List<TrendBucket> buckets = new ArrayList<>();
		Instant start = period.from();
		while (start.isBefore(period.to())) {
			Instant bucket = step.startOf(start);
			Instant end = earlier(step.next(bucket), period.to());
			Changes change = changes.getOrDefault(bucket, Changes.NONE);
			backlog += change.created() - change.resolved() - change.cancelled();
			buckets.add(new TrendBucket(start, end, change.created(), change.resolved(), change.cancelled(), backlog));
			start = end;
		}
		return new ReportTrendResponse(period.from(), period.to(), step.text(), buckets);
	}

	/** Asks the database, because the role in the access token can be out of date. */
	private void requireStaff(long actorId) {
		if (!userAccess.requireActiveUser(actorId).getRole().isStaff()) {
			throw new ForbiddenException(STAFF_ONLY);
		}
	}

	private static Instant earlier(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

}
