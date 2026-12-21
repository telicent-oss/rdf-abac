package io.telicent.jena.abac.core;

import io.telicent.jena.abac.labels.Label;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.system.StreamRDF;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.graph.GraphFactory;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static io.telicent.jena.abac.core.VocabAuthz.graphForLabels;
import static org.junit.jupiter.api.Assertions.*;

class TestStreamSplitter {

    @Test
    void test_prefix() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        StreamSplitter cut = new StreamSplitter(data, graph, null);
        // when
        cut.prefix("prefix", "http://example/prefix/");
        graph.add(Triple.create(NodeFactory.createBlankNode(), NodeFactory.createURI("prefix:test1"), NodeFactory.createURI("prefix:test2")));
        // then
        assertFalse(graph.getPrefixMapping().hasNoMappings());
        assertEquals("http://example/prefix/", graph.getPrefixMapping().getNsPrefixURI("prefix"));
        assertEquals("prefix", graph.getPrefixMapping().getNsURIPrefix("http://example/prefix/"));
    }

    @Test
    void test_triple_labelsNull() {
        assertTripleOutput(null, true);
    }

    @Test
    void test_triple_labelsEmpty() {
        assertTripleOutput(Label.EMPTY, false);
    }

    private void assertTripleOutput(Label labels, boolean expectGraphEmpty) {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        StreamSplitter cut = new StreamSplitter(data, graph, labels);
        // when
        Triple triple = Triple.create(NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test"), NodeFactory.createBlankNode());
        cut.triple(triple);
        // then
        if ( expectGraphEmpty ) {
            assertTrue(graph.isEmpty());
            return;
        }
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("")));
    }

    @Test
    void test_triple_labelsOneEntry() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Triple triple = Triple.create(NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test"), NodeFactory.createBlankNode());
        cut.triple(triple);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY));
        Stream<Triple> tripleStream = graph.stream(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY);
        Optional<Triple> optionalMatch = tripleStream.findFirst();
        assertTrue(optionalMatch.isPresent());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY));
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL")));
    }

    @Test
    void test_quad_defaultGraphs_labelsNull() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = null;
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Triple triple = Triple.create(NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test"), NodeFactory.createBlankNode());
        cut.triple(triple);
        // then
        assertTrue(graph.isEmpty());
    }

    @Test
    void test_quad_defaultGraph_labelsEmpty() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        StreamSplitter cut = new StreamSplitter(data, graph, Label.EMPTY);
        // when
        Quad quad = Quad.create(Quad.defaultGraphIRI, NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("")));
    }

    @Test
    void test_quad_defaultGraph_labelsOneEntry() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(Quad.defaultGraphIRI, NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY));
        Stream<Triple> tripleStream = graph.stream(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY);
        Optional<Triple> optionalMatch = tripleStream.findFirst();
        assertTrue(optionalMatch.isPresent());
        Triple match = optionalMatch.get();
        assertNotNull(match);
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pPattern, Node.ANY));
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL")));
    }

    @Test
    void test_quad_defaultGraph_patternIsTriple() {
        // given
        Node s = NodeFactory.createURI("http://example/s");
        Node p = NodeFactory.createURI("http://example/p");
        Node o = NodeFactory.createLiteralString("o");
        // Parsers (e.g. TriG, N-Quads) emit default graph quads with Quad.defaultGraphNodeGenerated, other code uses
        // Quad.defaultGraphIRI, both should produce the same triple pattern
        for (Node dft : new Node[] { Quad.defaultGraphIRI, Quad.defaultGraphNodeGenerated }) {
            Graph graph = GraphFactory.createDefaultGraph();
            StreamSplitter cut = new StreamSplitter(new TestStreamRDF(), graph, Label.fromText("LABEL"));
            // when
            cut.quad(Quad.create(dft, s, p, o));
            // then
            assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pPattern,
                                      NodeFactory.createLiteralString("<http://example/s> <http://example/p> \"o\"")),
                       "Wrong pattern for default graph node " + dft);
        }
    }

    @Test
    void test_quad_namedGraphForLabels() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL-1");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(graphForLabels, NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test-label"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(1, graph.size());
        // Use ANY since we don't know the Blank Node Ids
        assertTrue(graph.contains(Node.ANY, NodeFactory.createLiteralString("test-label"), Node.ANY));
    }

    @Test
    void test_quad_otherNamedGraph_doesNotUpdateLabels() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL-1");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(NodeFactory.createURI("http://example/unrecognisedNamedGraph"), NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test-predicate"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL-1")));
    }

    @Test
    void test_quad_literalNamedGraph_doesNotUpdateLabels() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL-1");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(NodeFactory.createLiteralString("named-graph"), NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test-predicate"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL-1")));
    }

    @Test
    void test_quad_namedGraph_withReservedName() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL-1");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(NodeFactory.createURI("http://telicent.io/security#/incorrect"), NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test-predicate"), NodeFactory.createBlankNode());
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(2, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL-1")));
        Set<String> warnings = cut.getWarningsIssued();
        assertFalse(warnings.isEmpty());
        assertEquals(1, warnings.size());
    }

    @Test
    void test_quad_namedGraph_withReservedName_onlyRecordedOnce() {
        // given
        StreamRDF data = new TestStreamRDF();
        Graph graph = GraphFactory.createDefaultGraph();
        Label stringList = Label.fromText("LABEL-1");
        StreamSplitter cut = new StreamSplitter(data, graph, stringList);
        // when
        Quad quad = Quad.create(NodeFactory.createURI("http://telicent.io/security#/incorrect"), NodeFactory.createBlankNode(), NodeFactory.createLiteralString("test-predicate"), NodeFactory.createBlankNode());
        cut.quad(quad);
        cut.quad(quad);
        // then
        assertFalse(graph.isEmpty());
        assertEquals(4, graph.size());
        assertTrue(graph.contains(Node.ANY, VocabAuthzLabels.pLabel, NodeFactory.createLiteralString("LABEL-1")));
        Set<String> warnings = cut.getWarningsIssued();
        assertFalse(warnings.isEmpty());
        assertEquals(1, warnings.size());
    }


    @SuppressWarnings("java:S1186")
    public static class TestStreamRDF implements StreamRDF {

        @Override
        public void start() {
            // No-op.
        }

        @Override
        public void triple(Triple triple) {
            // No-op.
        }

        @Override
        public void quad(Quad quad) {
            // No-op.
        }

        @Override
        public void base(String base) {
            // No-op.
        }

        @Override
        public void prefix(String prefix, String iri) {
            // No-op.
        }

        @Override
        public void version(String version) {
            // No-op.
        }

        @Override
        public void finish() {
            // No-op.
        }
    }
}
