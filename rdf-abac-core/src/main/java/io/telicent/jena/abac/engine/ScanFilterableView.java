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

import io.telicent.smart.cache.storage.rdf.DatasetGraphFilteredUnionView;
import org.apache.jena.graph.Node;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.Quad;

import java.util.Collection;
import java.util.function.Predicate;

/**
 * A filtered view whose quad filter can be read back, so {@link ScanFilterQueryEngine} can apply the same filter inside
 * TDB2's index scan instead of over the view.
 * <p>
 * Behaves exactly as {@link DatasetGraphFilteredUnionView} for every other caller. The quad filter must enforce
 * everything the view hides: the scan engine relies on the filters alone, not on {@code visibleGraphs}, so a view that
 * hid data only through {@code visibleGraphs} would leak through the scan engine. Both providers in RDF-ABAC enforce
 * their policy in the quad filter.
 * </p>
 */
public class ScanFilterableView extends DatasetGraphFilteredUnionView {

    private final Predicate<Quad> quadFilter;

    /**
     * Creates a new filtered view
     *
     * @param dsg           Base dataset to filter
     * @param filter        Quad filter, or {@code null} for none
     * @param visibleGraphs Visible graphs for named graph access, union graph etc.
     */
    public ScanFilterableView(DatasetGraph dsg, Predicate<Quad> filter, Collection<Node> visibleGraphs) {
        super(dsg, filter, visibleGraphs);
        this.quadFilter = filter;
    }

    /**
     * The quad filter this view applies, or {@code null} if it applies none
     */
    public Predicate<Quad> getQuadFilter() {
        return quadFilter;
    }
}