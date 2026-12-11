package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.Stage;
import es.ulpgc.bigdata.core.domain.task.TaskId;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BookTaskTest {

    private static final BookTask PENDING = BookTask.pending(new BookId(1342), 0);

    @Test
    void theErrorIsTheCodeAndTheMessageCut() {
        assertEquals("NOT_FOUND", BookTask.describe(ErrorCode.NOT_FOUND, " "));
        assertEquals("NOT_FOUND: 404", BookTask.describe(ErrorCode.NOT_FOUND, " 404\n"));
        assertEquals(BookTask.MAX_ERROR_LENGTH, BookTask.describe(ErrorCode.INTERNAL_ERROR, "x".repeat(1_000)).length());
    }

    @Test
    void aClaimIsHeldOnlyWhileTheBookIsInItsWorkingState() {
        BookTask claimed = PENDING.claimed(Stage.INGESTION, new NodeId("node-1"), TaskId.random(), 120_000, 0);
        BookTask completed = claimed.completed(Stage.INGESTION, 1_000);

        assertTrue(claimed.isHeldBy(claimed.toClaim(Stage.INGESTION)));
        assertFalse(completed.isHeldBy(claimed.toClaim(Stage.INGESTION)), "the task id is kept, the claim is over");
    }

    @Test
    void aStateThatDoesNotExistIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new BookTask(1, "LOST", null, null, 0, 0, null, 0, 0, 0));
    }
}
