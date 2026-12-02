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

import org.apache.jena.atlas.iterator.Iter;
import org.apache.jena.atlas.lib.tuple.Tuple;
import org.apache.jena.graph.Node;
import org.apache.jena.query.ARQ;
import org.apache.jena.query.Query;
import org.apache.jena.sparql.algebra.Algebra;
import org.apache.jena.sparql.algebra.Op;
import org.apache.jena.sparql.algebra.OpVisitorBase;
import org.apache.jena.sparql.algebra.op.*;
import org.apache.jena.sparql.algebra.optimize.Optimize;
import org.apache.jena.sparql.algebra.walker.Walker;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFilteredView;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.engine.Plan;
import org.apache.jena.sparql.engine.QueryEngineFactory;
import org.apache.jena.sparql.engine.QueryEngineRegistry;
import org.apache.jena.sparql.engine.binding.Binding;
import org.apache.jena.sparql.engine.main.QC;
import org.apache.jena.sparql.expr.E_Call;
import org.apache.jena.sparql.expr.E_Function;
import org.apache.jena.sparql.expr.ExprAggregator;
import org.apache.jena.sparql.expr.ExprFunctionN;
import org.apache.jena.sparql.expr.ExprList;
import org.apache.jena.sparql.expr.ExprVisitorBase;
import org.apache.jena.sparql.expr.aggregate.AggCustom;
import org.apache.jena.sparql.expr.aggregate.Aggregator;
import org.apache.jena.sparql.util.Context;
import org.apache.jena.tdb2.TDB2;
import org.apache.jena.tdb2.solver.OpExecutorTDB2;
import org.apache.jena.tdb2.solver.QC2;
import org.apache.jena.tdb2.solver.QueryEngineTDB;
import org.apache.jena.tdb2.store.DatasetGraphTDB;
import org.apache.jena.tdb2.store.NodeId;
import org.apache.jena.tdb2.store.nodetable.NodeTable;
import org.apache.jena.tdb2.store.nodetupletable.NodeTupleTable;
import org.apache.jena.tdb2.sys.TDBInternal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Runs SPARQL queries over an ABAC-filtered view of a TDB2 database on TDB2 itself, with the view's quad
 * filters applied inside TDB2's index scans ({@code SystemTDB.symTupleFilter}), as Jena's own access control does.
 * <p>
 * Over the view, Jena's general query engine evaluates {@code GRAPH ?g { ... }} by listing every named graph and
 * searching each one, so SPARQL cost grows with the number of named graphs. On TDB2 the same pattern is one index range
 * scan; the filter drops entries the user may not see as the scan reads them. Results are the same.
 * </p>
 * <p>
 * TDB2 applies the filter to basic graph patterns, quad patterns and graph-name listing, but not to everything: property
 * paths, property functions, procedures, extension functions (including {@code CALL}) and custom aggregates read
 * graphs directly, and {@code SERVICE} leaves the dataset. So the engine only accepts a query whose algebra contains none of those, and has no dataset description;
 * anything else falls back to the view-based engines, unchanged. It also accepts only datasets made purely of
 * {@link ScanFilterableView} layers over a TDB2 database, so an unknown wrapper also means a fallback.
 * </p>
 * <p>
 * Enabled by default: disabled by setting either the environment variable {@value #ENV_SCAN_FILTER} or the system
 * property {@value #PROP_SCAN_FILTER} to {@code false}. When {@code ROUTE_TO_NAMED_GRAPHS} is on, TDB2's own union default graph is used, which
 * gives the same answers as {@link UnionGraphQueryEngine}.
 * </p>
 */
public class ScanFilterQueryEngine extends QueryEngineTDB {

    /** Environment variable controlling the engine (defaults to true) */
    public static final String ENV_SCAN_FILTER = "ABAC_SCAN_FILTER";
    /** System property controlling the engine (defaults to true) */
    public static final String PROP_SCAN_FILTER = "abac.scanFilter";

    /** Whether the engine is enabled. Can be overridden in tests. */
    static BooleanSupplier enabledCheck = ScanFilterQueryEngine::configuredEnabled;

    static boolean configuredEnabled() {
        String env = System.getenv(ENV_SCAN_FILTER);
        return (env == null || Boolean.parseBoolean(env))
               && Boolean.parseBoolean(System.getProperty(PROP_SCAN_FILTER, "true"));
    }

    private static final Logger LOG = LoggerFactory.getLogger(ScanFilterQueryEngine.class);
    private static final AtomicBoolean logUsageOnce = new AtomicBoolean();

    ScanFilterQueryEngine(Query query, DatasetGraphTDB dataset, Binding input, Context context) {
        super(query, dataset, input, context);
    }

    /**
     * Fails closed if the algebra actually executed contains anything that would read data outside TDB2's filtered
     * scans. The factory checks the same algebra, under the same context, before choosing this engine, so this should
     * not happen; it guards against the two ever disagreeing.
     */
    @Override
    protected Op modifyOp(Op op) {
        Op modified = super.modifyOp(op);
        if (!isScanSafe(modified)) {
            throw new IllegalStateException("ScanFilterQueryEngine: query algebra not safe for scan filtering: " + modified);
        }
        return modified;
    }

    // ---- Deciding whether a query can run in the scan

    /** The TDB2 storage and the combined quad filter behind a stack of {@link ScanFilterableView}s. */
    record Target(DatasetGraphTDB storage, Predicate<Quad> filter) {
    }

    /**
     * Unwraps {@link ScanFilterableView} layers down to a TDB2 database, combining their quad filters.
     *
     * @return the target, or {@code null} if the dataset isn't purely {@link ScanFilterableView}s over TDB2
     */
    static Target resolve(DatasetGraph dsg) {
        List<Predicate<Quad>> filters = new ArrayList<>();
        boolean sawView = false;
        DatasetGraph current = dsg;
        while (current instanceof ScanFilterableView view) {
            sawView = true;
            if (view.getQuadFilter() != null) {
                filters.add(view.getQuadFilter());
            }
            current = view.getWrapped();
        }
        // Not an ABAC request dataset, or another kind of filtered view somewhere in the stack: don't take over
        if (!sawView || current instanceof DatasetGraphFilteredView || !TDBInternal.isTDB2(current)) {
            return null;
        }
        Predicate<Quad> combined = quad -> {
            for (Predicate<Quad> f : filters) {
                if (!f.test(quad)) {
                    return false;
                }
            }
            return true;
        };
        return new Target(TDBInternal.requireStorage(current), combined);
    }

    /**
     * Whether every part of the query is evaluated through TDB2's filtered scans, when run with the given execution
     * context.
     */
    static boolean isScanSafe(Query query, Context context) {
        if (query == null || query.hasDatasetDescription()) {
            return false;
        }
        // Check the algebra the engine will actually execute: property functions only appear as such (OpPropFunc)
        // after optimisation, and simple paths (^p, p1/p2) are only flattened into plain patterns by the standard
        // optimiser, which the execution context can turn off or replace
        return isScanSafe(executedAlgebra(query, context));
    }

    /**
     * The algebra the engine executes for a query: optimised as {@code QueryEngineMain.modifyOp} does, under the
     * execution context. (The engine then substitutes any initial binding and converts to quad form, neither of which
     * introduces anything unsafe; {@link #modifyOp} still checks the final algebra.)
     */
    static Op executedAlgebra(Query query, Context context) {
        Op op = Algebra.compile(query);
        if (context.isFalse(ARQ.optimization)) {
            return Optimize.minimalOptimizationFactory.create(context).rewrite(op);
        }
        return Algebra.optimize(op, context);
    }

    static boolean isScanSafe(Op op) {
        boolean[] unsafe = { false };
        ExprVisitorBase exprCheck = new ExprVisitorBase() {
            // Extension functions may read data directly, whether named (E_Function) or chosen at run time by IRI
            // (E_Call); either way they get the raw dataset through FunctionEnv. Built-in functions don't read data,
            // and EXISTS is walked as algebra.
            @Override public void visit(ExprFunctionN func) {
                if (func instanceof E_Function || func instanceof E_Call) {
                    unsafe[0] = true;
                }
            }
        };
        OpVisitorBase opCheck = new OpVisitorBase() {
            @Override public void visit(OpPath opPath) { unsafe[0] = true; }
            @Override public void visit(OpPropFunc opPropFunc) { unsafe[0] = true; }
            @Override public void visit(OpProcedure opProc) { unsafe[0] = true; }
            @Override public void visit(OpService opService) { unsafe[0] = true; }

            // The walker does not descend into aggregates (OpVisitorByTypeAndExpr.visitAggregators is a no-op), so
            // their arguments, including any EXISTS algebra in them, are walked here with the same checks.
            @Override public void visit(OpGroup opGroup) {
                for (ExprAggregator agg : opGroup.getAggregators()) {
                    Aggregator aggregator = agg.getAggregator();
                    // A custom aggregate's accumulator gets the raw dataset through FunctionEnv
                    if (aggregator instanceof AggCustom) {
                        unsafe[0] = true;
                        return;
                    }
                    ExprList args = aggregator.getExprList();
                    if (args != null) {
                        Walker.walk(args, this, exprCheck);
                    }
                }
            }
        };
        Walker.walk(op, opCheck, exprCheck);
        return !unsafe[0];
    }

    /**
     * TDB2 tuple filter applying a quad filter: 3-tuples are default-graph triples (S, P, O), 4-tuples quads
     * (G, S, P, O).
     * <p>
     * TDB2's fast graph-name listing ({@code GRAPH ?g { }}) asks about a whole graph with a placeholder tuple
     * (G, any, any, any). Per-quad ABAC can't decide on that, so it is answered by the rule the view-based engines use:
     * a graph is visible if the user can see at least one quad in it. That is worked out once per graph per query.
     * </p>
     */
    static Predicate<Tuple<NodeId>> tupleFilter(DatasetGraphTDB storage, Predicate<Quad> quadFilter) {
        NodeTupleTable quads = storage.getQuadTable().getNodeTupleTable();
        NodeTable nodeTable = quads.getNodeTable();
        Predicate<Tuple<NodeId>> perQuad = t -> quadFilter.test(toQuad(nodeTable, t));
        Map<NodeId, Boolean> graphVisible = new ConcurrentHashMap<>();
        return t -> {
            if (t.len() == 4 && (NodeId.isAny(t.get(1)) || NodeId.isAny(t.get(2)) || NodeId.isAny(t.get(3)))) {
                return graphVisible.computeIfAbsent(t.get(0), g -> Iter.anyMatch(
                        quads.find(g, NodeId.NodeIdAny, NodeId.NodeIdAny, NodeId.NodeIdAny), perQuad));
            }
            return perQuad.test(t);
        };
    }

    private static Quad toQuad(NodeTable nodeTable, Tuple<NodeId> t) {
        if (t.len() == 3) {
            return Quad.create(Quad.defaultGraphIRI, node(nodeTable, t.get(0)), node(nodeTable, t.get(1)),
                               node(nodeTable, t.get(2)));
        }
        return Quad.create(node(nodeTable, t.get(0)), node(nodeTable, t.get(1)), node(nodeTable, t.get(2)),
                           node(nodeTable, t.get(3)));
    }

    private static Node node(NodeTable nodeTable, NodeId id) {
        return nodeTable.getNodeForNodeId(id);
    }

    // ---- Factory

    private static final QueryEngineFactory factory = new ScanFilterQueryEngineFactory();

    public static QueryEngineFactory getFactory() {
        return factory;
    }

    /**
     * Register with the global {@link QueryEngineRegistry}, at the front, ahead of every engine registered so far
     * (including TDB2's own, which would otherwise accept the view). Registering again moves it back to the front.
     */
    public static void register() {
        QueryEngineRegistry.removeFactory(factory);
        QueryEngineRegistry.addFactory(factory);
    }

    public static void unregister() {
        QueryEngineRegistry.removeFactory(factory);
    }

    /**
     * The context the engine runs with: the caller's execution context plus TDB2 execution settings. The factory
     * decides eligibility with this same context, so the check sees the algebra that will run.
     */
    static Context engineContext(Context context) {
        Context cxt = context == null ? ARQ.getContext().copy() : context.copy();
        QC.setFactory(cxt, OpExecutorTDB2.OpExecFactoryTDB);
        cxt.set(TDB2.symUnionDefaultGraph, UnionGraphQueryEngine.routingCheck.getAsBoolean());
        return cxt;
    }

    private static class ScanFilterQueryEngineFactory implements QueryEngineFactory {
        @Override
        public boolean accept(Query query, DatasetGraph dsg, Context context) {
            return enabledCheck.getAsBoolean() && resolve(dsg) != null && isScanSafe(query, engineContext(context));
        }

        @Override
        public Plan create(Query query, DatasetGraph dsg, Binding input, Context context) {
            Target target = resolve(dsg);
            if (target == null) {
                throw new IllegalArgumentException("ScanFilterQueryEngine requires ScanFilterableView layers over TDB2");
            }
            if (logUsageOnce.compareAndSet(false, true)) {
                LOG.info("ABAC-SCAN-FILTER: running SPARQL queries on TDB2 with ABAC applied inside index scans");
            }
            Context cxt = engineContext(context);
            QC2.setFilter(cxt, tupleFilter(target.storage(), target.filter()));
            return new ScanFilterQueryEngine(query, target.storage(), input, cxt).getPlan();
        }

        // Algebra-only execution (e.g. SPARQL Update WHERE clauses) keeps using the view
        @Override
        public boolean accept(Op op, DatasetGraph dsg, Context context) {
            return false;
        }

        @Override
        public Plan create(Op op, DatasetGraph dsg, Binding input, Context context) {
            throw new UnsupportedOperationException("ScanFilterQueryEngine only executes queries");
        }
    }
}