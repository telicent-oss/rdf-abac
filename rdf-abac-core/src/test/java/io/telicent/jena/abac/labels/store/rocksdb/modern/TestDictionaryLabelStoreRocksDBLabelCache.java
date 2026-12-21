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

package io.telicent.jena.abac.labels.store.rocksdb.modern;

import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.StoreFmtByHash;
import io.telicent.jena.abac.labels.hashing.HasherUtil;
import org.apache.jena.query.TxnType;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.core.Transactional;
import org.apache.jena.sparql.sse.SSE;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Tests the label lookup cache's heap related behaviour: one {@link Label} instance per distinct label, and a
 * configurable size
 */
class TestDictionaryLabelStoreRocksDBLabelCache {

    private DictionaryLabelStoreRocksDB store;
    private Transactional transactional;
    private Path dbPath;

    @BeforeEach
    void setup() throws Exception {
        this.dbPath = Files.createTempDirectory("rocks-label-cache");
        this.store = new DictionaryLabelStoreRocksDB(this.dbPath.toFile(),
                                                     new StoreFmtByHash(HasherUtil.createXX128Hasher()));
        this.transactional = this.store.getTransactional();
    }

    @AfterEach
    void teardown() {
        this.store.close();
    }

    @Test
    void givenQuadsWithSameLabel_whenLoadedFromDatabase_thenCacheSharesOneLabelInstance() {
        // Given
        Quad first = SSE.parseQuad("(:g :s1 :p :o)");
        Quad second = SSE.parseQuad("(:g :s2 :p :o)");
        // Bulk writes in a transaction don't populate the cache, so both lookups below are database reads
        this.transactional.begin(TxnType.WRITE);
        this.store.addAll(List.of(first, second), Label.fromText("classification=S"));
        this.transactional.commit();

        // When
        Label firstLabel = this.store.labelForQuad(first);
        Label secondLabel = this.store.labelForQuad(second);

        // Then
        Assertions.assertEquals(Label.fromText("classification=S"), firstLabel);
        Assertions.assertSame(firstLabel, secondLabel);
    }

    @Test
    void givenEqualButDistinctLabelInstances_whenAddedSeparately_thenCacheSharesOneLabelInstance() {
        // Given
        Quad first = SSE.parseQuad("(:g :s1 :p :o)");
        Quad second = SSE.parseQuad("(:g :s2 :p :o)");
        Label one = Label.fromText("classification=O");
        Label other = Label.fromText("classification=O");
        Assertions.assertNotSame(one, other);

        // When
        this.store.add(first, one);
        this.store.add(second, other);

        // Then
        Assertions.assertSame(this.store.labelForQuad(first), this.store.labelForQuad(second));
    }

    @Test
    void givenSharedLabel_whenCallerModifiesExposedArrays_thenBothQuadsKeepTheirLabel() {
        Quad first = SSE.parseQuad("(:g :s1 :p :o)");
        Quad second = SSE.parseQuad("(:g :s2 :p :o)");
        byte[] input = "classification=S".getBytes(StandardCharsets.UTF_8);
        this.store.add(first, new Label(input, StandardCharsets.UTF_8));
        this.store.add(second, Label.fromText("classification=S"));
        Label shared = this.store.labelForQuad(first);
        Assertions.assertSame(shared, this.store.labelForQuad(second));

        input[input.length - 1] = 'O';
        byte[] getterBytes = shared.getData();
        getterBytes[getterBytes.length - 1] = 'O';
        byte[] recordBytes = shared.data();
        recordBytes[recordBytes.length - 1] = 'O';

        Assertions.assertEquals(Label.fromText("classification=S"), this.store.labelForQuad(first));
        Assertions.assertEquals(Label.fromText("classification=S"), this.store.labelForQuad(second));
        // A subsequent equal value must still find the canonical instance in the interner.
        Quad third = SSE.parseQuad("(:g :s3 :p :o)");
        this.store.add(third, Label.fromText("classification=S"));
        Assertions.assertSame(shared, this.store.labelForQuad(third));
    }

    @ParameterizedTest
    @CsvSource({
            "single, ISO-8859-1", "bulk, ISO-8859-1", "transactional-bulk, ISO-8859-1",
            "single, UTF-16LE", "bulk, UTF-16LE", "transactional-bulk, UTF-16LE"
    })
    void givenNonUtf8Label_whenWrittenAndStoreReopened_thenLabelTextAndEncodingArePreserved(
            String writeMode, String charsetName) throws Exception {
        Quad first = SSE.parseQuad("(:g :s1 :p :o)");
        Quad second = SSE.parseQuad("(:g :s2 :p :o)");
        Label label = Label.fromText("café", Charset.forName(charsetName));
        Label expected = Label.fromText("café");

        if ("transactional-bulk".equals(writeMode)) {
            this.transactional.begin(TxnType.WRITE);
        }
        if ("single".equals(writeMode)) {
            this.store.add(first, label);
            this.store.add(second, expected);
        } else {
            this.store.addAll(List.of(first, second), label);
        }
        if ("transactional-bulk".equals(writeMode)) {
            this.transactional.commit();
        }

        Assertions.assertEquals(expected, this.store.labelForQuad(first));
        Assertions.assertSame(this.store.labelForQuad(first), this.store.labelForQuad(second));

        this.store.close();
        this.store = new DictionaryLabelStoreRocksDB(this.dbPath.toFile(),
                                                     new StoreFmtByHash(HasherUtil.createXX128Hasher()));
        this.transactional = this.store.getTransactional();
        Assertions.assertEquals(expected, this.store.labelForQuad(first));
        Assertions.assertSame(this.store.labelForQuad(first), this.store.labelForQuad(second));
    }

    @Test
    void givenDifferentLabels_whenLoaded_thenEachQuadKeepsItsOwnLabel() {
        // Given
        Quad first = SSE.parseQuad("(:g :s1 :p :o)");
        Quad second = SSE.parseQuad("(:g :s2 :p :o)");
        this.store.add(first, Label.fromText("classification=O"));
        this.store.add(second, Label.fromText("classification=TS"));

        // When and Then
        Assertions.assertEquals(Label.fromText("classification=O"), this.store.labelForQuad(first));
        Assertions.assertEquals(Label.fromText("classification=TS"), this.store.labelForQuad(second));
        Assertions.assertNull(this.store.labelForQuad(SSE.parseQuad("(:g :unlabelled :p :o)")));
    }

    @Test
    void givenNoProperty_whenCreatingStore_thenDefaultCacheSizeIsUsed() {
        // Given and When (setup() created the store without the property)

        // Then
        Assertions.assertEquals(DictionaryLabelStoreRocksDB.DEFAULT_LABEL_CACHE_SIZE, this.store.labelCacheSize());
    }

    @Test
    void givenValidProperty_whenCreatingStore_thenConfiguredCacheSizeIsUsed() throws Exception {
        withProperty("250000", () -> Assertions.assertEquals(250_000,
                                                             DictionaryLabelStoreRocksDB.configuredLabelCacheSize()));
        withProperty(" 5 ", () -> {
            try (DictionaryLabelStoreRocksDB configured = new DictionaryLabelStoreRocksDB(
                    Files.createTempDirectory("rocks-label-cache-size").toFile(),
                    new StoreFmtByHash(HasherUtil.createXX128Hasher()))) {
                Assertions.assertEquals(5, configured.labelCacheSize());
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = { "0", "-1", "lots", "", "2.5" })
    void givenInvalidProperty_whenReadingCacheSize_thenDefaultIsUsed(String value) throws Exception {
        withProperty(value, () -> Assertions.assertEquals(DictionaryLabelStoreRocksDB.DEFAULT_LABEL_CACHE_SIZE,
                                                          DictionaryLabelStoreRocksDB.configuredLabelCacheSize()));
    }

    @Test
    void givenNonDefaultCharset_whenCreatingLabelFromText_thenCharsetIsUsedForBytes() {
        // Given
        String text = "café";

        // When
        Label label = Label.fromText(text, StandardCharsets.ISO_8859_1);

        // Then
        Assertions.assertEquals(4, label.getData().length);
        Assertions.assertEquals(text, label.getText());
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void withProperty(String value, ThrowingRunnable action) throws Exception {
        String property = DictionaryLabelStoreRocksDB.LABEL_CACHE_SIZE_PROPERTY;
        String previous = System.getProperty(property);
        try {
            System.setProperty(property, value);
            action.run();
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }
}
