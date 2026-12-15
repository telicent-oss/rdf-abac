package io.telicent.jena.abac.labels.store.rocksdb.modern;

import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.StoreFmt;
import io.telicent.jena.abac.labels.StoreFmtByHash;
import io.telicent.jena.abac.labels.hashing.HasherUtil;
import org.apache.jena.atlas.lib.Cache;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.TxnType;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.Transactional;
import org.apache.jena.sparql.sse.SSE;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rocksdb.RocksDBException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests that ending a write transaction invalidates only the label cache entries the transaction made stale, rather than
 * the whole label cache, while never leaving a stale label cached.
 */
public class TestDictionaryLabelStoreRocksDBCacheInvalidation {

    private static final Label LABEL = Label.fromText("label");
    private static final Label REPLACEMENT = Label.fromText("replacement");

    /**
     * A store that counts database lookups, so a test can tell a cache hit from a miss
     */
    private static final class CountingStore extends DictionaryLabelStoreRocksDB {
        private final AtomicInteger lookups = new AtomicInteger();

        CountingStore(File dbPath, StoreFmt storeFmt) throws IOException, RocksDBException {
            super(dbPath, storeFmt);
        }

        @Override
        protected Label labelForQuadInternal(Quad quad) {
            this.lookups.incrementAndGet();
            return super.labelForQuadInternal(quad);
        }

        int lookups() {
            return this.lookups.get();
        }
    }

    private CountingStore store;
    private Transactional transactional;
    private ExecutorService otherThread;

    @BeforeEach
    void setup() throws Exception {
        this.store = new CountingStore(Files.createTempDirectory("rocks").toFile(),
                                       new StoreFmtByHash(HasherUtil.createXX128Hasher()));
        this.transactional = this.store.getTransactional();
        this.otherThread = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void teardown() throws Exception {
        this.otherThread.shutdownNow();
        this.store.close();
    }

    private Label readOnOtherThread(Quad quad) throws Exception {
        return this.otherThread.submit(() -> this.store.labelForQuad(quad)).get(30, TimeUnit.SECONDS);
    }

    private long metric(String name) {
        return this.store.getMetrics().get(name);
    }

    private void commitBulkWrite(List<Quad> quads, Label label) {
        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(quads, label);
        this.transactional.commit();
    }

    @Test
    void givenNoncanonicalLiteralCachedAsMissing_whenWriteCommits_thenBothFormsSeeLabel() throws Exception {
        Quad original = SSE.parseQuad("(:g :s :p \"01\"^^<http://www.w3.org/2001/XMLSchema#integer>)");
        Quad normalized = SSE.parseQuad("(:g :s :p \"1\"^^<http://www.w3.org/2001/XMLSchema#integer>)");
        Assertions.assertNotEquals(original, normalized);
        Assertions.assertNull(readOnOtherThread(original));

        commitBulkWrite(List.of(original), LABEL);

        Assertions.assertEquals(LABEL, readOnOtherThread(original));
        int lookups = this.store.lookups();
        Assertions.assertEquals(LABEL, this.store.labelForQuad(normalized));
        Assertions.assertEquals(lookups, this.store.lookups(), "Equivalent literals should share a cache entry");
    }

    @Test
    @SuppressWarnings("unchecked")
    void givenRefreshedEntryEvictedBeforeCommit_whenReaderReloadsOldLabel_thenCommitInvalidatesIt() throws Exception {
        Quad cached = SSE.parseQuad("(:g :cached :p :o)");
        Quad fresh = SSE.parseQuad("(:g :fresh :p :o)");
        this.store.add(cached, LABEL);

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(cached, fresh), REPLACEMENT);
        // Simulate capacity eviction without filling the million-entry cache.
        var field = DictionaryLabelStoreRocksDB.class.getDeclaredField("labelCache");
        field.setAccessible(true);
        ((Cache<Quad, Label>) field.get(this.store)).remove(cached);
        Assertions.assertEquals(LABEL, readOnOtherThread(cached));
        this.transactional.commit();

        Assertions.assertEquals(REPLACEMENT, readOnOtherThread(cached));
        Assertions.assertEquals(2L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_QUAD_INVALIDATIONS));
    }

    @Test
    void givenTrackingLimit_whenDuplicateAndOversizedBatchesRecorded_thenTrackingStopsAtLimit() {
        Quad first = SSE.parseQuad("(:g :first :p :o)");
        Quad second = SSE.parseQuad("(:g :second :p :o)");
        Quad third = SSE.parseQuad("(:g :third :p :o)");
        var changes = new DictionaryLabelStoreRocksDB.CacheChanges(2);
        changes.record(List.of(first, first));
        changes.record(List.of(first, second));
        Assertions.assertFalse(changes.overflowed());
        Assertions.assertEquals(2, changes.all().size());

        // The iterator deliberately fails if tracking continues past the first quad beyond the limit.
        changes.record(new AbstractCollection<Quad>() {
            @Override
            public int size() {
                return Integer.MAX_VALUE;
            }

            @Override
            public Iterator<Quad> iterator() {
                return new Iterator<>() {
                    private boolean consumed;

                    @Override
                    public boolean hasNext() {
                        return true;
                    }

                    @Override
                    public Quad next() {
                        Assertions.assertFalse(consumed, "Stop consuming an oversized batch as soon as tracking overflows");
                        consumed = true;
                        return third;
                    }
                };
            }
        });
        Assertions.assertTrue(changes.overflowed());
        Assertions.assertTrue(changes.all().isEmpty());
        changes.record(List.of(first));
        Assertions.assertTrue(changes.all().isEmpty());
    }

    @Test
    void givenConfiguredLimit_whenDistinctWritesExceedIt_thenFullInvalidationIsUsed() throws Exception {
        String property = DictionaryLabelStoreRocksDB.MAX_TRACKED_QUADS_PROPERTY;
        String previous = System.getProperty(property);
        try {
            System.setProperty(property, "2");
            try (CountingStore configured = new CountingStore(Files.createTempDirectory("rocks-limit").toFile(),
                                                              new StoreFmtByHash(HasherUtil.createXX128Hasher()))) {
                Transactional txn = configured.getTransactional();
                Quad first = SSE.parseQuad("(:g :first :p :o)");
                Quad second = SSE.parseQuad("(:g :second :p :o)");
                Quad third = SSE.parseQuad("(:g :third :p :o)");
                txn.begin(TxnType.WRITE);
                configured.addAll(List.of(first, second), LABEL);
                configured.addAll(List.of(first), LABEL);
                txn.commit();
                Assertions.assertEquals(0L, configured.getMetrics().get(
                        DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
                txn.begin(TxnType.WRITE);
                configured.addAll(List.of(first, second), REPLACEMENT);
                configured.addAll(List.of(third), REPLACEMENT);
                txn.commit();
                Assertions.assertEquals(1L, configured.getMetrics().get(
                        DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
            }
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    @Test
    void givenReadTransaction_whenAborted_thenCacheAndInvalidationMetricsAreKept() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        this.store.add(quad, LABEL);
        int lookups = this.store.lookups();
        this.transactional.begin(TxnType.READ);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        this.transactional.abort();
        this.transactional.end();

        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        Assertions.assertEquals(lookups, this.store.lookups());
        Assertions.assertEquals(0L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
        Assertions.assertEquals(0L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_QUAD_INVALIDATIONS));
    }

    @Test
    void givenReaderCachesNoLabelBeforeCommit_whenBulkWriteCommits_thenNewLabelIsSeen() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(quad), LABEL);
        // Another thread only sees committed data, so caches "no label" (Label.EMPTY) for the quad
        Assertions.assertNull(readOnOtherThread(quad));
        this.transactional.commit();

        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        Assertions.assertEquals(LABEL, readOnOtherThread(quad));
    }

    @Test
    void givenReaderCachesOldLabelBeforeCommit_whenBulkRelabelCommits_thenNewLabelIsSeen() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        commitBulkWrite(List.of(quad), LABEL);

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(quad), REPLACEMENT);
        // The quad wasn't cached when it was relabelled; another thread now caches the committed, old, label
        Assertions.assertEquals(LABEL, readOnOtherThread(quad));
        this.transactional.commit();

        Assertions.assertEquals(REPLACEMENT, this.store.labelForQuad(quad));
        Assertions.assertEquals(REPLACEMENT, readOnOtherThread(quad));
    }

    @Test
    void givenUnrelatedCachedLabels_whenBulkWriteCommits_thenTheyStayCached() throws Exception {
        Quad cached = SSE.parseQuad("(:g :s1 :p :o)");
        Quad unlabelled = SSE.parseQuad("(:g :s2 :p :o)");
        commitBulkWrite(List.of(cached), LABEL);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(cached));
        Assertions.assertNull(this.store.labelForQuad(unlabelled));
        int lookups = this.store.lookups();

        commitBulkWrite(List.of(SSE.parseQuad("(:g :s3 :p :o)"), SSE.parseQuad("(:g :s4 :p :o)")), REPLACEMENT);

        Assertions.assertEquals(LABEL, this.store.labelForQuad(cached));
        Assertions.assertNull(this.store.labelForQuad(unlabelled));
        Assertions.assertEquals(lookups, this.store.lookups(), "Unrelated labels should still be cached");
        Assertions.assertEquals(0L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
    }

    @Test
    void givenCachedLabel_whenBulkRelabelAborts_thenCommittedLabelIsSeen() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        Quad other = SSE.parseQuad("(:g :s2 :p :o)");
        commitBulkWrite(List.of(quad, other), LABEL);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        Assertions.assertEquals(LABEL, this.store.labelForQuad(other));

        // The quad is cached, so the relabel refreshes its cache entry before the commit...
        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(quad), REPLACEMENT);
        this.transactional.abort();
        this.transactional.end();

        // ...and the abort must undo that
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        Assertions.assertEquals(LABEL, readOnOtherThread(quad));
        int lookups = this.store.lookups();
        Assertions.assertEquals(LABEL, this.store.labelForQuad(other));
        Assertions.assertEquals(lookups, this.store.lookups(), "Unrelated labels should still be cached");
        Assertions.assertEquals(0L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
    }

    @Test
    void givenReadInsideWriteTransaction_whenTransactionAborts_thenUncommittedLabelIsNotCached() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(quad), LABEL);
        // A read inside the transaction may see, and cache, the label that isn't committed yet
        this.store.labelForQuad(quad);
        this.transactional.abort();
        this.transactional.end();

        Assertions.assertNull(this.store.labelForQuad(quad));
        Assertions.assertNull(readOnOtherThread(quad));
    }

    @Test
    void givenSingleAdd_whenTransactionAborts_thenLabelIsNotCached() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");

        this.transactional.begin(TxnType.WRITE);
        this.store.add(quad, LABEL);
        this.transactional.abort();
        this.transactional.end();

        Assertions.assertNull(this.store.labelForQuad(quad));
    }

    @Test
    void givenWriteTransactionEndsWithoutCommit_whenEnded_thenUncommittedLabelIsNotCached() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        commitBulkWrite(List.of(quad), LABEL);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(quad), REPLACEMENT);
        this.transactional.end();

        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
    }

    @Test
    void givenReaderCachesLabelBeforeCommit_whenRemoveCommits_thenLabelIsGone() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        commitBulkWrite(List.of(quad), LABEL);

        this.transactional.begin(TxnType.WRITE);
        this.store.remove(quad);
        readOnOtherThread(quad);
        this.transactional.commit();

        Assertions.assertNull(this.store.labelForQuad(quad));
        Assertions.assertNull(readOnOtherThread(quad));
    }

    @Test
    void givenReadTransaction_whenEnded_thenCacheIsKept() throws Exception {
        Quad quad = SSE.parseQuad("(:g :s :p :o)");
        commitBulkWrite(List.of(quad), LABEL);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        int lookups = this.store.lookups();

        this.transactional.begin(TxnType.READ);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        this.transactional.end();

        Assertions.assertEquals(LABEL, this.store.labelForQuad(quad));
        Assertions.assertEquals(lookups, this.store.lookups());
    }

    @Test
    void givenTransactionWritesMoreThanTrackingLimit_whenCommitted_thenWholeCacheIsInvalidated() throws Exception {
        Quad cached = SSE.parseQuad("(:g :cached :p :o)");
        commitBulkWrite(List.of(cached), LABEL);
        Assertions.assertEquals(LABEL, this.store.labelForQuad(cached));
        List<Quad> many = new ArrayList<>();
        for (int i = 0; i <= DictionaryLabelStoreRocksDB.MAX_TRACKED_QUADS_PER_TRANSACTION; i++) {
            many.add(Quad.create(NodeFactory.createURI("http://example/g"), NodeFactory.createURI("http://example/s" + i),
                                 NodeFactory.createURI("http://example/p"), NodeFactory.createURI("http://example/o")));
        }

        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(many, REPLACEMENT);
        // Caches "no label" for one of the written quads before the commit
        Assertions.assertNull(readOnOtherThread(many.get(many.size() - 1)));
        this.transactional.commit();

        Assertions.assertEquals(1L, metric(DictionaryLabelStoreRocksDB.METRIC_LABEL_CACHE_FULL_INVALIDATIONS));
        Assertions.assertEquals(REPLACEMENT, this.store.labelForQuad(many.get(many.size() - 1)));
        int lookups = this.store.lookups();
        Assertions.assertEquals(LABEL, this.store.labelForQuad(cached));
        Assertions.assertEquals(lookups + 1, this.store.lookups(), "The whole cache should have been invalidated");
    }
}
