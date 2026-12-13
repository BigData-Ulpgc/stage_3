package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.transaction.TransactionContext;
import com.hazelcast.transaction.TransactionOptions;

import java.util.function.Function;

/**
 * Runs a change of a map and a queue as ONE transaction: if the process dies before the commit,
 * neither happens, so a book is never left in a waiting state without its id in the queue.
 */
final class Transactions {

    /** TWO_PHASE (the default) survives the crash of a member during the commit. */
    private static final TransactionOptions OPTIONS = new TransactionOptions()
            .setTransactionType(TransactionOptions.TransactionType.TWO_PHASE);

    private Transactions() {
    }

    /** Committed if {@code work} returns, rolled back if it throws. */
    static <T> T run(HazelcastInstance hazelcast, Function<TransactionContext, T> work) {
        TransactionContext tx = hazelcast.newTransactionContext(OPTIONS);
        tx.beginTransaction();
        T result;
        try {
            result = work.apply(tx);
        } catch (RuntimeException | Error e) {
            tx.rollbackTransaction();
            throw e;
        }
        try {
            tx.commitTransaction();
        } catch (RuntimeException e) {
            try {
                tx.rollbackTransaction();             // what Hazelcast recommends after a failed commit
            } catch (RuntimeException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        }
        return result;
    }
}
