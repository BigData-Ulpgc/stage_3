package es.ulpgc.bigdata.core.domain.task;

/**
 * A step of the pipeline that workers claim: the state a book waits in, the state while a worker
 * holds it, and the state once done. Publication is not a stage: it is done by the holder of the
 * publisher lease, over every INDEXED book at once.
 */
public enum Stage {
    INGESTION(BookState.PENDING, BookState.INGESTING, BookState.DOWNLOADED),
    INDEXING(BookState.DOWNLOADED, BookState.INDEXING, BookState.INDEXED);

    private final BookState waiting;
    private final BookState working;
    private final BookState done;

    Stage(BookState waiting, BookState working, BookState done) {
        this.waiting = waiting;
        this.working = working;
        this.done = done;
    }

    public BookState waiting() {
        return waiting;
    }

    public BookState working() {
        return working;
    }

    public BookState done() {
        return done;
    }
}
