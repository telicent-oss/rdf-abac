package io.telicent.jena.abac.labels;

import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.TextDirection;
import org.apache.jena.riot.out.NodeFmtLib;
import org.apache.jena.tdb2.sys.NormalizeTermsTDB2;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Illustrates the proposed fix for label store key collisions: encode each RDF term in full, after normalization.
 * <p>
 * Today {@code StoreFmtByHash.encodeNodeAsString} keeps only a literal's lexical form and writes no term type, so the
 * pairs in {@link #collidingToday()} share a key (see {@code TestLabelKeyCollisionModernRocks}). {@link #encodeTerm}
 * is a candidate replacement. Once the fix lands it should become a single public rdf-abac method, used by both
 * {@code StoreFmtByHash} and the EDH/IDH plugin's {@code EdhQuadKeys}, and this test should call that method.
 * </p>
 * <p>
 * The same tests, with the same expected bytes, are in the EDH/IDH plugin's {@code TestProposedTermEncoding}. Keeping
 * the expected bytes identical in both repos is what proves the two produce the same keys.
 * </p>
 */
class TestProposedTermEncoding {

    private static final byte IRI = 0x01;
    private static final byte BLANK = 0x02;
    private static final byte LITERAL = 0x03;

    /**
     * Candidate term encoding, version 1. Every string is UTF-8 and preceded by its byte length as a 4-byte big-endian
     * int, so no field can run into the next.
     * <ul>
     *     <li>IRI: {@code 0x01, IRI}</li>
     *     <li>Blank node: {@code 0x02, label}</li>
     *     <li>Literal: {@code 0x03, lexical form, datatype IRI, language tag (lower case, "" if none),
     *     base direction ("ltr", "rtl" or "")}</li>
     * </ul>
     * Callers must normalize the term first, as the label stores already do.
     */
    static byte[] encodeTerm(Node node) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (node.isURI()) {
            out.write(IRI);
            writeString(out, node.getURI());
        } else if (node.isBlank()) {
            out.write(BLANK);
            writeString(out, node.getBlankNodeLabel());
        } else if (node.isLiteral()) {
            out.write(LITERAL);
            writeString(out, node.getLiteralLexicalForm());
            writeString(out, node.getLiteralDatatypeURI());
            writeString(out, node.getLiteralLanguage().toLowerCase(Locale.ROOT));
            TextDirection direction = node.getLiteralBaseDirection();
            writeString(out, direction == null ? "" : direction.direction());
        } else {
            throw new IllegalArgumentException("Cannot encode a non-concrete or triple term: " + node);
        }
        return out.toByteArray();
    }

    private static void writeString(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        out.writeBytes(bytes);
    }

    private static byte[] normalizedEncoding(Node node) {
        return encodeTerm(NormalizeTermsTDB2.normalizeTDB2(node));
    }

    static Stream<Arguments> collidingToday() {
        return Stream.of(
                Arguments.of("language tag", NodeFactory.createLiteralLang("text", "fr"),
                             NodeFactory.createLiteralLang("text", "en")),
                Arguments.of("datatype", NodeFactory.createLiteralDT("42", XSDDatatype.XSDinteger),
                             NodeFactory.createLiteralString("42")),
                Arguments.of("term type", NodeFactory.createURI("http://example/thing"),
                             NodeFactory.createLiteralString("http://example/thing")),
                Arguments.of("base direction", NodeFactory.createLiteralDirLang("text", "ar", "rtl"),
                             NodeFactory.createLiteralDirLang("text", "ar", "ltr")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("collidingToday")
    void proposed_encoding_separates_terms_that_collide_today(String difference, Node a, Node b) {
        assertNotEquals(a, b, "Precondition: these are different RDF terms");
        assertFalse(Arrays.equals(normalizedEncoding(a), normalizedEncoding(b)),
                    "Terms differing only in " + difference + " must get different encodings");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("collidingToday")
    void strNT_alternative_also_separates_terms_that_collide_today(String difference, Node a, Node b) {
        // The simpler alternative works too, but its output is Jena's display format and could change in an upgrade.
        assertNotEquals(NodeFmtLib.strNT(NormalizeTermsTDB2.normalizeTDB2(a)),
                        NodeFmtLib.strNT(NormalizeTermsTDB2.normalizeTDB2(b)),
                        "strNT must distinguish terms differing only in " + difference);
    }

    static Stream<Arguments> sameTermOrValue() {
        return Stream.of(
                Arguments.of("simple literal and xsd:string", NodeFactory.createLiteralString("x"),
                             NodeFactory.createLiteralDT("x", XSDDatatype.XSDstring)),
                Arguments.of("language tag case", NodeFactory.createLiteralLang("text", "EN-GB"),
                             NodeFactory.createLiteralLang("text", "en-gb")),
                Arguments.of("integer value after normalization", NodeFactory.createLiteralDT("01", XSDDatatype.XSDint),
                             NodeFactory.createLiteralDT("1", XSDDatatype.XSDint)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sameTermOrValue")
    void proposed_encoding_keeps_equal_terms_together(String sameness, Node a, Node b) {
        assertArrayEquals(normalizedEncoding(a), normalizedEncoding(b),
                          "Terms that are the same (" + sameness + ") must keep sharing a key");
    }

    static Stream<Arguments> goldenEncodings() {
        return Stream.of(
                Arguments.of(NodeFactory.createURI("http://example/thing"), "0100000014687474703a2f2f6578616d706c652f7468696e67"),
                Arguments.of(NodeFactory.createLiteralString("42"),
                             "0300000002343200000027687474703a2f2f7777772e77332e6f72672f323030312f584d4c536368656d6123737472696e670000000000000000"),
                Arguments.of(NodeFactory.createLiteralDT("42", XSDDatatype.XSDinteger),
                             "0300000002343200000028687474703a2f2f7777772e77332e6f72672f323030312f584d4c536368656d6123696e74656765720000000000000000"),
                Arguments.of(NodeFactory.createLiteralLang("text", "en"),
                             "03000000047465787400000035687474703a2f2f7777772e77332e6f72672f313939392f30322f32322d7264662d73796e7461782d6e73236c616e67537472696e6700000002656e00000000"),
                Arguments.of(NodeFactory.createLiteralDirLang("text", "ar", "rtl"),
                             "03000000047465787400000038687474703a2f2f7777772e77332e6f72672f313939392f30322f32322d7264662d73796e7461782d6e73236469724c616e67537472696e670000000261720000000372746c"));
    }

    /**
     * Pins the exact bytes. A change here, including one caused by a Jena upgrade, changes every key in every existing
     * store, so it must fail the build rather than ship. The plugin's copy of this test has the same expected values.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("goldenEncodings")
    void proposed_encoding_bytes_are_pinned(Node node, String expectedHex) {
        assertEquals(expectedHex, HexFormat.of().formatHex(normalizedEncoding(node)));
    }
}
