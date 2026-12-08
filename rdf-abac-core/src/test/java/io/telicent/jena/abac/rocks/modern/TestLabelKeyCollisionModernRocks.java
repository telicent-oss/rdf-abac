package io.telicent.jena.abac.rocks.modern;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.LabelsStore;
import io.telicent.jena.abac.labels.StoreFmt;
import io.telicent.jena.abac.labels.store.rocksdb.modern.DictionaryLabelStoreRocksDB;
import io.telicent.jena.abac.rocks.StorageFormatProviderUtility;
import org.apache.commons.io.FileUtils;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.sse.SSE;
import org.apache.jena.system.Txn;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.nio.file.Files;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Demonstrates that the RocksDB label store key encoding must preserve full RDF term identity.
 * <p>
 * {@code StoreFmtByHash.encodeNodeAsString} uses only {@code getLexicalForm()} for literals and writes no term type.
 * So literals that differ only in language tag, datatype or base direction, or an IRI and a literal with the same text,
 * produce the same key. The later label then overwrites the earlier one, so an {@code O} user can read a
 * {@code TS}-labelled quad.
 * </p>
 */
class TestLabelKeyCollisionModernRocks {

    private static final Node G = Quad.defaultGraphIRI;
    private static final Node S = SSE.parseNode(":same-subject");
    private static final Node P = SSE.parseNode(":p");

    private static final Label TOP_SECRET = Label.fromText("TS");
    private static final Label OFFICIAL = Label.fromText("O");

    static Stream<Arguments> provideStorageFormat() {
        return StorageFormatProviderUtility.provideStorageFormatsByHash();
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    void language_tagged_literals_keep_separate_labels(StoreFmt storeFmt) throws Exception {
        assertObjectsKeepSeparateLabels(storeFmt, NodeFactory.createLiteralLang("text", "fr"),
                                        NodeFactory.createLiteralLang("text", "en"));
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    void differently_typed_literals_keep_separate_labels(StoreFmt storeFmt) throws Exception {
        assertObjectsKeepSeparateLabels(storeFmt, NodeFactory.createLiteralDT("42", XSDDatatype.XSDinteger),
                                        NodeFactory.createLiteralString("42"));
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    void iri_and_literal_with_same_text_keep_separate_labels(StoreFmt storeFmt) throws Exception {
        assertObjectsKeepSeparateLabels(storeFmt, NodeFactory.createURI("http://example/thing"),
                                        NodeFactory.createLiteralString("http://example/thing"));
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    void literals_with_different_base_direction_keep_separate_labels(StoreFmt storeFmt) throws Exception {
        assertObjectsKeepSeparateLabels(storeFmt, NodeFactory.createLiteralDirLang("text", "ar", "rtl"),
                                        NodeFactory.createLiteralDirLang("text", "ar", "ltr"));
    }

    /**
     * Labels two quads that differ only in their object, TS then O, reopens the store, and checks each keeps its own
     * label and an O user sees only the O quad.
     */
    private static void assertObjectsKeepSeparateLabels(StoreFmt storeFmt, Node secretObject, Node openObject)
            throws Exception {
        final Quad secret = Quad.create(G, S, P, secretObject);
        final Quad open = Quad.create(G, S, P, openObject);
        assertNotEquals(secret, open, "Precondition: these are different RDF quads");

        File dir = Files.createTempDirectory("label-key-collision").toFile();
        try {
            try (LabelsStore writer = new DictionaryLabelStoreRocksDB(dir, storeFmt)) {
                // Write the permissive label last: a colliding key would overwrite the TS label.
                writer.add(secret, TOP_SECRET);
                writer.add(open, OFFICIAL);
            }
            // Reopen so lookups go to RocksDB rather than the in-memory, Quad-keyed label cache (which would
            // otherwise mask the key collision). This is also what happens after a server restart.
            assertLabelsIsolated(storeFmt, dir, secret, open);
        } finally {
            FileUtils.deleteQuietly(dir);
        }
    }

    private static void assertLabelsIsolated(StoreFmt storeFmt, File dir, Quad secret, Quad open) throws Exception {
        try (LabelsStore store = new DictionaryLabelStoreRocksDB(dir, storeFmt)) {
            // Store level: each quad keeps its own label.
            assertEquals(TOP_SECRET, store.labelForQuad(secret), "The TS-labelled quad must keep its TS label");
            assertEquals(OFFICIAL, store.labelForQuad(open), "The O-labelled quad must keep its O label");

            // End to end: an O user sees only the O quad.
            DatasetGraph data = DatasetGraphFactory.createTxnMem();
            Txn.executeWrite(data, () -> {
                data.add(secret);
                data.add(open);
            });
            DatasetGraphABAC dsgz = ABAC.authzDataset(data, store, null, new AttributesStoreLocal());
            DatasetGraph view = ABAC.requestDataset(dsgz, AttributeValueSet.of("O"), dsgz.attributesStore());

            Txn.executeRead(dsgz, () -> {
                assertTrue(view.contains(open), "The O-labelled quad should be readable");
                assertFalse(view.contains(secret), "The TS-labelled quad must remain hidden from an O user");
            });
        }
    }
}
