package io.telicent.jena.abac.labels;

import io.telicent.jena.abac.AE;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.attributes.AttributeExpr;
import io.telicent.jena.abac.attributes.AttributeValue;
import io.telicent.jena.abac.attributes.ValueTerm;
import io.telicent.jena.abac.labels.store.rocksdb.modern.DictionaryLabelStoreRocksDB;
import org.apache.jena.sparql.core.Quad;
import org.rocksdb.RocksDBException;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static io.telicent.jena.abac.labels.hashing.HasherUtil.createXX128Hasher;

/**
 * End-to-end benchmark of the auth decision path: Triple -> labelsForTriples(triple) -> AttributeExpr eval -> decision
 * This gives you a single "ms per N decisions" metric that covers: - RocksDB label lookup - label parsing /
 * AttributeExpr - evaluation against attribute maps
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Benchmark)
@SuppressWarnings("deprecation")
public class AuthDecisionBenchmark {

    @Param({ "100000" })
    public int tripleCount;

    @Param({ "1000000" })
    public int decisionsPerInvocation;

    private DictionaryLabelStoreRocksDB labelStore;
    private File dbDir;

    private Quad[] decisionTriples;
    private Map<String, Object> requestAttributes;

    private AttributeValueSet requestAvs;

    private Random random;

    @Setup(Level.Trial)
    public void setup() throws IOException, RocksDBException {
        random = new Random(123L);

        dbDir = Files.createTempDirectory("auth-jmh").toFile();
        dbDir.deleteOnExit();

        StoreFmt storeFmt = new StoreFmtByHash(createXX128Hasher());
        labelStore = new DictionaryLabelStoreRocksDB(
                dbDir,
                storeFmt
        );

        decisionTriples = new Quad[decisionsPerInvocation];

        for (int i = 0; i < tripleCount; i++) {
            Quad t = generateQuad(i);
            String labelString = generateLabelStrings(i);
            Label label = Label.fromText(labelString);
            labelStore.add(t, label);
        }

        // Decision workload: some hits, some repeated
        for (int i = 0; i < decisionsPerInvocation; i++) {
            decisionTriples[i] = generateRequestQuad(i);
        }

        requestAttributes = new HashMap<>();
        requestAttributes.put("role", "editor");
        requestAttributes.put("region", "UK");
        requestAttributes.put("clearance", 3);
        requestAttributes.put("tag", "news");

        this.requestAvs = toAttributeValueSet(requestAttributes);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        if (labelStore != null) {
            labelStore.close();
        }
        labelStore = null;
    }

    @Benchmark
    public void authz_decision(Blackhole bh) {
        for (int i = 0; i < decisionsPerInvocation; i++) {
            Quad q = decisionTriples[i];

            Label labels = labelStore.labelForQuad(q);

            boolean thisAllowed = labels != null && evaluate(AE.parseExpr(labels.getText()), requestAvs);
            bh.consume(labels);
            bh.consume(thisAllowed);
        }
    }

    private Quad generateQuad(int i) {
        Node g = NodeFactory.createURI("https://example.org/graphs/" + (i % 100));
        Node s = NodeFactory.createURI("https://example.org/resource/" + (i % 10000));
        Node p = NodeFactory.createURI("https://example.org/p/" + (i % 32));
        Node o = NodeFactory.createLiteralString("object-" + i);
        return Quad.create(g, s, p, o);
    }

    private Quad generateRequestQuad(int i) {
        // Mix: 75% exact hits, 25% "close but different object"
        int idx = i % tripleCount;
        Quad base = generateQuad(idx);
        if (i % 4 == 0) {
            // miss on object
            Node missingObject = NodeFactory.createLiteralString("object-miss-" + idx);
            return Quad.create(base.getGraph(), base.getSubject(), base.getPredicate(), missingObject);
        }
        return base;
    }

    private String generateLabelStrings(int i) {
        return switch (i % 4) {
            case 0 -> "role = 'editor'";
            case 1 -> "role = 'admin'";
            case 2 -> "region = 'UK'";
            case 3 -> "tag = 'news'";
            // Java compiler is dumb and doesn't know that we have covered all possible cases
            default -> throw new IllegalStateException("Unexpected value: " + i % 4);
        };
    }

    private boolean evaluate(AttributeExpr expr, AttributeValueSet avs) {
        ValueTerm result = AE.eval(expr, avs, null);
        return result.isBoolean() && result.getBoolean();
    }

    private static AttributeValueSet toAttributeValueSet(Map<String, Object> attrs) {
        List<AttributeValue> values = new ArrayList<>(attrs.size());
        attrs.forEach((name, v) -> {
            ValueTerm term;
            if (v instanceof Boolean b) {
                term = ValueTerm.value(b);
            } else {
                term = ValueTerm.value(String.valueOf(v));
            }
            values.add(AttributeValue.of(name, term));
        });
        return AttributeValueSet.of(values);
    }

    /**
     * For testing and debugging outside for JMH
     */
    public static void main(String[] args) throws IOException, RocksDBException {
        AuthDecisionBenchmark benchmark = new AuthDecisionBenchmark();
        benchmark.tripleCount = 1;
        benchmark.decisionsPerInvocation = 10;
        benchmark.setup();
        Blackhole blackhole = new Blackhole(
                "Today's password is swordfish. I understand instantiating Blackholes directly is dangerous.");
        benchmark.authz_decision(blackhole);
        benchmark.tearDown();
    }
}
