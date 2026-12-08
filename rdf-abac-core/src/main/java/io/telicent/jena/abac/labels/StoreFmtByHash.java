package io.telicent.jena.abac.labels;

import io.telicent.jena.abac.labels.hashing.Hasher;
import org.apache.jena.atlas.lib.NotImplemented;
import org.apache.jena.graph.Node;
import org.apache.jena.riot.out.NodeFmtLib;
import org.apache.jena.tdb2.sys.NormalizeTermsTDB2;

import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 *
 * An id-based implementation of a storage format for {@code RocksDB}-based label stores.
 * <p>
 * Because it is using a hash to generate the ID, it is a one way process and so for processing Labels, we will use the
 * existing String parsing {@code parseStrings()}.
 */
@SuppressWarnings("deprecation")
public class StoreFmtByHash implements StoreFmt {

    private final Hasher hasher;

    public StoreFmtByHash(Hasher hasher) {
        this.hasher = Objects.requireNonNull(hasher, "Hasher cannot be null");
    }

    /**
     * Gets the hasher configured for the store format
     * @return Hasher
     */
    public final Hasher getHasher() {
        return this.hasher;
    }

    @Override
    public Encoder createEncoder() {
        return new HashEncoder(hasher);
    }

    @Override
    public Parser createParser() {
        return new OnlyStringParser();
    }

    /**
     * To aid with testing - provide a name
     *
     * @return a toString()
     */
    @Override
    public String toString() {
        return "StoreFmtByHash{hasher=" + hasher.toString() + "}";
    }

    static String encodeNodeAsString(Node node) {
        return switch (NodeType.of(node)) {
            case Any -> throw new LabelsException("Storing wildcards is no longer supported");
            case URI, Literal, Blank -> NodeFmtLib.strNT(NormalizeTermsTDB2.normalizeTDB2(node));
        };
    }

    public static class HashEncoder implements Encoder {
        public final Hasher hasher;

        public HashEncoder(Hasher hasher) {
            this.hasher = hasher;
        }

        @Override
        public Encoder formatSingleNode(ByteBuffer byteBuffer, Node node) {
            String stringRepresentation = encodeNodeAsString(node);
            byte[] byteRepresentation = hashInput(stringRepresentation);
            byteBuffer.put(byteRepresentation);
            return this;
        }

        @Override
        /*
         * This is only used to encode the labels themselves thus we will not hash it.
         * It needs to be a reversible action.
         */
        public Encoder formatLabels(ByteBuffer byteBuffer, List<Label> labels) {
            StoreFmt.formatLabels(byteBuffer, labels);
            return this;
        }

        private Encoder formatNodes(ByteBuffer byteBuffer, Node... nodes) {
            for (Node n : nodes) {
                formatSingleNode(byteBuffer, n);
            }
            return this;
        }

        @Override
        public Encoder formatTriple(ByteBuffer byteBuffer, Node subject, Node predicate, Node object) {
            return formatNodes(byteBuffer, subject, predicate, object);
        }

        @Override
        public Encoder formatLabel(ByteBuffer byteBuffer, Label label) {
            byteBuffer.put(hasher.hash(label.getData()));
            return this;
        }

        @Override
        public Encoder formatQuad(ByteBuffer byteBuffer, Node graph, Node subject,
                                  Node predicate, Node object) {
            return formatNodes(byteBuffer, graph, subject, predicate, object);
        }

        private byte[] hashInput(String input) {
            return hasher.hash(input);
        }
    }

    /**
     * This class will only ever parse Strings - since it's reversible; as the hashing functions used in encoding are
     * otherwise one-way only.
     */
    public static class OnlyStringParser implements Parser {

        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();

        @Override
        /* NO-OP */
        public Node parseSingleNode(ByteBuffer byteBuffer) {
            throw new NotImplemented();
        }

        @Override
        /* NO-OP */
        public Parser parseTriple(ByteBuffer byteBuffer, List<Node> spo) {
            throw new NotImplemented();
        }

        @Override
        public Parser parseLabels(ByteBuffer valueBuffer, Collection<Label> labels) {
            StoreFmt.parseLabels(valueBuffer, decoder, labels);
            return this;
        }

        @Override
        public Parser parseQuad(ByteBuffer byteBuffer, List<Node> gspo) {
            throw new NotImplemented();
        }

        @Override
        public Label parseLabel(ByteBuffer valueBuffer) {
            byte[] rawLabel = new byte[valueBuffer.limit()];
            valueBuffer.get(rawLabel);
            return new Label(rawLabel, StandardCharsets.UTF_8);
        }
    }
}