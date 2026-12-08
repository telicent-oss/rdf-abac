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

package io.telicent.jena.abac.rocks;

import io.telicent.jena.abac.ABACTests;
import io.telicent.jena.abac.AbstractTestLabelsStore;
import io.telicent.jena.abac.labels.*;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Triple;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.sparql.core.Quad;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.apache.jena.sparql.sse.SSE.parseTriple;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Test storing labels, parameterized for LabelsStoreRocksDB.
 * This test suite has tests for both modes of RocksDB (merge and overwrite).
 * <p>
 * See {@link AbstractTestLabelsStore} for the general contract for a labels store.
 * <p>
 * See {@link AbstractTestLabelMatchRocks} for matching labels more generally.s
 */
@SuppressWarnings("deprecation")
public abstract class AbstractTestLegacyLabelsStoreRocksDB {

    protected static final Triple triple1 = parseTriple("(:s :p 123)");
    protected static final Quad quad1 = Quad.create(Quad.defaultGraphIRI, triple1);
    protected static final Triple triple2 = parseTriple("(:s :p 'xyz')");
    protected static final Quad quad2 = Quad.create(Quad.defaultGraphIRI, triple2);

    protected abstract LabelsStore createLabelsStore(StoreFmt storeFmt);

    protected abstract LabelsStore createLabelsStore(StoreFmt storeFmt, Graph graph);

    protected void deleteLabelsStore(){
    }

    protected void closeLabelsStore(){
        Labels.closeLabelsStoreRocksDB(store);
        Labels.rocks.clear();
        store = null;
    }

    static Stream<Arguments> provideStorageFormat() {
        return Stream.of(Arguments.of((Object) null));
    }

    protected LabelsStore store;

    @AfterEach
    public void close() {
        // RocksDB may flush metadata during close, so keep its files until it has closed.
        closeLabelsStore();
        deleteLabelsStore();
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void givenEmptyLabelsStore_whenQueryingForLabel_thenNull(StoreFmt storeFmt) {
        // Given
        store = createLabelsStore(storeFmt);

        // When
        Label x = store.labelForQuad(quad1);

        // Then
        assertNull(x);
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void givenLabelsStore_whenAddingLabel_thenQueryingForLabelReturnsIt(StoreFmt storeFmt) {
        // Given
        store = createLabelsStore(storeFmt);

        // When
        store.add(quad1, Label.fromText("triplelabel"));

        // Then
        verifyLabelled(quad1, "triplelabel");
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void givenLabelsStore_whenAddingMultipleLabels_thenMostRecentlyStoredLabelReturned(StoreFmt storeFmt) {
        // Given
        store = createLabelsStore(storeFmt);

        // When
        store.add(quad1, Label.fromText("label-1"));
        store.add(quad1, Label.fromText("label-2"));

        // Then
        verifyLabelled(quad1, "label-2");
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void givenLabelsStore_whenAddingLabelsForMultipleQuads_thenEachLabelStored(StoreFmt storeFmt) {
        // Given
        store = createLabelsStore(storeFmt);

        // When
        store.add(quad1, Label.fromText("label-1"));
        store.add(quad2, Label.fromText("label-2"));

        // Then
        verifyLabelled(quad1, "label-1");
        verifyLabelled(quad2, "label-2");
    }

    private void verifyLabelled(Quad quad, String expectedLabel) {
        Label x = store.labelForQuad(quad);
        assertEquals(Label.fromText(expectedLabel), x);
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labels_add_bad_labels_graph( StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        String gs = """
            PREFIX : <http://example>
            PREFIX authz: <http://telicent.io/security#>
            [ authz:pattern 'jibberish' ;  authz:label "allowed" ] .
            """;
        Graph addition = RDFParser.fromString(gs, Lang.TTL).toGraph();

        ABACTests.loggerAtLevel(Labels.LOG, "FATAL",
                                () -> assertThrows(LabelsException.class, () -> addInvalidLabelsGraph(addition)));
    }

    private void addInvalidLabelsGraph(Graph addition) {
        store.addGraph(addition);
        store.labelForQuad(quad1);
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labels_add_same_triple_different_label( StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        Label x = store.labelForQuad(quad1);
        assertNull(x, "Labels aready exist");
        store.add(quad1, Label.fromText("label-1"));
        store.add(quad1, Label.fromText("label-2"));
        Label labels = store.labelForQuad(quad1);
        assertEquals(Label.fromText("label-2"), labels);

    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labels_add_same_triple_same_label( StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        store.add(quad1, Label.fromText("TheLabel"));
        store.add(quad1, Label.fromText("TheLabel"));
        Label labels = store.labelForQuad(quad1);
        assertEquals(Label.fromText("TheLabel"), labels);
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labelsStore_remove_basic(StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        store.add(quad1, Label.fromText("label-1"));
        assertNotNull(store.labelForQuad(quad1));
        store.remove(quad1);
        assertNull(store.labelForQuad(quad1));
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labelsStore_remove_nonexistent(StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        assertDoesNotThrow(() -> store.remove(quad1));
        assertNull(store.labelForQuad(quad1));
    }

    @ParameterizedTest(name = "{index}: Store = {0}")
    @MethodSource("provideStorageFormat")
    public void labelsStore_remove_one_of_multiple(StoreFmt storeFmt) {
        store = createLabelsStore(storeFmt);
        store.add(quad1, Label.fromText("label-1"));
        store.add(quad2, Label.fromText("label-2"));
        store.remove(quad1);
        assertNull(store.labelForQuad(quad1));
        assertEquals(Label.fromText("label-2"), store.labelForQuad(quad2));
    }

}
