package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.contract.BookSourceContract;
import es.ulpgc.bigdata.core.application.contract.DocumentStoreContract;
import es.ulpgc.bigdata.core.application.contract.IndexPublisherContract;
import es.ulpgc.bigdata.core.application.contract.IndexReaderContract;
import es.ulpgc.bigdata.core.application.contract.IndexWriterContract;
import es.ulpgc.bigdata.core.application.contract.LeaderLeaseContract;
import es.ulpgc.bigdata.core.application.contract.ServiceRegistryContract;
import es.ulpgc.bigdata.core.application.contract.WorkCoordinatorContract;
import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Nested;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Every fake passes the contract of its port, the same test the real adapter will pass. An
 * adapter does the same in its own module: a class that extends the contract.
 */
class InMemoryAdaptersContractTest {

    @Nested
    class BookSourceFake extends BookSourceContract {
        @Override
        protected BookSource sourceWith(Map<BookId, String> texts) {
            return new InMemoryBookSource(texts);
        }
    }

    @Nested
    class DocumentStoreFake extends DocumentStoreContract {
        @Override
        protected DocumentStore newStore() {
            return new InMemoryDocumentStore();
        }
    }

    @Nested
    class WorkCoordinatorFake extends WorkCoordinatorContract {
        @Override
        protected WorkCoordinator newCoordinator(MutableClock clock, Duration lease, int maxAttempts) {
            return new InMemoryWorkCoordinator(clock, lease, maxAttempts);
        }
    }

    @Nested
    class LeaderLeaseFake extends LeaderLeaseContract {
        @Override
        protected LeaderLease newLease(MutableClock clock, Duration ttl) {
            return new InMemoryLeaderLease(clock, ttl);
        }
    }

    @Nested
    class IndexWriterFake extends IndexWriterContract<InMemoryIndexWriter> {
        @Override
        protected InMemoryIndexWriter newWriter() {
            return new InMemoryIndexWriter();
        }

        @Override
        protected List<BookId> storedPostings(InMemoryIndexWriter writer, String term) {
            return writer.postings(term);
        }
    }

    @Nested
    class IndexPublisherFake extends IndexPublisherContract {
        @Override
        protected IndexPublisher newPublisher(MutableClock clock) {
            return new InMemoryIndexPublisher(clock);
        }
    }

    @Nested
    class IndexReaderFake extends IndexReaderContract {
        @Override
        protected IndexReader emptyReader() {
            return new InMemoryIndexReader();
        }

        @Override
        protected IndexReader readerServing(Manifest manifest, List<IndexedBook> written) {
            InMemoryIndexReader reader = new InMemoryIndexReader();
            reader.serve(manifest, written);
            return reader;
        }
    }

    @Nested
    class ServiceRegistryFake extends ServiceRegistryContract<InMemoryServiceRegistry> {
        @Override
        protected InMemoryServiceRegistry newRegistry() {
            return new InMemoryServiceRegistry();
        }

        @Override
        protected boolean isRegistered(InMemoryServiceRegistry registry, ServiceInstance instance) {
            return registry.registered().filter(instance::equals).isPresent();
        }

        @Override
        protected boolean isRoutable(InMemoryServiceRegistry registry, ServiceInstance instance) {
            return isRegistered(registry, instance) && registry.isReady();
        }
    }
}
