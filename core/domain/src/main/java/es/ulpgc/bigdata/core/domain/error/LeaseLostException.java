package es.ulpgc.bigdata.core.domain.error;

import es.ulpgc.bigdata.core.domain.task.Claim;

/**
 * The claim is no longer the current one: its lease expired and the book was requeued (and maybe
 * claimed by another worker). The work done under it must be dropped, never recorded.
 */
public final class LeaseLostException extends DomainException {

    private final transient Claim claim;

    public LeaseLostException(Claim claim) {
        super("lease lost: book " + claim.bookId() + ", task " + claim.taskId() + ", " + claim.stage());
        this.claim = claim;
    }

    public Claim claim() {
        return claim;
    }
}
