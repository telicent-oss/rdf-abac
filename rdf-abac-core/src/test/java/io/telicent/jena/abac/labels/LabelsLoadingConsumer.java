package io.telicent.jena.abac.labels;

import io.telicent.jena.abac.SysABAC;
import io.telicent.platform.play.MessageRequest;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.RDFLanguages;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.sparql.core.Quad;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Helper functional consumer that knows how to consume messages containing a graph,
 * and add the quads of the graph as (triple, label) to a label store.
 * <p>
 * Used by bulk loading of labelstore tests
 */
public class LabelsLoadingConsumer {

    protected static Logger LOG = LoggerFactory.getLogger(LabelsLoadingConsumer.class);

    static long count;

    public interface LabelHandler {
        void onAdd(Quad quad, Label securityLabel);
    }

    /**
     * Base consumer which generates SPO, S'PO, S''PO... in the label store
     * Shared with some other tests
     *
     * @param messageRequest the message we consume to generate entries in the label store
     * @return Void - so nothing
     */
    public static Void consume(final LabelsStore labelsStore, final MessageRequest messageRequest, final LabelHandler labelHandler) {

        count += 1;
        if (count % 1000 == 0) {
            LOG.debug("bulk load consumed {} files", count);
        }

        var headers = messageRequest.getHeaders();
        assertThat(headers).containsKey(SysABAC.hSecurityLabel);
        var securityLabel = headers.get(SysABAC.hSecurityLabel);
        var dataSet = RDFParser.create().lang(RDFLanguages.TURTLE).source(messageRequest.getBody()).toDataset();

        labelsStore.getTransactional().executeWrite(() -> {
            for (Iterator<Quad> it = dataSet.asDatasetGraph().find(); it.hasNext(); ) {
                Quad quad = it.next();
                labelsStore.add(quad, Label.fromText(securityLabel));
                if (labelHandler != null) {
                    labelHandler.onAdd(quad, Label.fromText(securityLabel));
                }
            }
        });

        return null;
    }

    public static Void consume(final LabelsStore labelsStore, final MessageRequest messageRequest) {

        return consume(labelsStore, messageRequest, null);
    }

    public static Label labelsForTriple(final LabelsStore labelsStore, final String line) {
        var is = new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
        var dataSet = RDFParser.create().lang(RDFLanguages.TURTLE).source(is).toDataset();

        Iterator<Quad> it = dataSet.asDatasetGraph().find();
        Quad quad = it.next();
        return labelsStore.labelForQuad(quad);
    }

    public static void addLabelsForTriple(final LabelsStore labelsStore, final String line, final Label label) {
        var is = new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8));
        var dataSet = RDFParser.create().lang(RDFLanguages.TURTLE).source(is).toDataset();

        Iterator<Quad> it = dataSet.asDatasetGraph().find();
        Quad quad = it.next();
        labelsStore.add(quad, label);
    }

}
