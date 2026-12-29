package tv.strohi.twitch.strohkoenigbot.utils.scheduling;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

/**
 * Runs the given code in a new, independent transaction that commits as soon as the code returns.
 * <p>
 * Must be called through the injected Spring bean (never via self-invocation), otherwise the
 * propagation is ignored. A failure inside only rolls back this inner transaction, so a caller
 * that catches the exception does not end up with a rollback-only outer transaction.
 * <p>
 * Entities returned from {@link #call(Supplier)} are detached afterwards: load any lazy
 * relation the caller still needs inside the supplier.
 */
@Component
public class RequiresNewTransactionRunner {
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void run(Runnable runnable) {
		runnable.run();
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public <T> T call(Supplier<T> supplier) {
		return supplier.get();
	}
}
