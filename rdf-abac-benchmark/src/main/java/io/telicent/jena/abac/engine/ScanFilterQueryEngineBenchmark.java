/*
 *  Copyright (c) Telicent Ltd.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.telicent.jena.abac.engine;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.jena.abac.labels.LabelsStore;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.engine.QueryEngineRegistry;
import org.apache.jena.sparql.exec.QueryExec;
import org.apache.jena.sparql.exec.RowSet;
import org.apache.jena.sparql.util.Context;
import org.apache.jena.sys.JenaSystem;
import org.apache.jena.system.Txn;
import org.apache.jena.tdb2.DatabaseMgr;
import org.openjdk.jmh.annotations.*;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * SPARQL query latency over an ABAC request dataset backed by TDB2, as the number of named graphs (one per
 * distribution) grows, with {@link ScanFilterQueryEngine} off ({@code view}: today's filtered-view evaluation) and on
 * ({@code scan}: ABAC applied inside TDB2's index scans).
 * <p>
 * Each named graph holds the same small amount of data, so total data grows with the graph count while each query's
 * answer stays the same size. One graph in four is labelled so the benchmark user can't see it. Union default graph
 * routing is on, as in SC Graph. Each operation builds a fresh request dataset, as each HTTP request does.
 * </p>
 * <p>
 * Run, for example:
 * <pre>
 *   java -jar rdf-abac-benchmark/target/benchmarks.jar ScanFilterQueryEngineBenchmark -rf json -rff scan.json
 *   python3 rdf-abac-benchmark/scan_benchmark_report.py scan.json
 * </pre>
 * </p>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Benchmark)
@Fork(value = 1, jvmArgsAppend = { "-Xms4g", "-Xmx4g" })
@Warmup(iterations = 3, time = 2, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
public class ScanFilterQueryEngineBenchmark {

    private static final String NS = "http://telicent.io/bench/";
    private static final String USER = "analyst";

    /** Named graphs (distributions) in the dataset */
    @Param({ "20", "200", "2000", "10000" })
    public int graphs;

    /** {@code view}: scan engine off; {@code scan}: scan engine on */
    @Param({ "view", "scan" })
    public String engine;

    /** Entities in each named graph; each has 4 quads */
    @Param({ "20" })
    public int entitiesPerGraph;

    private DatasetGraphABAC dsgAuthz;
    private AttributesStoreLocal attributes;
    private AttributeValueSet userAttributes;

    private Query lookup;
    private Query twoHop;
    private Query unionLookup;

    @Setup(Level.Trial)
    public void setup() {
        JenaSystem.init();
        UnionGraphQueryEngine.register();
        ScanFilterQueryEngine.register();
        UnionGraphQueryEngine.routingCheck = () -> true;

        DatasetGraph base = DatabaseMgr.createDatasetGraph();
        LabelsStore labels = Labels.createLabelsStoreMem();
        Label visible = Label.fromText("analyst");
        Label hidden = Label.fromText("secret");
        Txn.executeWrite(base, () -> {
            for (int g = 0; g < graphs; g++) {
                Node graph = NodeFactory.createURI(NS + "dist/" + g);
                Label label = g % 4 == 3 ? hidden : visible;
                for (int i = 0; i < entitiesPerGraph; i++) {
                    Node e = entity(g, i);
                    add(base, labels, label, Quad.create(graph, e, uri("type"), uri("Person")));
                    add(base, labels, label, Quad.create(graph, e, uri("name"),
                                                         NodeFactory.createLiteralString("name-" + g + "-" + i)));
                    add(base, labels, label, Quad.create(graph, e, uri("knows"), entity(g, (i + 1) % entitiesPerGraph)));
                    add(base, labels, label, Quad.create(graph, e, uri("age"),
                                                         NodeFactory.createLiteralString(Integer.toString(20 + i))));
                }
            }
        });
        attributes = new AttributesStoreLocal();
        userAttributes = AttributeValueSet.of("analyst");
        attributes.put(USER, userAttributes);
        dsgAuthz = ABAC.authzDataset(base, null, labels, Label.fromText("analyst"), attributes);

        lookup = QueryFactory.create("SELECT ?g ?p ?o { GRAPH ?g { ?e ?p ?o } }");
        twoHop = QueryFactory.create("SELECT ?g ?n2 { GRAPH ?g { ?e <" + NS + "knows> ?x . ?x <" + NS + "name> ?n2 } }");
        unionLookup = QueryFactory.create("SELECT ?p ?o { ?e ?p ?o }");

        boolean scan = "scan".equals(engine);
        ScanFilterQueryEngine.enabledCheck = () -> scan;
        checkEngineAndAnswers(scan);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        ScanFilterQueryEngine.enabledCheck = () -> false;
        if (dsgAuthz != null) {
            dsgAuthz.close();
        }
    }

    private static Node uri(String local) {
        return NodeFactory.createURI(NS + local);
    }

    private static Node entity(int g, int i) {
        return uri("entity/" + g + "/" + i);
    }

    private static void add(DatasetGraph base, LabelsStore labels, Label label, Quad quad) {
        base.add(quad);
        labels.add(quad, label);
    }

    /** A random entity; one lookup in four is for an entity in a graph the user can't see */
    private Node randomEntity() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return entity(r.nextInt(graphs), r.nextInt(entitiesPerGraph));
    }

    private DatasetGraph requestDataset() {
        return ABAC.requestDataset(dsgAuthz, userAttributes, attributes);
    }

    private long rows(Query query, Node e) {
        DatasetGraph dsg = requestDataset();
        return Txn.calculateRead(dsg, () -> {
            try (QueryExec exec = QueryExec.dataset(dsg).query(query).substitution("e", e).build()) {
                RowSet rs = exec.select();
                long n = 0;
                while (rs.hasNext()) {
                    rs.next();
                    n++;
                }
                return n;
            }
        });
    }

    /**
     * Fails the trial if the intended engine isn't the one chosen, or if the scan engine's answers differ from the
     * view's for a sample of visible and hidden entities.
     */
    private void checkEngineAndAnswers(boolean scan) {
        for (Query q : new Query[] { lookup, twoHop, unionLookup }) {
            boolean chosen = QueryEngineRegistry.findFactory(q, requestDataset(), Context.emptyContext()) ==
                             ScanFilterQueryEngine.getFactory();
            if (chosen != scan) {
                throw new IllegalStateException("Expected scan engine " + (scan ? "on" : "off") + " for " + q);
            }
            for (int g = 0; g < Math.min(graphs, 8); g++) {
                Node e = entity(g, 0);
                ScanFilterQueryEngine.enabledCheck = () -> false;
                long viewRows = rows(q, e);
                ScanFilterQueryEngine.enabledCheck = () -> true;
                long scanRows = rows(q, e);
                ScanFilterQueryEngine.enabledCheck = () -> scan;
                long expected = g % 4 == 3 ? 0 : (q == twoHop ? 1 : 4);
                if (viewRows != expected || scanRows != expected) {
                    throw new IllegalStateException(
                            "Answers differ for " + e + ": view=" + viewRows + " scan=" + scanRows + " expected=" +
                            expected + " in " + q);
                }
            }
        }
    }

    /** Look up an entity in whichever named graph holds it: {@code GRAPH ?g { <e> ?p ?o }} */
    @Benchmark
    public long lookup() {
        return rows(lookup, randomEntity());
    }

    /** Follow a link and read the neighbour's name, within a named graph */
    @Benchmark
    public long twoHop() {
        return rows(twoHop, randomEntity());
    }

    /** Look up an entity in the union default graph, {@code <e> ?p ?o }, as SC Graph clients usually query */
    @Benchmark
    public long unionLookup() {
        return rows(unionLookup, randomEntity());
    }

    /** Mixed load from 16 concurrent clients, sampled for latency percentiles (p50, p95, p99) */
    @Benchmark
    @Threads(16)
    @BenchmarkMode(Mode.SampleTime)
    public long mixedConcurrent16() {
        return switch (ThreadLocalRandom.current().nextInt(3)) {
            case 0 -> rows(lookup, randomEntity());
            case 1 -> rows(twoHop, randomEntity());
            default -> rows(unionLookup, randomEntity());
        };
    }
}
