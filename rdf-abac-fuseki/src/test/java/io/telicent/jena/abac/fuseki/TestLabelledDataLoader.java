package io.telicent.jena.abac.fuseki;


import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.LabelsStore;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.jena.fuseki.main.FusekiServer;
import org.apache.jena.fuseki.servlets.ActionErrorException;
import org.apache.jena.fuseki.servlets.HttpAction;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.RDFLanguages;
import org.apache.jena.riot.RiotException;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sys.JenaSystem;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import static io.telicent.jena.abac.fuseki.LabelledDataLoader.ingestData;
import static io.telicent.jena.abac.fuseki.TestServerABAC.server;
import static org.apache.jena.fuseki.system.ActionCategory.ACTION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TestLabelledDataLoader {
    static {
        JenaSystem.init();
    }

    private static final HttpServletRequest MOCK_REQUEST = mock(HttpServletRequest.class);
    private static final HttpServletResponse MOCK_RESPONSE = mock(HttpServletResponse.class);
    private static final Logger LOGGER = mock(Logger.class);
    private static final ServletContextHandler SERVLET_CONTEXT_HANDLER = new ServletContextHandler();
    private static final ServletContext SERVLET_CONTEXT = SERVLET_CONTEXT_HANDLER.getServletContext();

    private static final int INITIAL_GRAPH_SIZE = 2;
    private static final int INITIAL_LABEL_SIZE = 2;

    private static final String TTL_FORMAT = RDFLanguages.TURTLE.getContentType().getContentTypeStr();
    private static final String NQ_FORMAT = RDFLanguages.NQUADS.getContentType().getContentTypeStr();
    private static final String TRIG_FORMAT = RDFLanguages.TRIG.getContentType().getContentTypeStr();

    private static final String TTL_UNLABELED_DATA = """
            PREFIX : <http://example/>
            :s :p2 123 .
            :s :p2 456 .
            """;

    private static final String TTL_UNLABELLED_BLANK_NODE_DATA = """
            PREFIX : <http://example/>
            [] :p2 123 .
            [] :p2 456 .
            """;

    private static final String TTL_LABELLED_BLANK_NODE_DATA = """
            PREFIX : <http://example/>
            _:s :p2 123 .
            _:s :p2 456 .
            """;


    private static final String NQ_UNLABELLED_DATA = """
            <http://example/s> <http://example/p2> "123" .
            <http://example/s> <http://example/p2> "456" .
            """;

    private static final String NQ_LABELLED_BLANK_NODE_DATA = """
            _:s <http://example/p2> "123" .
            _:s <http://example/p2> "456" .
            """;


    private static final String NQ_NAMED_GRAPH_DATA = """
            <http://example/s> <http://example/p2> "123" <http://example/> .
            <http://example/s> <http://example/p2> "456" <http://example/> .
            """;

    private static final String TRIG_LABELLED_DATA = """
            PREFIX authz:   <http://telicent.io/security#>
            PREFIX ex:      <http://example/>
            
            # Same triple in different graphs
            GRAPH ex:g1 {
              ex:s ex:p2 "123"
            }
            GRAPH ex:g2 {
              ex:s ex:p2 "123"
            }
            
            # But different label per-graph
            GRAPH authz:labels {
              [] authz:pattern 'ex:g1 ex:s ex:p2 "123"' ; authz:label "g1" .
              [] authz:pattern 'ex:g2 ex:s ex:p2 "123"' ; authz:label "g2" .
            }
            """;

    private static final String TRIG_BASE64_LABELLED_DATA = """
            PREFIX authz:   <http://telicent.io/security#>
            PREFIX ex:      <http://example/>
            PREFIX xsd:     <http://www.w3.org/2001/XMLSchema#>
            
            # Triple in a named graph
            GRAPH ex:g1 {
              ex:s ex:p2 "123"
            }
            
            # Base 64 encoded label
            GRAPH authz:labels {
              [] authz:pattern 'ex:g1 ex:s ex:p2 "123"' ; authz:label "dGVzdA=="^^xsd:base64Binary .
            }
            """;


    @BeforeEach
    void setupTest() {
        when(MOCK_REQUEST.getServletContext()).thenReturn(SERVLET_CONTEXT);
    }

    @AfterEach
    void teardown() {
        reset(MOCK_REQUEST, MOCK_RESPONSE, LOGGER);
    }

    /**
     * Refactoring of test code - starts server (which loads 2 triples each with label "default").
     *
     * @param dataToIngest               representation of the data to ingest
     * @param dataToIngestFormat         format of data i.e. turtle or n-quad
     * @param defaultLabel               incoming default security labels to apply to data
     * @param expectedTripleCount        the number of triples to be processed from the data
     * @param expectedQuadCount          the number of quads to be processed from the data
     * @param expectedGraphIncrease      the number of additional entries in the underlying graph afterward
     * @param expectedLabelStoreIncrease the number of additional entries in the label store afterward
     */
    private void test_ingestData_implementation(String dataToIngest, String dataToIngestFormat, String defaultLabel,
                                                int expectedTripleCount, int expectedQuadCount,
                                                int expectedGraphIncrease, int expectedLabelStoreIncrease) {
        test_ingestData_implementation(dataToIngest, dataToIngestFormat, defaultLabel, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease,
                                       store -> {});
    }

    /**
     * Refactoring of test code - starts server (which loads 2 triples each with label "default").
     *
     * @param dataToIngest               representation of the data to ingest
     * @param dataToIngestFormat         format of data i.e. turtle or n-quad
     * @param defaultLabel               incoming default security labels to apply to data
     * @param expectedTripleCount        the number of triples to be processed from the data
     * @param expectedQuadCount          the number of quads to be processed from the data
     * @param expectedGraphIncrease      the number of additional entries in the underlying graph afterward
     * @param expectedLabelStoreIncrease the number of additional entries in the label store afterward
     * @param additionalVerification     a consumer that applies additional verification assertions to the built labels
     *                                   store
     */
    private void test_ingestData_implementation(String dataToIngest, String dataToIngestFormat, String defaultLabel,
                                                int expectedTripleCount, int expectedQuadCount,
                                                int expectedGraphIncrease, int expectedLabelStoreIncrease,
                                                Consumer<LabelsStore> additionalVerification) {
        // given
        FusekiServer server = server("server-labels/config-labels.ttl");
        DatasetGraph dsg = server.getDataAccessPointRegistry().get("/ds").getDataService().getDataset();
        DatasetGraphABAC datasetGraphABAC = (DatasetGraphABAC) dsg;
        try (LabelsStore labelsStore = datasetGraphABAC.labelsStore()) {

            when(MOCK_REQUEST.getContentType()).thenReturn(dataToIngestFormat);
            TestServletInputStream inputStream =
                    new TestServletInputStream(new ByteArrayInputStream(dataToIngest.getBytes()));
            when(MOCK_REQUEST.getInputStream()).thenReturn(inputStream);

            ServletOutputStream outputStream = mock(ServletOutputStream.class);
            when(MOCK_RESPONSE.getOutputStream()).thenReturn(outputStream);

            // Graph initially populated with 2 entries
            assertEquals(INITIAL_GRAPH_SIZE, datasetGraphABAC.getDefaultGraph().size());
            // Label Store (x 2 in size) when converted to Graph
            assertEquals(INITIAL_LABEL_SIZE, labelsStore.asGraph().size() / 2);
            // when
            LabelledDataLoader.UploadInfo results = ingestData(getHttpAction(), "base", datasetGraphABAC, defaultLabel);
            // then
            assertNotNull(results);
            assertEquals(expectedTripleCount, results.tripleCount(), "triple count does not match");
            assertEquals(expectedQuadCount, results.quadCount(), "quad count does not match");
            assertEquals(INITIAL_GRAPH_SIZE + expectedGraphIncrease, datasetGraphABAC.getDefaultGraph().size(),
                         "Graph increase does not match");
            assertEquals(INITIAL_LABEL_SIZE + expectedLabelStoreIncrease, labelsStore.asGraph().size() / 2,
                         "Label store increase does not match");
            additionalVerification.accept(labelsStore);
        } catch (Exception e) {
            fail(e);
        }
    }

    /**
     * Loads a TTL of two unlabelled triples but no labels are provided. The 2 new triples are added to the graph. The
     * default label of the DSG will be applied in absentia.
     */
    @Test
    void test_ingestData_unlabelledTriples_noDefault() {
        assertUnlabelledTripleIngest(null);
    }

    /**
     * Loads a TTL of two unlabelled triples and a label matching the existing DSG default is provided. The 2 new
     * triples are added to the graph. Given the provided label matches the DGS default, no label is needed as it will
     * be applied in absentia.
     */
    @Test
    void test_ingestData_unlabelledTriples_defaultMatch() {
        assertUnlabelledTripleIngest("default");
    }

    /**
     * Loads a TTL of two unlabelled triples with a label provided that differs from the DSG default. The 2 new triples
     * are added to the graph as are the two new labels.
     */
    @Test
    void test_ingestData_unlabelledTriples_differentDefaultLabel() {
        String differentDefaultLabels = "different"; // does not match the default label of DSG ("default")
        int expectedTripleCount = 2; // 2 triples will be processed
        int expectedQuadCount = 0; // no quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 2; // 2 new labels
        test_ingestData_implementation(TTL_UNLABELED_DATA, TTL_FORMAT, differentDefaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    /**
     * Loads a TTL of two unlabelled blank node triples with a label matching the existing DSG default. The 2 new
     * triples are added to the graph but no new labels.
     */
    @Test
    void test_ingestData_unlabelledBlankNodeTriples_withDefaultLabel() {
        String matchingDefaultLabels = "default"; // matches the default label of DSG ("default")
        int expectedTripleCount = 2; // 2 triples will be processed
        int expectedQuadCount = 0; // no quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 0; // No new labels
        test_ingestData_implementation(TTL_UNLABELLED_BLANK_NODE_DATA, TTL_FORMAT, matchingDefaultLabels,
                                       expectedTripleCount, expectedQuadCount, expectedGraphIncrease,
                                       expectedLabelStoreIncrease);
    }

    /**
     * Loads a TTL of two unlabelled blank node triples with a label that doesn't match the existing DSG default. The 2
     * new triples are added to the graph as are the two new labels.
     */
    @Test
    void test_ingestData_unlabelledBlankNodeTriples_withDifferentLabel() {
        String differentDefaultLabels = "different"; // does not match the default label of DSG ("default")
        int expectedTripleCount = 2; // 2 triples will be processed
        int expectedQuadCount = 0; // no quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 2; // 2 new labels
        test_ingestData_implementation(TTL_UNLABELLED_BLANK_NODE_DATA, TTL_FORMAT, differentDefaultLabels,
                                       expectedTripleCount, expectedQuadCount, expectedGraphIncrease,
                                       expectedLabelStoreIncrease);
    }

    /**
     * Loads a TTL of two labelled blank node triples with a label matching the existing DSG default. The 2 new triples
     * are added to the graph but no new labels.
     */
    @Test
    void test_ingestData_labelledBlankNodeTriples_withDefaultLabel() {
        String matchingDefaultLabels = "default"; // matches the default label of DSG ("default")
        int expectedTripleCount = 2; // 2 triples will be processed
        int expectedQuadCount = 0; // no quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 0; // No new labels
        test_ingestData_implementation(TTL_LABELLED_BLANK_NODE_DATA, TTL_FORMAT, matchingDefaultLabels,
                                       expectedTripleCount, expectedQuadCount, expectedGraphIncrease,
                                       expectedLabelStoreIncrease);
    }

    /**
     * Loads a TTL of two labelled blank node triples with a label that doesn't match the existing DSG default. The 2
     * new triples are added to the graph as are the two new labels.
     */
    @Test
    void test_ingestData_labelledBlankNodeTriples_withDifferentLabel() {
        String differentDefaultLabels = "different"; // does not match the default label of DSG ("default")
        int expectedTripleCount = 2; // 2 triples will be processed
        int expectedQuadCount = 0; // no quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 2; // 2 new labels
        test_ingestData_implementation(TTL_LABELLED_BLANK_NODE_DATA, TTL_FORMAT, differentDefaultLabels,
                                       expectedTripleCount, expectedQuadCount, expectedGraphIncrease,
                                       expectedLabelStoreIncrease);
    }

    /**
     * Loads an NQ of two unlabelled quads but no labels are provided. The 2 new triples are added to the graph. The
     * default label of the DSG will be applied in absentia.
     */
    @Test
    void test_ingestData_unlabelledQuads_noDefault() {
        assertUnlabelledQuadIngest(null);
    }

    /**
     * Loads an NQ of two unlabelled quads and a label matching the existing DSG default is provided. The 2 quads are
     * processed and 2 new triples are added to the graph. Given the provided label matches the DGS default, no label is
     * needed as it will be applied in absentia.
     */
    @Test
    void test_ingestData_unlabelledQuads_defaultLabelMatch() {
        assertUnlabelledQuadIngest("default");
    }

    /**
     * Loads an NQ of two unlabelled quads and a label that does not match the existing DSG default. The 2 quads are
     * processed and 2 new triples are added to the graph. 2 new labels are added too.
     */
    @Test
    void test_ingestData_unlabelledQuads_differentLabelMatch() {
        String defaultLabels = "different"; // No default security labels provided
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed
        int expectedGraphIncrease = 2; // new 2 triples
        int expectedLabelStoreIncrease = 2; // 2 new labels
        test_ingestData_implementation(NQ_UNLABELLED_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    private void assertUnlabelledTripleIngest(String defaultLabels) {
        int expectedTripleCount = 2;
        int expectedQuadCount = 0;
        int expectedGraphIncrease = 2;
        int expectedLabelStoreIncrease = 0;
        test_ingestData_implementation(TTL_UNLABELED_DATA, TTL_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    private void assertUnlabelledQuadIngest(String defaultLabels) {
        int expectedTripleCount = 0;
        int expectedQuadCount = 2;
        int expectedGraphIncrease = 2;
        int expectedLabelStoreIncrease = 0;
        test_ingestData_implementation(NQ_UNLABELLED_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    /**
     * Loads an NQ of two unlabelled quads and a label matching the existing DSG default. The 2 quads are processed and
     * 2 new triples are added to the graph but not to the default graph. No labels are added as the named graph is not
     * (http://telicent.io/security#labels) in the correct form.
     */
    @Test
    void test_ingestData_namedGraphQuads_defaultLabelMatch() {
        String defaultLabels = "default"; // No default security labels provided
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed
        int expectedGraphIncrease = 0; // no new triples (in default graph)
        int expectedLabelStoreIncrease = 0; // 0 new labels
        test_ingestData_implementation(NQ_NAMED_GRAPH_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    /**
     * Loads an NQ of two unlabelled quads and a label that does not match the existing DSG default. The 2 quads are
     * processed and 2 new triples are added to the graph but not to the default graph. Labels are added for the quads
     * in their named graphs
     */
    @Test
    void test_ingestData_namedGraphQuads_differentLabelMatch() {
        String defaultLabels = "different"; // No default security labels provided
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed
        int expectedGraphIncrease = 0; // no new triples (in default graph)
        int expectedLabelStoreIncrease = 2; // 0 new labels
        Consumer<LabelsStore> additional = store -> {
            Node g = NodeFactory.createURI("http://example/");
            Node s = NodeFactory.createURI("http://example/s");
            Node p = NodeFactory.createURI("http://example/p2");
            Node o123 = NodeFactory.createLiteralString("123");
            Node o456 = NodeFactory.createLiteralString("456");

            Label expected = Label.fromText(defaultLabels);
            assertEquals(expected, store.labelForQuad(Quad.create(g, s, p, o123)));
            assertEquals(expected, store.labelForQuad(Quad.create(g, s, p, o456)));
        };
        test_ingestData_implementation(NQ_NAMED_GRAPH_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease,
                                       additional);
    }


    /**
     * Loads an NQ of two labelled blank node quads and a label that matches the existing DSG default. The 2 quads are
     * processed and 2 new triples are added to the (default) graph. No labels are added as the named graph is not
     * (http://telicent.io/security#labels) in the correct form.
     */
    @Test
    void test_ingestData_labelledBlankNodeQuad_defaultLabelMatch() {
        String defaultLabels = "default"; // No default security labels provided
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed
        int expectedGraphIncrease = 2; // 2 new triples (in default graph)
        int expectedLabelStoreIncrease = 0; // 0 new labels
        test_ingestData_implementation(NQ_LABELLED_BLANK_NODE_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    /**
     * Loads an NQ of two labelled blank node quads and a label that matches the existing DSG default. The 2 quads are
     * processed and 2 new triples are added to the (default) graph. 2 new labels are added due to the different label
     * that is provided.
     */
    @Test
    void test_ingestData_labelledBlankNodeQuad_differentLabelMatch() {
        String defaultLabels = "different"; // No default security labels provided
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed
        int expectedGraphIncrease = 2; // no new triples (in default graph)
        int expectedLabelStoreIncrease = 2; // 2 new labels
        test_ingestData_implementation(NQ_LABELLED_BLANK_NODE_DATA, NQ_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease);
    }

    @Test
    void test_ingestData_labelledQuadsWithSeparateLabels() {
        String defaultLabels = "default";
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 2; // 2 quads to processed, the quads that make up the labels graph are not counted!
        int expectedGraphIncrease = 0; // no new triples (in default graph)
        int expectedLabelStoreIncrease = 2; // 2 new labels
        Consumer<LabelsStore> additional = store -> {
            Node g1 = NodeFactory.createURI("http://example/g1");
            Node g2 = NodeFactory.createURI("http://example/g2");
            Node s = NodeFactory.createURI("http://example/s");
            Node p = NodeFactory.createURI("http://example/p2");
            Node o = NodeFactory.createLiteralString("123");
            assertEquals(Label.fromText("g1"), store.labelForQuad(Quad.create(g1, s, p, o)));
            assertEquals(Label.fromText("g2"), store.labelForQuad(Quad.create(g2, s, p, o)));
        };
        test_ingestData_implementation(TRIG_LABELLED_DATA, TRIG_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease,
                                       additional);
    }

    @Test
    void test_ingestData_labelledQuadsWithBase64Labels() {
        String defaultLabels = "default";
        int expectedTripleCount = 0; // no triples will be processed
        int expectedQuadCount = 1; // 1 quad to processed, the quads that make up the labels graph are not counted!
        int expectedGraphIncrease = 0; // no new triples (in default graph)
        int expectedLabelStoreIncrease = 1; // 1 new labels
        Consumer<LabelsStore> additional = store -> {
            Node g1 = NodeFactory.createURI("http://example/g1");
            Node s = NodeFactory.createURI("http://example/s");
            Node p = NodeFactory.createURI("http://example/p2");
            Node o = NodeFactory.createLiteralString("123");
            // Base64 encoded labels should be decoded when parsing the labels graph
            assertEquals(new Label("test".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8), store.labelForQuad(Quad.create(g1, s, p, o)));
        };
        test_ingestData_implementation(TRIG_BASE64_LABELLED_DATA, TRIG_FORMAT, defaultLabels, expectedTripleCount,
                                       expectedQuadCount, expectedGraphIncrease, expectedLabelStoreIncrease,
                                       additional);
    }

    private static final String TRIG_DEFAULT_GRAPH_DATA = """
            PREFIX ex:      <http://example/>

            # Default graph triples
            ex:s ex:p2 123 .
            ex:s ex:p2 456 .

            # Named graph triple
            GRAPH ex:g1 {
              ex:s ex:p2 789
            }
            """;

    private static final Node EX_S = NodeFactory.createURI("http://example/s");
    private static final Node EX_P2 = NodeFactory.createURI("http://example/p2");

    private static Node integer(String value) {
        return NodeFactory.createLiteralDT(value, XSDDatatype.XSDinteger);
    }

    /**
     * Verifies that the default graph triples {@code ex:s ex:p2 o1} and {@code ex:s ex:p2 o2} have the expected label,
     * looked up both as triples and as default graph quads
     */
    private static Consumer<LabelsStore> verifyDefaultGraphLabels(String expectedLabel, Node o1, Node o2) {
        return store -> {
            Label expected = Label.fromText(expectedLabel);
            for (Node o : List.of(o1, o2)) {
                assertEquals(expected, store.labelForTriple(Triple.create(EX_S, EX_P2, o)));
                assertEquals(expected, store.labelForQuad(Quad.create(Quad.defaultGraphIRI, EX_S, EX_P2, o)));
            }
        };
    }

    /**
     * Control case: Turtle with a header label, the label is stored against the default graph triples
     */
    @Test
    void test_ingestData_turtle_headerLabelAppliedToDefaultGraphTriples() {
        test_ingestData_implementation(TTL_UNLABELED_DATA, TTL_FORMAT, "different", 2, 0, 2, 2,
                                       verifyDefaultGraphLabels("different", integer("123"), integer("456")));
    }

    /**
     * TriG with a header label, the label is stored against the default graph triples in the same way as for Turtle,
     * and against the named graph quad
     */
    @Test
    void test_ingestData_trig_headerLabelAppliedToDefaultGraphTriples() {
        Node g1 = NodeFactory.createURI("http://example/g1");
        Consumer<LabelsStore> additional =
                verifyDefaultGraphLabels("different", integer("123"), integer("456"))
                        .andThen(store -> assertEquals(Label.fromText("different"),
                                                       store.labelForQuad(Quad.create(g1, EX_S, EX_P2,
                                                                                      integer("789")))));
        test_ingestData_implementation(TRIG_DEFAULT_GRAPH_DATA, TRIG_FORMAT, "different", 0, 3, 2, 3, additional);
    }

    /**
     * N-Quads with a header label, the label is stored against the default graph triples in the same way as for
     * Turtle
     */
    @Test
    void test_ingestData_nquads_headerLabelAppliedToDefaultGraphTriples() {
        test_ingestData_implementation(NQ_UNLABELLED_DATA, NQ_FORMAT, "different", 0, 2, 2, 2,
                                       verifyDefaultGraphLabels("different", NodeFactory.createLiteralString("123"),
                                                                NodeFactory.createLiteralString("456")));
    }

    /**
     * Null testing for coverage's sake
     */
    @Test
    void test_ingestData_nullLang() {
        // given
        DatasetGraphABAC datasetGraphABAC = mock(DatasetGraphABAC.class);
        HttpAction action = getHttpAction();
        // when
        // then
        assertThrows(ActionErrorException.class, () -> ingestData(action, "base", datasetGraphABAC, null));
    }

    /**
     * Null testing for coverage's sake
     */
    @Test
    void test_ingestData_triples_inputStreamNull() throws IOException {
        // given
        FusekiServer server = server("server-labels/config-labels.ttl");
        DatasetGraph dsg = server.getDataAccessPointRegistry().get("/ds").getDataService().getDataset();
        DatasetGraphABAC datasetGraphABAC = (DatasetGraphABAC) dsg;
        HttpAction action = getHttpAction();

        when(MOCK_REQUEST.getContentType()).thenReturn("text/turtle");
        when(MOCK_REQUEST.getInputStream()).thenReturn(null);
        // when
        // then
        assertThrows(RiotException.class, () -> ingestData(action, "base", datasetGraphABAC, null));
    }

    /**
     * Null testing for coverage's sake
     */
    @Test
    void test_ingestData_quads_inputStreamNull() throws IOException {
        // given
        FusekiServer server = server("server-labels/config-labels.ttl");
        DatasetGraph dsg = server.getDataAccessPointRegistry().get("/ds").getDataService().getDataset();
        DatasetGraphABAC datasetGraphABAC = (DatasetGraphABAC) dsg;
        HttpAction action = getHttpAction();

        when(MOCK_REQUEST.getContentType()).thenReturn("application/n-quads");
        when(MOCK_REQUEST.getInputStream()).thenReturn(null);
        // when
        // then
        assertThrows(RiotException.class, () -> ingestData(action, "base", datasetGraphABAC, null));
    }

    @Test
    void test_execute_logsBody_whenInfoEnabled() throws IOException {
        FusekiServer server = server("server-labels/config-labels.ttl");
        when(MOCK_REQUEST.getContentType()).thenReturn(TTL_FORMAT);
        when(MOCK_REQUEST.getRequestURL()).thenReturn(new StringBuffer("http://example/ds"));
        when(MOCK_REQUEST.getQueryString()).thenReturn(null);
        when(MOCK_REQUEST.getInputStream())
                .thenReturn(new TestServletInputStream(new ByteArrayInputStream(TTL_UNLABELED_DATA.getBytes())));
        when(MOCK_REQUEST.getContentLengthLong()).thenReturn((long) TTL_UNLABELED_DATA.getBytes().length);
        when(LOGGER.isInfoEnabled()).thenReturn(true);

        HttpAction action = getHttpAction(server);

        assertDoesNotThrow(() -> LabelledDataLoader.execute(action));
        verify(LOGGER).info(eq("[{}] Body: {}"), eq(1L), contains("Count=2 Triples=2 Quads=0"));
        verify(LOGGER, never()).error(eq("[{}] Labelled data ingest failed"), any(), any());
    }

    @Test
    void test_execute_logsFailure_whenBodyLoggingThrows() throws IOException {
        FusekiServer server = server("server-labels/config-labels.ttl");
        when(MOCK_REQUEST.getContentType()).thenReturn(TTL_FORMAT);
        when(MOCK_REQUEST.getRequestURL()).thenReturn(new StringBuffer("http://example/ds"));
        when(MOCK_REQUEST.getQueryString()).thenReturn(null);
        when(MOCK_REQUEST.getInputStream())
                .thenReturn(new TestServletInputStream(new ByteArrayInputStream(TTL_UNLABELED_DATA.getBytes())));
        when(MOCK_REQUEST.getContentLengthLong()).thenReturn((long) TTL_UNLABELED_DATA.getBytes().length);
        when(LOGGER.isInfoEnabled()).thenReturn(true);
        doAnswer(invocation -> {
            String message = invocation.getArgument(0);
            if ("[{}] Body: {}".equals(message)) {
                throw new RuntimeException("boom");
            }
            return null;
        }).when(LOGGER).info(anyString(), any(), any());

        HttpAction action = getHttpAction(server);

        assertThrows(ActionErrorException.class, () -> LabelledDataLoader.execute(action));
        verify(LOGGER).error(eq("[{}] Labelled data ingest failed"), eq(1L), isA(RuntimeException.class));
    }

    private HttpAction getHttpAction() {
        return new HttpAction(1L, LOGGER, ACTION, MOCK_REQUEST, MOCK_RESPONSE);
    }

    private HttpAction getHttpAction(FusekiServer server) {
        HttpAction action = getHttpAction();
        var dataAccessPoint = server.getDataAccessPointRegistry().get("/ds");
        action.setRequest(dataAccessPoint, dataAccessPoint.getDataService());
        return action;
    }

    @SuppressWarnings("java:S1186")
    private static class TestServletInputStream extends ServletInputStream {

        private final InputStream inputStream;

        TestServletInputStream(InputStream inputStream) {
            this.inputStream = inputStream;
        }

        @Override
        public int read() throws IOException {
            return this.inputStream.read();
        }

        @Override
        public void close() throws IOException {
            super.close();
            this.inputStream.close();
        }

        @Override
        public boolean isFinished() {
            return false;
        }

        @Override
        public boolean isReady() {
            return false;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // No-op.
        }
    }

}
