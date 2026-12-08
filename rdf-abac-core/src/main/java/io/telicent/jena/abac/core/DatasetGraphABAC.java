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

package io.telicent.jena.abac.core;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AE;
import io.telicent.jena.abac.DatasetFilterProvider;
import io.telicent.jena.abac.attributes.AttributeExpr;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.LabelsStore;
import io.telicent.smart.cache.storage.rdf.DatasetGraphLabelled;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Node;
import org.apache.jena.query.ReadWrite;
import org.apache.jena.query.TxnType;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

@SuppressWarnings({ "java:S1185", "java:S125", "java:S4507" })
public class DatasetGraphABAC extends DatasetGraphWrapper implements DatasetGraphLabelled {
    // Attribute expression used to determine whether access is allowed.
    // Failing this test, the request is returns with 403 (Forbidden)
    // This may be null, meaning "no test applied".
    private final String accessAttributesStr;
    private final AttributeExpr accessAttributesExpr;
    private final LabelsStore labelsStore;
    // Default for when the labels store has no labels for a triple.
    // Can be null for system-wide policy (which is deny).
    private final Label defaultLabel;
    private final AttributesStore attributesStore;
    // Optional dataset  override of the global DatasetFilterProvider.
    private DatasetFilterProvider filterProvider = null;

    /**
     * API: use {@link ABAC#authzDataset}
     */
    public DatasetGraphABAC(DatasetGraph base, String accessAttributes,
                            LabelsStore labelsStore, Label datasetDefaultLabel,
                            AttributesStore attributesStore) {
        super(base);
        this.accessAttributesStr = accessAttributes;
        this.accessAttributesExpr = AE.parseExpr(accessAttributesStr);
        this.labelsStore = labelsStore;
        this.defaultLabel = datasetDefaultLabel;
        this.attributesStore = attributesStore;
    }

    /**
     * Return the per-dataset Dataset Filter Provider override, if any.
     */
    public DatasetFilterProvider getFilterProvider() {
        return filterProvider;
    }

    /**
     * Set Dataset Filter Provider override for a dataset.
     *
     * @param provider The provider to install or, if null, to clear.
     */
    public void setFilterProvider(DatasetFilterProvider provider) {
        this.filterProvider = provider;
    }

    /**
     * Get {@link DatasetGraph} being protected
     */
    public DatasetGraph getData() {
        // Note: DatasetGraphWrapper
        // getBase - recursively unwraps DSG wrapper
        // getWrapped - undoes one level of wrapping, and it is the same as protected get().
        // Give the operation a meaningful name for DatasetGraphABAC
        return get();
    }

    /**
     * Gets the RDF-ABAC labels store
     *
     * @return RDF-ABAC labels store
     * @see #labelsStore()
     */
    public LabelsStore getLabelsStore() {
        return labelsStore;
    }

    public AttributeExpr getAccessAttributes() {
        return accessAttributesExpr;
    }

    public Label getDefaultLabel() {
        return defaultLabel;
    }

    @Override
    public Node labelsGraphName() {
        return VocabAuthz.graphForLabels;
    }

    @Override
    public void addLabels(Collection<Quad> quads, byte[] labels) {
        Objects.requireNonNull(quads, "Quads to label cannot be null");
        Objects.requireNonNull(labels, "Labels cannot be null");
        this.labelsStore.addAll(quads, new Label(labels, StandardCharsets.UTF_8));
    }

    @Override
    public void addLabelsGraph(Graph labels) {
        this.labelsStore.addGraph(labels);
    }

    @Override
    public void removeLabels(Quad quad) {
        this.labelsStore.remove(quad);
    }

    @Override
    public byte[] labelForQuad(Quad quad) {
        Label label = this.labelsStore.labelForQuad(quad);
        return label != null ? label.data() : null;
    }

    @Override
    public byte[] defaultLabel() {
        return this.defaultLabel.data();
    }

    public Optional<io.telicent.smart.cache.storage.labels.LabelsStore> labelsStore() {
        if (this.labelsStore instanceof io.telicent.smart.cache.storage.labels.LabelsStore coreLabelsStore) {
            return Optional.of(coreLabelsStore);
        }
        return Optional.empty();
    }

    @Override
    public void close() {
        super.close();
        try {
            labelsStore.close();
        } catch (Exception e) {

        }
    }

    /**
     * Return the attribute store for this dataset.
     */
    public AttributesStore attributesStore() {
        return attributesStore;
    }

    /**
     * Return the function for getting the user's attributes for this dataset.
     */
    public AttributesForUser attributesForUser() {
        return attributesStore::attributes;
    }

    // Propagate transactions to the labels store.

    private Transactional getOther() {
        return labelsStore.getTransactional();
    }

    @Override
    public void begin() {
        getOther().begin();
        super.begin();
    }

    @Override
    public ReadWrite transactionMode() {
        getOther().transactionMode();
        return super.transactionMode();
    }

    @Override
    public TxnType transactionType() {
        getOther().transactionType();
        return super.transactionType();
    }

    @Override
    public void begin(TxnType type) {
        // Do begin, then call the other so that "other" is inside the transaction.
        super.begin(type);
        getOther().begin(type);
    }

    @Override
    public void begin(ReadWrite readWrite) {
        super.begin(readWrite);
        getOther().begin(readWrite);
    }

    @Override
    public boolean promote() {
        boolean b = super.promote();
        if (b) {
            getOther().promote();
        }
        return b;
    }

    @Override
    public boolean promote(Promote type) {
        boolean b = super.promote(type);
        if (b) {
            getOther().promote(type);
        }
        return b;
    }

    @Override
    public void commit() {
        getOther().commit();
        super.commit();
    }

    @Override
    public void abort() {
        getOther().abort();
        super.abort();
    }

    @Override
    public void end() {
        getOther().end();
        super.end();
    }

    @Override
    public boolean isInTransaction() {
        getOther().isInTransaction();
        return super.isInTransaction();
    }

}
