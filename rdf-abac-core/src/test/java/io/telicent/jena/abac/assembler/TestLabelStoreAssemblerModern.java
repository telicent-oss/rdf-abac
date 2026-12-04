package io.telicent.jena.abac.assembler;

import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.jena.abac.labels.LabelsStore;
import io.telicent.jena.abac.labels.hashing.HasherUtil;
import io.telicent.jena.abac.labels.store.rocksdb.modern.DictionaryLabelStoreRocksDB;
import io.telicent.smart.cache.storage.BackupRestoreCapable;
import io.telicent.smart.cache.storage.CompactCapable;
import org.apache.commons.io.FileUtils;
import org.apache.jena.graph.Triple;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.sparql.sse.SSE;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.stream.Stream;

import static io.telicent.jena.abac.core.VocabAuthzDataset.*;
import static io.telicent.jena.abac.labels.Labels.closeLabelsStoreRocksDB;
import static io.telicent.jena.abac.labels.Labels.rocks;

class TestLabelStoreAssemblerModern {
    static File dbDirectory;
    Model model;
    LabelsStore store;

    @BeforeEach
    void setUpFiles() {
        model = ModelFactory.createDefaultModel();
        try {
            dbDirectory =
                    Files.createTempDirectory("tmp").toFile();
        } catch (IOException e) {
            throw new RuntimeException("Unable to create RocksDB label store", e);
        }
    }

    @AfterEach
    void tearDownFiles() {
        Labels.rocks.clear();
        closeLabelsStoreRocksDB(store);
        try {
            FileUtils.deleteDirectory(dbDirectory);
        } catch (IOException e) {
            // Ignored, we're creating a new temporary directory each time so don't care if we don't clean up this
            // directory fully
        }
    }

    private void verifyModernRocksDbUsed(LabelsStore store) {
        Assertions.assertInstanceOf(DictionaryLabelStoreRocksDB.class, store);
    }

    @Test
    void defaultConfigurationUsesDictionaryStore() throws Exception {
        store = LabelStoreAssembler.generateStore(dbDirectory, model.createResource("default"));
        verifyModernRocksDbUsed(store);
        Assertions.assertInstanceOf(BackupRestoreCapable.class, store);
        Assertions.assertInstanceOf(CompactCapable.class, store);
        Triple triple = SSE.parseTriple("(:s :p :o)");
        Label label = Label.fromText("test");
        store.add(triple, label);
        Assertions.assertEquals(label, store.labelForTriple(triple));
        var dataset=io.telicent.jena.abac.ABAC.authzDataset(
                org.apache.jena.sparql.core.DatasetGraphFactory.createTxnMem(),store,
                io.telicent.jena.abac.SysABAC.denyLabel,new io.telicent.jena.abac.core.AttributesStoreLocal());
        dataset.close();
        Assertions.assertFalse(rocks.containsValue(store), "Closed store must be evicted before another server opens it");
        store = LabelStoreAssembler.generateStore(dbDirectory, model.createResource("default"));
        Assertions.assertEquals(label, store.labelForTriple(triple));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = { "labelsStoreLegacy", "labelsStoreByString",
            "labelsStoreByHash", "labelsStoreByteBufferSize" })
    void ignoredConfigurationWarnsBeforeOpeningDatabase(String propertyName) throws Exception {
        java.util.List<String> warnings = new java.util.ArrayList<>();
        java.util.List<Boolean> databaseOpenWhenWarningLogged = new java.util.ArrayList<>();
        org.apache.logging.log4j.core.Logger logger =
                (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(Labels.class);
        org.apache.logging.log4j.core.appender.AbstractAppender appender =
                new org.apache.logging.log4j.core.appender.AbstractAppender("ignored-store-config", null,
                        org.apache.logging.log4j.core.layout.PatternLayout.createDefaultLayout(), false,
                        org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
                    @Override
                    public void append(org.apache.logging.log4j.core.LogEvent event) {
                        if (event.getLevel() == org.apache.logging.log4j.Level.WARN) {
                            warnings.add(event.getMessage().getFormattedMessage());
                            databaseOpenWhenWarningLogged.add(dbDirectory.toPath().resolve("CURRENT").toFile().exists());
                        }
                    }
                };
        org.apache.logging.log4j.Level previousLevel = logger.getLevel();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(org.apache.logging.log4j.Level.WARN);
        try {
            Resource resource = model.createResource("ignored_config");
            resource.addLiteral(model.createProperty(pLabelsStoreLegacy.getNameSpace() + propertyName), true);
            store = LabelStoreAssembler.generateStore(dbDirectory, resource);
            verifyModernRocksDbUsed(store);
            Assertions.assertFalse(databaseOpenWhenWarningLogged.isEmpty());
            Assertions.assertTrue(databaseOpenWhenWarningLogged.stream().noneMatch(Boolean::booleanValue),
                    "Configuration warnings must be logged before the database opens");
            Assertions.assertTrue(warnings.stream().anyMatch(message -> message.contains(propertyName)
                    && message.contains("ignored") && message.contains("migrate") && message.contains("back up")));
        } finally {
            logger.setLevel(previousLevel);
            logger.removeAppender(appender);
            appender.stop();
        }
    }

    static Stream<String> hashNames() {
        return HasherUtil.hasherMap.keySet().stream();
    }

    @ParameterizedTest
    @MethodSource("hashNames")
    void configuredHashSupportsPersistentLabels(String hashName) throws Exception {
        Resource resource = model.createResource("configured_hash");
        resource.addLiteral(pLabelsStoreByHashFunction, hashName);
        store = LabelStoreAssembler.generateStore(dbDirectory, resource);
        verifyModernRocksDbUsed(store);
        Triple triple = SSE.parseTriple("(:s :p :o)");
        Label label = Label.fromText("test");
        store.add(triple, label);
        store.close();
        rocks.clear();
        store = LabelStoreAssembler.generateStore(dbDirectory, resource);
        Assertions.assertEquals(label, store.labelForTriple(triple));
    }

    /**
     * Provides different combinations of hash function names to verify that if we create a store with one hash
     * function, then try to reopen it with another, we successfully detect that a different hash function is in use and
     * refuse to proceed.
     * <p>
     * Note some combinations are intentionally two different lengths of hash within the same family.  This explores a
     * problem discovered during testing that previously we "named" our hash functions based on the implementation class
     * name.  For some hashes within the same family this was actually identical so we couldn't use this as a reliable
     * unique identifier.  As of {@code 3.0.0} we instead use the name constants as the names for the hashes, rather
     * than their implementation classes, to avoid this problem.
     * </p>
     *
     * @return Various hash combinations
     */
    static Stream<Arguments> hashCombinations() {
        return Stream.of(Arguments.of(HasherUtil.XX_128, HasherUtil.XX_64),
                         Arguments.of(HasherUtil.XX_64, HasherUtil.CITY_64),
                         Arguments.of(HasherUtil.WY_3, HasherUtil.SIP_24),
                         Arguments.of(HasherUtil.MURMUR_64, HasherUtil.MURMUR_128));
    }

    @ParameterizedTest(name = "Store Format Verification (Correct = {0}, Incorrect = {1})")
    @SuppressWarnings("resource")
    @MethodSource("hashCombinations")
    void test_generateStore_withOneHash_reloadingWithAnotherHash_fails(String correct, String incorrect) throws
            Exception {
        // given
        Resource r = model.createResource("correct_hash");
        r.addLiteral(pLabelsStoreByHash, true);
        r.addLiteral(pLabelsStoreByHashFunction, correct);
        Resource r2 = model.createResource("incorrect_hash");
        r2.addLiteral(pLabelsStoreByHash, true);
        r2.addLiteral(pLabelsStoreByHashFunction, incorrect);

        // when
        store = LabelStoreAssembler.generateStore(dbDirectory, r);
        verifyModernRocksDbUsed(store);
        store.close();

        // then
        rocks.clear();
        Assertions.assertThrows(IllegalStateException.class, () -> LabelStoreAssembler.generateStore(dbDirectory, r2));
    }
}
