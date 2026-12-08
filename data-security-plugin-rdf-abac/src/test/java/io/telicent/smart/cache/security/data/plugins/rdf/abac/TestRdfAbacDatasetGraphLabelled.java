/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package io.telicent.smart.cache.security.data.plugins.rdf.abac;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.SysABAC;
import io.telicent.jena.abac.attributes.syntax.AEX;
import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.core.VocabAuthz;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.smart.cache.storage.rdf.DatasetGraphLabelled;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.system.Txn;
import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

public class TestRdfAbacDatasetGraphLabelled {

    private static final Quad QUAD = Quad.create(NodeFactory.createURI("http://example.org/g"),
                                                 NodeFactory.createURI("http://example.org/s"),
                                                 NodeFactory.createURI("http://example.org/p"),
                                                 NodeFactory.createLiteralString("o"));

    private DatasetGraphABAC abac;
    private DatasetGraphLabelled labelled;

    @BeforeMethod
    public void setup() {
        this.abac = ABAC.authzDataset(DatasetGraphFactory.createTxnMem(), AEX.strALLOW, Labels.createLabelsStoreMem(),
                                      SysABAC.denyLabel, new AttributesStoreLocal());
        this.labelled = this.abac;
    }

    @Test
    public void givenLabelledDataset_whenInspecting_thenRdfAbacDetails() {
        Assert.assertEquals(this.labelled.labelsGraphName(), VocabAuthz.graphForLabels);
    }

    @Test
    public void givenLabelledDataset_whenAddingLabels_thenStoredInSameTransactionAsData() {
        // Given
        final byte[] labels = "clearance=O".getBytes(StandardCharsets.UTF_8);

        // When
        Txn.executeWrite(this.labelled, () -> {
            this.labelled.add(QUAD);
            this.labelled.addLabels(List.of(QUAD), labels);
        });

        // Then
        Assert.assertTrue(Txn.calculateRead(this.abac, () -> this.abac.contains(QUAD)));
        Assert.assertEquals(Txn.calculateRead(this.abac, () -> this.abac.labelForQuad(QUAD)),
                            "clearance=O".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void givenLabelledDataset_whenAddingLabelsGraph_thenFineGrainedLabelsStored() {
        // Given
        final Graph graph = RDFParser.fromString("""
                                                         PREFIX authz: <http://telicent.io/security#>
                                                         [] authz:pattern '<http://example.org/s> <http://example.org/p> "o"' ;
                                                            authz:label 'clearance=S' .
                                                         """, Lang.TTL).toGraph();

        // When
        Txn.executeWrite(this.labelled, () -> this.labelled.addLabelsGraph(graph));

        // Then
        final Quad expected =
                Quad.create(Quad.defaultGraphIRI, QUAD.getSubject(), QUAD.getPredicate(), QUAD.getObject());
        Assert.assertEquals(Txn.calculateRead(this.abac, () -> this.abac.labelForQuad(expected)),
                            "clearance=S".getBytes(StandardCharsets.UTF_8));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullQuads_whenAddingLabels_thenNPE() {
        this.labelled.addLabels(null, "a=b".getBytes(StandardCharsets.UTF_8));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullLabels_whenAddingLabels_thenNPE() {
        this.labelled.addLabels(List.of(QUAD), null);
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullGraph_whenAddingLabelsGraph_thenNPE() {
        this.labelled.addLabelsGraph(null);
    }

    @Test
    public void givenInMemoryLabelsStore_whenGettingLabelsStore_thenEmpty() {
        Assert.assertTrue(this.labelled.labelsStore().isEmpty());
    }

    @Test
    public void givenLabelledQuad_whenRemovingLabels_thenLabelCleared() {
        // Given
        final byte[] labels = "clearance=O".getBytes(StandardCharsets.UTF_8);
        Txn.executeWrite(this.labelled, () -> {
            this.labelled.add(QUAD);
            this.labelled.addLabels(List.of(QUAD), labels);
        });
        Assert.assertNotNull(Txn.calculateRead(this.abac, () -> this.abac.labelForQuad(QUAD)));

        // When
        Txn.executeWrite(this.labelled, () -> {
            this.labelled.removeLabels(QUAD);
        });

        // Then
        Assert.assertNull(Txn.calculateRead(this.abac, () -> this.abac.labelForQuad(QUAD)));
    }

    @Test(expectedExceptions = NullPointerException.class)
    public void givenNullQuad_whenRemovingLabels_thenNPE() throws Exception {
        this.labelled.removeLabels(null);
    }

    @Test
    public void givenInMemoryLabelsStore_whenGettingMetrics_thenNoMetrics() {
        Assert.assertTrue(this.labelled.labelsMetrics().isEmpty());
    }

    @Test
    public void givenMetricConstants_whenComparedToRdfAbac_thenIdentical() {
        Assert.assertEquals(DatasetGraphLabelled.METRIC_LABEL_ADD_ATTEMPTS,
                            io.telicent.jena.abac.labels.LabelsStore.METRIC_LABEL_ADD_ATTEMPTS);
        Assert.assertEquals(DatasetGraphLabelled.METRIC_LABEL_CACHE_NO_OPS,
                            io.telicent.jena.abac.labels.LabelsStore.METRIC_LABEL_CACHE_NO_OPS);
        Assert.assertEquals(DatasetGraphLabelled.METRIC_LABEL_WRITES,
                            io.telicent.jena.abac.labels.LabelsStore.METRIC_LABEL_WRITES);
    }
}
