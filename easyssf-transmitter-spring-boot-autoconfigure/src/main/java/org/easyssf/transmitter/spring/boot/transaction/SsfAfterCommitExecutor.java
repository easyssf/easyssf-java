package org.easyssf.transmitter.spring.boot.transaction;

import java.util.concurrent.Executor;

import org.springframework.transaction.support.TransactionSynchronization;

import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive;
import static org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization;

/**
 * Runs a task when the transaction of the calling thread has committed, and at once if
 * there is none. A task of a transaction that is rolled back is not run.
 *
 * <p>
 * The transmitter is given this for the push of a SET that was just queued: a SET that is
 * published in a transaction is in the outbox only when the transaction has committed, so
 * pushing it before would find nothing, and after a rollback there is nothing to push.
 */
public class SsfAfterCommitExecutor implements Executor {

    @Override
    public void execute(Runnable task) {
        if (isSynchronizationActive() && isActualTransactionActive()) {
            registerSynchronization(new SsfTransactionSynchronization(task));
            return;
        }
        task.run();
    }

    private static class SsfTransactionSynchronization implements TransactionSynchronization {

        private final Runnable task;

        public SsfTransactionSynchronization(Runnable task) {
            this.task = task;
        }

        @Override
        public void afterCommit() {
            task.run();
        }
    }
}
