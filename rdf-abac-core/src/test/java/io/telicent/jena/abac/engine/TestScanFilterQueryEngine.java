package io.telicent.jena.abac.engine;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.attributes.AttributeValue;
import io.telicent.jena.abac.attributes.ValueTerm;
import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.jena.abac.labels.LabelsStore;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.query.ARQ;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.sparql.ARQConstants;
import org.apache.jena.sparql.algebra.optimize.Optimize;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFilteredView;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.engine.QueryEngineRegistry;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sparql.exec.QueryExec;
import org.apache.jena.sparql.exec.QueryExecBuilder;
import org.apache.jena.sparql.expr.ExprList;
import org.apache.jena.sparql.expr.NodeValue;
import org.apache.jena.sparql.expr.aggregate.Accumulator;
import org.apache.jena.sparql.expr.aggregate.AggregateRegistry;
import org.apache.jena.sparql.function.Function;
import org.apache.jena.sparql.function.FunctionEnv;
import org.apache.jena.sparql.function.FunctionRegistry;
import org.apache.jena.sparql.exec.RowSet;
import org.apache.jena.sparql.util.Context;
import org.apache.jena.system.Txn;
import org.apache.jena.tdb2.DatabaseMgr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ScanFilterQueryEngine} must give exactly the answers the view-based engines give, for every user, with union
 * default graph routing on and off, with an extra lifecycle-style filter layer, and it must not take over queries or
 * datasets it can't handle safely.
 */
@SuppressWarnings("java:S100")
class TestScanFilterQueryEngine {

    private static final String NS = "http://example.org/";
    private static final int GRAPHS = 6, SUBJECTS = 12;

    /** Graph labels: g0, g1 employee; g2 contractor; g3 either; g4 unlabelled (dataset default); g5 nobody */
    private static final String[] GRAPH_LABELS = { "employee", "employee", "contractor", "employee || contractor", null,
            "secret" };

    private static final List<String> USERS = List.of("employee", "contractor", "both", "nobody");

    private static final List<String> SAFE_QUERIES = List.of(
            "SELECT * { ?s ?p ?o }",
            "SELECT * { GRAPH ?g { ?s ?p ?o } }",
            "SELECT ?g { GRAPH ?g { } }",
            "SELECT * { GRAPH ?g { <" + NS + "s3> ?p ?o } }",
            "SELECT * { GRAPH <" + NS + "g2> { ?s ?p ?o } }",
            "SELECT * { GRAPH ?g { <" + NS + "s4> ?p ?o OPTIONAL { ?o ?p2 ?o2 } } }",
            "SELECT * { <" + NS + "s4> ?p ?o OPTIONAL { ?o ?p2 ?o2 } }",
            "ASK { GRAPH ?g { ?s <" + NS + "name> \"name-5-g5\" } }",
            "ASK { GRAPH <" + NS + "g5> { } }",
            "SELECT ?s { GRAPH ?g { ?s <" + NS + "name> ?n FILTER EXISTS { ?s <" + NS + "link> ?x } } }",
            "SELECT ?s { GRAPH ?g { ?s <" + NS + "name> ?n FILTER NOT EXISTS { ?s <" + NS + "secretLink> ?x } } }",
            "SELECT ?g (COUNT(*) AS ?n) { GRAPH ?g { ?s ?p ?o } } GROUP BY ?g",
            "SELECT (COUNT(*) AS ?n) { ?s ?p ?o }",
            "SELECT * { { GRAPH <" + NS + "g0> { ?s ?p ?o } } UNION { GRAPH <" + NS + "g2> { ?s ?p ?o } } }",
            "SELECT * { GRAPH ?g { ?s ?p ?o } MINUS { GRAPH ?g { ?s <" + NS + "link> ?x } } }",
            "SELECT ?s ?n { GRAPH ?g { ?s <" + NS + "name> ?n FILTER(STRSTARTS(?n, \"name-1\")) } } ORDER BY ?n LIMIT 5",
            "CONSTRUCT { ?s ?p ?o } WHERE { GRAPH ?g { ?s ?p ?o } }",
            "SELECT * { GRAPH ?g { ?s <" + NS + "link>/<" + NS + "name> ?n } }",
            "SELECT * { GRAPH ?g { ?s ^<" + NS + "link> ?x } }");

    /** Queries the engine must refuse (they'd read data outside TDB2's filtered scans) */
    private static final List<String> UNSAFE_QUERIES = List.of(
            "SELECT * { GRAPH ?g { ?s <" + NS + "link>+ ?o } }",
            "SELECT * { ?s <" + NS + "link>* ?o }",
            "SELECT * { GRAPH ?g { ?s (<" + NS + "link>|<" + NS + "name>) ?o } }",
            "PREFIX list: <http://jena.apache.org/ARQ/list#> SELECT * { ?s list:member ?o }",
            "SELECT * { SERVICE <http://example.org/sparql> { ?s ?p ?o } }",
            "SELECT * { ?s ?p ?o FILTER(<http://example.org/fn>(?o)) }",
            "SELECT * FROM <" + NS + "g0> { ?s ?p ?o }",
            // The walker doesn't look inside aggregate arguments: the path is only found if they're walked explicitly
            "SELECT (SUM(IF(EXISTS { GRAPH <" + NS + "g5> { <" + NS + "s0> <" + NS + "link>+ ?o } }, 1, 0)) AS ?n) {}",
            "SELECT (COUNT(?x) AS ?n) { VALUES ?x { 1 } } HAVING (SUM(IF(EXISTS { ?s <" + NS + "link>* ?o }, 1, 0)) > 0)",
            // CALL invokes an extension function dynamically, by IRI
            "SELECT * { ?s ?p ?o FILTER(CALL(<http://example.org/fn>, ?o)) }",
            "SELECT * { BIND(CALL(STR(?s)) AS ?x) }");

    private static DatasetGraphABAC dsgAuthz;
    private static AttributesStoreLocal attributes;

    @BeforeEach
    void setup() {
        org.apache.jena.sys.JenaSystem.init();
        // Other tests unregister the union engine; the baseline needs it, and the scan engine in front of it
        UnionGraphQueryEngine.register();
        ScanFilterQueryEngine.register();
        if (dsgAuthz == null) {
            build();
        }
    }

    @AfterEach
    void teardown() {
        ScanFilterQueryEngine.enabledCheck = ScanFilterQueryEngine::configuredEnabled;
        UnionGraphQueryEngine.routingCheck =
                () -> Boolean.parseBoolean(System.getenv(UnionGraphQueryEngine.ENV_ROUTE_TO_NAMED_GRAPHS));
    }

    private static Node uri(String local) {
        return NodeFactory.createURI(NS + local);
    }

    private static void build() {
        DatasetGraph base = DatabaseMgr.createDatasetGraph();
        LabelsStore labels = Labels.createLabelsStoreMem();
        List<Quad> quads = new ArrayList<>();
        for (int g = 0; g < GRAPHS; g++) {
            Node graph = uri("g" + g);
            for (int s = 0; s < SUBJECTS; s++) {
                Node subject = uri("s" + s);
                quads.add(Quad.create(graph, subject, uri("name"), NodeFactory.createLiteralString("name-" + s + "-g" + g)));
                quads.add(Quad.create(graph, subject, uri("link"), uri("s" + ((s + 1) % SUBJECTS))));
                if (s % 4 == 0) {
                    quads.add(Quad.create(graph, subject, uri("secretLink"), uri("s" + ((s + 5) % SUBJECTS))));
                }
            }
        }
        for (int s = 0; s < SUBJECTS; s += 3) {
            quads.add(Quad.create(Quad.defaultGraphIRI, uri("s" + s), uri("name"),
                                  NodeFactory.createLiteralString("default-" + s)));
        }
        Txn.executeWrite(base, () -> quads.forEach(base::add));
        for (Quad q : quads) {
            String label;
            if (q.isDefaultGraph()) {
                label = "employee";
            } else {
                int g = Integer.parseInt(q.getGraph().getURI().substring((NS + "g").length()));
                label = GRAPH_LABELS[g];
                // Per-triple variation inside a graph: secret links need clearance
                if (q.getPredicate().equals(uri("secretLink"))) {
                    label = "secret";
                }
            }
            if (label != null) {
                labels.add(q, Label.fromText(label));
            }
        }
        attributes = new AttributesStoreLocal();
        attributes.put("employee", AttributeValueSet.of(AttributeValue.of("employee", ValueTerm.TRUE)));
        attributes.put("contractor", AttributeValueSet.of(AttributeValue.of("contractor", ValueTerm.TRUE)));
        attributes.put("both", AttributeValueSet.of("employee", "contractor"));
        attributes.put("nobody", AttributeValueSet.of(AttributeValue.of("visitor", ValueTerm.TRUE)));
        // Dataset default label for unlabelled quads (g4)
        dsgAuthz = ABAC.authzDataset(base, null, labels, Label.fromText("employee"), attributes);
    }

    private static DatasetGraph requestDataset(String user) {
        return ABAC.requestDataset(dsgAuthz, attributes.attributes(user), attributes);
    }

    /** As the lifecycle provider does: a second view hiding withdrawn graphs (g1) in its quad filter */
    private static DatasetGraph withLifecycleLayer(DatasetGraph view) {
        Set<Node> active = new HashSet<>();
        for (int g = 0; g < GRAPHS; g++) {
            if (g != 1) {
                active.add(uri("g" + g));
            }
        }
        Predicate<Quad> lifecycle = q -> q.isDefaultGraph() || active.contains(q.getGraph());
        return new ScanFilterableView(view, lifecycle, active);
    }

    /** Runs a query and returns a canonical, order-independent form of its answer, and which engine ran it */
    private static String run(DatasetGraph dsg, String queryString) {
        return run(dsg, queryString, null);
    }

    /** As {@link #run(DatasetGraph, String)}, with extra execution context settings (may be null) */
    private static String run(DatasetGraph dsg, String queryString, Context cxt) {
        Query query = QueryFactory.create(queryString);
        return Txn.calculateRead(dsg, () -> {
            QueryExecBuilder builder = QueryExec.dataset(dsg).query(query);
            if (cxt != null) {
                builder.context(cxt);
            }
            try (QueryExec exec = builder.build()) {
                if (query.isAskType()) {
                    return "ASK " + exec.ask();
                }
                if (query.isConstructType()) {
                    List<String> triples = new ArrayList<>();
                    exec.construct().find().forEachRemaining((Triple t) -> triples.add(t.toString()));
                    Collections.sort(triples);
                    return triples.toString();
                }
                RowSet rows = exec.select();
                List<String> out = new ArrayList<>();
                List<String> lines = new ArrayList<>();
                while (rows.hasNext()) {
                    Binding b = rows.next();
                    List<String> cells = new ArrayList<>();
                    b.vars().forEachRemaining(v -> cells.add(v + "=" + b.get(v)));
                    Collections.sort(cells);
                    lines.add(String.join(" ", cells));
                }
                if (query.hasOrderBy()) {
                    out.addAll(lines);
                } else {
                    Collections.sort(lines);
                    out.addAll(lines);
                }
                return out.size() + " rows " + out;
            }
        });
    }

    private static boolean scanEngineChosen(DatasetGraph dsg, String queryString) {
        return scanEngineChosen(dsg, queryString, Context.emptyContext());
    }

    private static boolean scanEngineChosen(DatasetGraph dsg, String queryString, Context cxt) {
        return QueryEngineRegistry.findFactory(QueryFactory.create(queryString), dsg, cxt) ==
               ScanFilterQueryEngine.getFactory();
    }

    static Stream<Arguments> cases() {
        List<Arguments> args = new ArrayList<>();
        for (boolean route : new boolean[] { true, false }) {
            for (boolean lifecycle : new boolean[] { false, true }) {
                for (String user : USERS) {
                    for (String q : SAFE_QUERIES) {
                        args.add(Arguments.of(route, lifecycle, user, q));
                    }
                }
            }
        }
        return args.stream();
    }

    @ParameterizedTest(name = "route={0} lifecycle={1} user={2} {3}")
    @MethodSource("cases")
    void givenSafeQuery_whenRunInTheScan_thenSameAnswerAsTheView(boolean route, boolean lifecycle, String user,
                                                                 String query) {
        UnionGraphQueryEngine.routingCheck = () -> route;
        DatasetGraph view = requestDataset(user);
        DatasetGraph dsg = lifecycle ? withLifecycleLayer(view) : view;

        ScanFilterQueryEngine.enabledCheck = () -> false;
        String expected = run(dsg, query);
        if (!route && query.contains("{ }")) {
            // Without union routing, today's view reveals the names of graphs the user can't see through an empty
            // GRAPH pattern; the scan engine applies the routing-mode rule (visible only if some quad is visible)
            UnionGraphQueryEngine.routingCheck = () -> true;
            expected = run(dsg, query);
            UnionGraphQueryEngine.routingCheck = () -> false;
        }

        ScanFilterQueryEngine.enabledCheck = () -> true;
        assertTrue(scanEngineChosen(dsg, query), "Scan engine should handle: " + query);
        String actual = run(dsg, query);

        assertEquals(expected, actual);
    }

    @Test
    void givenUnsafeQueries_whenEnabled_thenScanEngineDeclinesAndAnswersAreUnchanged() {
        UnionGraphQueryEngine.routingCheck = () -> true;
        for (String user : USERS) {
            DatasetGraph dsg = requestDataset(user);
            for (String q : UNSAFE_QUERIES) {
                ScanFilterQueryEngine.enabledCheck = () -> true;
                assertFalse(scanEngineChosen(dsg, q), "Scan engine must decline: " + q);
                if (q.contains("SERVICE") || q.contains("example.org/fn") || q.contains("CALL(")) {
                    continue; // not executable offline; declining is what matters
                }
                String withScan = run(dsg, q);
                ScanFilterQueryEngine.enabledCheck = () -> false;
                assertEquals(run(dsg, q), withScan, q);
            }
        }
    }

    @Test
    void givenTheFilterHidesData_whenRunInTheScan_thenHiddenDataStaysHidden() {
        UnionGraphQueryEngine.routingCheck = () -> true;
        ScanFilterQueryEngine.enabledCheck = () -> true;
        // Nobody may see g5, or any secretLink
        for (String user : USERS) {
            DatasetGraph dsg = requestDataset(user);
            assertEquals("ASK false", run(dsg, "ASK { GRAPH <" + NS + "g5> { ?s ?p ?o } }"), user);
            assertEquals("ASK false", run(dsg, "ASK { GRAPH ?g { ?s <" + NS + "secretLink> ?o } }"), user);
            assertEquals("0 rows []", run(dsg, "SELECT ?g { GRAPH ?g { } FILTER(?g = <" + NS + "g5>) }"), user);
        }
        // The contractor sees g2 and g3 only, and not the default graph's employee-only data
        assertEquals("2 rows [?g=" + NS + "g2, ?g=" + NS + "g3]",
                     run(requestDataset("contractor"), "SELECT ?g { GRAPH ?g { } }"));
    }

    /** Path over data nobody may see (g5), inside an aggregate: the scan engine must not answer this */
    private static final String AGGREGATE_OVER_HIDDEN_PATH =
            "SELECT (SUM(IF(EXISTS { GRAPH <" + NS + "g5> { <" + NS + "s0> <" + NS + "link>+ ?o } }, 1, 0)) AS ?visible) WHERE {}";

    @Test
    void givenPathInsideAggregate_whenEnabled_thenHiddenDataStaysHidden() {
        UnionGraphQueryEngine.routingCheck = () -> true;
        for (String user : USERS) {
            DatasetGraph dsg = requestDataset(user);
            ScanFilterQueryEngine.enabledCheck = () -> false;
            String expected = run(dsg, AGGREGATE_OVER_HIDDEN_PATH);
            assertTrue(expected.contains("?visible=\"0\""), "View should hide g5 from " + user + ": " + expected);

            ScanFilterQueryEngine.enabledCheck = () -> true;
            assertEquals(expected, run(dsg, AGGREGATE_OVER_HIDDEN_PATH), "Hidden data leaked to " + user);
            assertFalse(scanEngineChosen(dsg, AGGREGATE_OVER_HIDDEN_PATH), "Scan engine must decline for " + user);
        }
    }

    private static final String PROBE_FUNCTION = "urn:test:probeHiddenGraph";
    private static final String PROBE_AGGREGATE = "urn:test:probeHiddenGraphAgg";

    /** Whether the dataset handed to extension code contains anything from g5, which nobody may see */
    private static boolean seesHiddenGraph(FunctionEnv env) {
        return env.getDataset().contains(uri("g5"), Node.ANY, Node.ANY, Node.ANY);
    }

    /** An extension function that reads the dataset it is given, as any extension function may */
    public static class HiddenGraphProbe implements Function {
        @Override
        public void build(String uri, ExprList args, Context context) {
            // This test probe needs no argument validation or initialization; exec only inspects the dataset.
        }

        @Override
        public NodeValue exec(Binding binding, ExprList args, String uri, FunctionEnv env) {
            return NodeValue.makeBoolean(seesHiddenGraph(env));
        }
    }

    @Test
    void givenCallToExtensionFunction_whenEnabled_thenFunctionDoesNotSeeHiddenData() {
        FunctionRegistry.get().put(PROBE_FUNCTION, HiddenGraphProbe.class);
        try {
            UnionGraphQueryEngine.routingCheck = () -> true;
            String query = "ASK { FILTER(CALL(<" + PROBE_FUNCTION + ">)) }";
            for (String user : USERS) {
                DatasetGraph dsg = requestDataset(user);
                ScanFilterQueryEngine.enabledCheck = () -> false;
                assertEquals("ASK false", run(dsg, query), "View should hide g5 from " + user);

                ScanFilterQueryEngine.enabledCheck = () -> true;
                assertEquals("ASK false", run(dsg, query), "Hidden data leaked to " + user);
                assertFalse(scanEngineChosen(dsg, query), "Scan engine must decline CALL for " + user);
            }
        } finally {
            FunctionRegistry.get().remove(PROBE_FUNCTION);
        }
    }

    @Test
    void givenCustomAggregate_whenEnabled_thenAggregateDoesNotSeeHiddenData() {
        // A custom aggregate's accumulator also gets the FunctionEnv, and so the dataset
        AggregateRegistry.register(PROBE_AGGREGATE, (agg, distinct) -> new Accumulator() {
            private boolean seen;

            @Override
            public void accumulate(Binding binding, FunctionEnv env) {
                seen |= seesHiddenGraph(env);
            }

            @Override
            public NodeValue getValue() {
                return NodeValue.makeBoolean(seen);
            }
        });
        try {
            UnionGraphQueryEngine.routingCheck = () -> true;
            String query = "SELECT (<" + PROBE_AGGREGATE + ">(?x) AS ?leak) { VALUES ?x { 1 } }";
            for (String user : USERS) {
                DatasetGraph dsg = requestDataset(user);
                ScanFilterQueryEngine.enabledCheck = () -> false;
                String expected = run(dsg, query);
                assertTrue(expected.contains("?leak=\"false\""), "View should hide g5 from " + user + ": " + expected);

                ScanFilterQueryEngine.enabledCheck = () -> true;
                assertEquals(expected, run(dsg, query), "Hidden data leaked to " + user);
                assertFalse(scanEngineChosen(dsg, query), "Scan engine must decline custom aggregates for " + user);
            }
        } finally {
            AggregateRegistry.unregister(PROBE_AGGREGATE);
        }
    }

    /** Simple paths are only safe once the standard optimiser has flattened them into plain patterns */
    private static final List<String> SIMPLE_PATH_QUERIES = List.of(
            "SELECT * { GRAPH ?g { ?s <" + NS + "link>/<" + NS + "name> ?n } }",
            "SELECT * { GRAPH ?g { ?s ^<" + NS + "link> ?x } }");

    /** Execution settings under which the engine's optimiser leaves simple paths as OpPath */
    static Stream<Arguments> pathPreservingContexts() {
        Context optimizationOff = new Context();
        optimizationOff.set(ARQ.optimization, false);
        Context noOptimizer = new Context();
        noOptimizer.set(ARQConstants.sysOptimizerFactory, Optimize.noOptimizationFactory);
        return SIMPLE_PATH_QUERIES.stream().flatMap(q -> Stream.of(
                Arguments.of("ARQ.optimization=false", optimizationOff, q),
                Arguments.of("sysOptimizerFactory=none", noOptimizer, q)));
    }

    @ParameterizedTest(name = "{0} {2}")
    @MethodSource("pathPreservingContexts")
    void givenExecutionContextKeepsPaths_whenEnabled_thenScanEngineDeclinesAndViewAnswers(String setting, Context cxt,
                                                                                           String query) {
        UnionGraphQueryEngine.routingCheck = () -> true;
        for (String user : USERS) {
            DatasetGraph dsg = requestDataset(user);
            ScanFilterQueryEngine.enabledCheck = () -> false;
            String expected = run(dsg, query, cxt);

            ScanFilterQueryEngine.enabledCheck = () -> true;
            // Must fall back to the view, not fail
            assertEquals(expected, run(dsg, query, cxt), user);
            assertFalse(scanEngineChosen(dsg, query, cxt), "Scan engine must decline with " + setting + ": " + query);
            // With default settings the same query is still run in the scan
            assertTrue(scanEngineChosen(dsg, query), "Scan engine should handle by default: " + query);
        }
    }

    @Test
    void givenDisabled_whenQuerying_thenScanEngineDeclines() {
        ScanFilterQueryEngine.enabledCheck = () -> false;
        assertFalse(scanEngineChosen(requestDataset("employee"), "SELECT * { ?s ?p ?o }"));
    }

    @Test
    void givenOtherFilteredViewInTheStack_whenQuerying_thenScanEngineDeclines() {
        ScanFilterQueryEngine.enabledCheck = () -> true;
        DatasetGraph view = requestDataset("employee");
        DatasetGraph wrapped = new DatasetGraphFilteredView(view, q -> true, List.of());
        assertFalse(scanEngineChosen(wrapped, "SELECT * { ?s ?p ?o }"));
        DatasetGraph overUnknown = new ScanFilterableView(new DatasetGraphFilteredView(dsgAuthz.getData(), q -> true,
                                                                                       List.of()), null, List.of());
        assertFalse(scanEngineChosen(overUnknown, "SELECT * { ?s ?p ?o }"));
    }

    @Test
    void givenNonTdb2Data_whenQuerying_thenScanEngineDeclines() {
        ScanFilterQueryEngine.enabledCheck = () -> true;
        DatasetGraph mem = org.apache.jena.sparql.core.DatasetGraphFactory.createTxnMem();
        assertFalse(scanEngineChosen(new ScanFilterableView(mem, null, List.of()), "SELECT * { ?s ?p ?o }"));
    }

}