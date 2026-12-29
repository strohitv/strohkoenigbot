package tv.strohi.twitch.strohkoenigbot.utils.scheduling;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs the given runnable in a new, independent transaction.
 * <p>
 * Must be called through the injected Spring bean (never via self-invocation), otherwise the
 * propagation is ignored. A failure inside the runnable only rolls back this inner transaction,
 * so a caller that catches the exception does not end up with a rollback-only outer transaction.
 */
@Component
public class RequiresNewTransactionRunner {
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void run(Runnable runnable) {
		runnable.run();
	}

	/**
	 * Like {@link #run(Runnable)}, but reads do not wait for row locks held by other transactions
	 * (e.g. S3Downloader inserting new battles), so they can't fail with a Derby lock timeout.
	 * <p>
	 * Reads may see data another transaction has not committed yet. Only use this for display
	 * data such as stream overlays, never for logic that writes based on what it read.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_UNCOMMITTED)
	public void runReadUncommitted(Runnable runnable) {
		runnable.run();
	}
}
