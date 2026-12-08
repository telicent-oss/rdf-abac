package io.telicent.jena.abac.rocks.modern;

import io.telicent.jena.abac.labels.*;
import io.telicent.jena.abac.labels.hashing.HasherUtil;
import io.telicent.jena.abac.labels.store.rocksdb.legacy.LegacyLabelsStoreRocksDB;
import io.telicent.jena.abac.labels.store.rocksdb.legacy.RocksDBHelper;
import io.telicent.jena.abac.labels.store.rocksdb.modern.DictionaryLabelStoreRocksDB;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.jena.graph.Triple;
import org.apache.jena.query.TxnType;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.sse.SSE;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.rocksdb.RocksDBException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

@SuppressWarnings("deprecation")
public class TestLabelStoreMigration {

    private static final Logger LOGGER = LoggerFactory.getLogger(TestLabelStoreMigration.class);

    private static final Quad q1 = SSE.parseQuad("(<urn:x-arq:DefaultGraph> :s :p 123)");
    private static final Quad q2 = SSE.parseQuad("(<urn:x-arq:DefaultGraph> :s :p 'test')");

    private static final Label l1 = Label.fromText("public");
    private static final Label l2 = Label.fromText("admin && employee");
    public static final String REAL_TEST_DATA = "src/test/files/labels/legacy-labels.zip";

    static Stream<Arguments> storeFormats() {
        return Stream.of(Arguments.of(new StoreFmtByString(), new StoreFmtByHash(HasherUtil.createMurmer128Hasher())),
                         Arguments.of(new StoreFmtByString(), new StoreFmtByHash(HasherUtil.createXX128Hasher())),
                         Arguments.of(new StoreFmtByHash(HasherUtil.createXX128Hasher()),
                                      new StoreFmtByHash(HasherUtil.createXX128Hasher())));
    }

    @ParameterizedTest
    @MethodSource("storeFormats")
    void givenPopulatedLegacyStore_whenOpeningWithModernStore_thenDataAutomaticallyMigrated(StoreFmt source,
                                                                                                   StoreFmt target) throws
            IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir, source,
                                                                                 null)) {
            legacyStore.getTransactional().begin(TxnType.WRITE);
            legacyStore.add(q1, l1);
            legacyStore.add(q2, l2);
            legacyStore.getTransactional().commit();
        }

        // When
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir, target)) {
            Assertions.assertNotNull(modernStore);

            // Then
            Assertions.assertEquals(l1, modernStore.labelForQuad(q1));
            Assertions.assertEquals(l2, modernStore.labelForQuad(q2));
        }
    }

    static Stream<Arguments> storeFormatsWithSizes() {
        return storeFormats().flatMap(fmts -> Arrays.stream(new int[] { 10, 100, 1_000, 10_000 })
                                                    .mapToObj(
                                                            size -> Arguments.of(fmts.get()[0], fmts.get()[1], size)));
    }

    @ParameterizedTest(name = "Legacy Data Migration (Source = {0}, Target = {1}, Data Size = {2})")
    @MethodSource("storeFormatsWithSizes")
    void givenRandomlyPopulatedLegacyStoreWithFullyRandomLabels_whenOpeningWithModernStore_thenDataAutomaticallyMigrated(
            StoreFmt source, StoreFmt target, int size) throws IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        List<Quad> quads = new ArrayList<>();
        List<Label> labels = new ArrayList<>();
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir, source,
                                                                                 null)) {
            populateLegacyStore(size, legacyStore,
                                () -> Label.fromText(RandomStringUtils.insecure().nextAlphabetic(50)), quads, labels);
        }
        long sizeBefore = FileUtils.sizeOfDirectory(dbDir);

        // When
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir, target)) {
            Assertions.assertNotNull(modernStore);

            // Then
            for (int i = 0; i < quads.size(); i++) {
                Quad q = quads.get(i);
                Label expected = labels.get(i);

                Assertions.assertEquals(expected, modernStore.labelForQuad(q), "Wrong label for quad " + i);
            }
        }
        long sizeAfter = FileUtils.sizeOfDirectory(dbDir);
        reportSizes(sizeBefore, sizeAfter);
    }

    @ParameterizedTest(name = "Legacy Data Migration (Source = {0}, Target = {1}, Data Size = {2})")
    @MethodSource("storeFormatsWithSizes")
    void givenRandomlyPopulatedLegacyStoreWithRepeatingLabels_whenOpeningWithModernStore_thenDataAutomaticallyMigrated(
            StoreFmt source, StoreFmt target, int size) throws IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        List<Quad> quads = new ArrayList<>();
        List<Label> labelPool = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            labelPool.add(Label.fromText(RandomStringUtils.insecure().nextAlphabetic(50)));
        }
        List<Label> labels = new ArrayList<>();
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir, source,
                                                                                 null)) {
            populateLegacyStore(size, legacyStore,
                                () -> labelPool.get(RandomUtils.insecure().randomInt(0, labelPool.size())), quads,
                                                    labels);
        }
        long sizeBefore = FileUtils.sizeOfDirectory(dbDir);

        // When
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir, target)) {
            Assertions.assertNotNull(modernStore);

            // Then
            for (int i = 0; i < quads.size(); i++) {
                Quad q = quads.get(i);
                Label expected = labels.get(i);

                Assertions.assertEquals(expected, modernStore.labelForQuad(q), "Wrong label for quad " + i);
            }
        }
        long sizeAfter = FileUtils.sizeOfDirectory(dbDir);
        reportSizes(sizeBefore, sizeAfter);
    }

    @ParameterizedTest(name = "Legacy Data Migration (Source = {0}, Target = {1}, Data Size = {2})")
    @MethodSource("storeFormatsWithSizes")
    void givenRandomlyPopulatedLegacyStoreWithSingleLabel_whenOpeningWithModernStore_thenDataAutomaticallyMigrated(
            StoreFmt source, StoreFmt target, int size) throws IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        List<Quad> quads = new ArrayList<>();
        Label label = Label.fromText(RandomStringUtils.insecure().nextAlphabetic(256));
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir, source,
                                                                                 null)) {
            populateLegacyStore(size, legacyStore, () -> label, quads, new ArrayList<>());
        }
        long sizeBefore = FileUtils.sizeOfDirectory(dbDir);

        // When
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir, target)) {
            Assertions.assertNotNull(modernStore);

            // Then
            for (int i = 0; i < quads.size(); i++) {
                Quad q = quads.get(i);
                Assertions.assertEquals(label, modernStore.labelForQuad(q), "Wrong label for quad " + i);
            }
        }
        long sizeAfter = FileUtils.sizeOfDirectory(dbDir);
        reportSizes(sizeBefore, sizeAfter);
    }

    @Test
    void givenCorruptedLegacyStoreInHashFormat_whenOpeningWithModernStore_thenDataMigrationFails() throws
            IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        try (LegacyCorrupter corrupter = new LegacyCorrupter(dbDir, 1_000, 8, 128, 25,
                                                             new StoreFmtByHash(HasherUtil.createXX128Hasher()))) {
            corrupter.close();
        }

        // When
        verifyMigrationFailsDueToCorruption(dbDir);
    }

    @Test
    void givenCorruptedLegacyStoreInStringFormat_whenOpeningWithModernStore_thenDataMigrationFails() throws
            IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        try (LegacyCorrupter corrupter = new LegacyCorrupter(dbDir, 100, 64, 1024, 25, new StoreFmtByString())) {
            corrupter.close();
        }

        verifyMigrationFailsDueToCorruption(dbDir);
    }

    private static void verifyMigrationFailsDueToCorruption(File dbDir) {
        // When
        IllegalStateException e = Assertions.assertThrows(IllegalStateException.class,
                                                         () -> openModernStoreExpectingMigrationFailure(dbDir));

        // Then
        Assertions.assertTrue(Strings.CI.contains(e.getMessage(), "too many keys were corrupt"));
    }

    private static void openModernStoreExpectingMigrationFailure(File dbDir) throws IOException, RocksDBException {
        try (DictionaryLabelStoreRocksDB modernStore =
                     new DictionaryLabelStoreRocksDB(dbDir, new StoreFmtByHash(HasherUtil.createXX128Hasher()))) {
            Assertions.fail("Legacy Migration should fail when store sufficiently corrupted");
        }
    }

    static Stream<Arguments> partiallyCorruptSizes() {
        return Stream.of(Arguments.of(10_000, 100, true),
                         Arguments.of(10_000, 500, true),
                         Arguments.of(10_000, 1_125, false),
                         Arguments.of(1_000, 1_000, false));
    }

    @ParameterizedTest
    @MethodSource("partiallyCorruptSizes")
    void givenPopulatedLegacyStoreWithSomeCorruptKeys_whenOpeningWithModernStore_thenDataAutomaticallyMigratedIfCorruptionThresholdNotExceeded(
            int totalKeys, int totalCorruptKeys, boolean expectSuccessfulMigration) throws
            IOException, RocksDBException {
        // Given
        File dbDir = Files.createTempDirectory("rocks").toFile();
        List<Quad> quads = new ArrayList<>();
        List<Label> labels = new ArrayList<>();
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir,
                                                                                 new StoreFmtByString(), null)) {
            populateLegacyStore(totalKeys, legacyStore,
                                () -> Label.fromText(RandomStringUtils.insecure().nextAlphabetic(50)), quads, labels);
        }
        // NB - This adds some corrupt keys into the database
        try (LegacyCorrupter corrupter = new LegacyCorrupter(dbDir, totalCorruptKeys)) {
            corrupter.close();
        }

        long sizeBefore = FileUtils.sizeOfDirectory(dbDir);

        // When
        if (expectSuccessfulMigration) {
            migrateAndValidate(dbDir, quads, labels, sizeBefore);
        } else {
            verifyMigrationFailsDueToCorruption(dbDir);
        }
    }

    private static void populateLegacyStore(int totalKeys, LegacyLabelsStoreRocksDB legacyStore,
                                            Supplier<Label> labelGenerator, List<Quad> quads,
                                            List<Label> labels) {
        legacyStore.getTransactional().begin(TxnType.WRITE);
        for (int i = 1; i <= totalKeys; i++) {
            Quad q = SSE.parseQuad(("(<urn:x-arq:DefaultGraph> :s :p" + RandomUtils.insecure().randomInt(1, 10) + " '" + i + "')"));
            quads.add(q);
            Label l = labelGenerator.get();
            labels.add(l);
            legacyStore.add(q, l);
        }
        legacyStore.getTransactional().commit();
    }

    private static void migrateAndValidate(File dbDir, List<Quad> quads, List<Label> labels, long sizeBefore) throws
            RocksDBException, IOException {
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir, new StoreFmtByHash(
                HasherUtil.createXX128Hasher()))) {
            Assertions.assertNotNull(modernStore);

            // Then
            for (int i = 0; i < quads.size(); i++) {
                Quad q = quads.get(i);
                Label expected = labels.get(i);

                Assertions.assertEquals(expected, modernStore.labelForQuad(q), "Wrong label for quad " + i);
            }
        }
        long sizeAfter = FileUtils.sizeOfDirectory(dbDir);
        reportSizes(sizeBefore, sizeAfter);
    }

    static void reportSizes(long sizeBefore, long sizeAfter) {
        System.out.format("Legacy Store size: %,d bytes%n", sizeBefore);
        System.out.format("Modern Store size: %,d bytes%n", sizeAfter);
        System.out.format("Size Difference: %,d bytes%n", sizeAfter - sizeBefore);
    }

    @Test
    void givenRealLegacyStore_whenOpeningWithModernStore_thenDataAutomaticallyMigrated() throws IOException,
            RocksDBException {
        // Given
        Path backupDir = Files.createTempDirectory("rocks-backup");
        Path dbDir = Files.createTempDirectory("rocks");
        unpackZippedData(REAL_TEST_DATA, backupDir, "ontology");
        try (LegacyLabelsStoreRocksDB legacyStore = new LegacyLabelsStoreRocksDB(new RocksDBHelper(), dbDir.toFile(),
                                                                                 new StoreFmtByString(), null)) {
            legacyStore.restore(backupDir.toFile().getAbsolutePath());
            Assertions.assertFalse(legacyStore.isEmpty());
        }
        long sizeBefore = FileUtils.sizeOfDirectory(dbDir.toFile());

        // When
        try (DictionaryLabelStoreRocksDB modernStore = new DictionaryLabelStoreRocksDB(dbDir.toFile(),
                                                                                       new StoreFmtByHash(
                                                                                               HasherUtil.createXX128Hasher()))) {
            // Then
            Assertions.assertFalse(modernStore.isEmpty());
        }
        long sizeAfter = FileUtils.sizeOfDirectory(dbDir.toFile());
        reportSizes(sizeBefore, sizeAfter);
    }

    /**
     * Unzips a backup archive from a real store
     *
     * @param testDataArchive Test data archive, a backup ZIP file taken from Smart Cache Graph
     * @param unpackDir       Directory to unpack into
     * @param dataset         Dataset to filter for i.e. only the labels backup from this dataset will be unpacked to
     *                        the unpack directory
     * @throws IOException Thrown if the data cannot be unzipped
     */
    static void unpackZippedData(String testDataArchive, Path unpackDir, String dataset) throws IOException {
        int unpacked = 0;
        LOGGER.info("Unpacking {} dataset from ZIP archive {} with size {} bytes", dataset, testDataArchive,
                    String.format("%,d", new File(testDataArchive).length()));
        try (ArchiveInputStream<ZipArchiveEntry> i = new ZipArchiveInputStream(new FileInputStream(testDataArchive))) {
            ZipArchiveEntry entry = null;
            while ((entry = i.getNextEntry()) != null) {
                if (!i.canReadEntryData(entry)) {
                    // log something?
                    continue;
                }
                if (!StringUtils.contains(entry.getName(), "/labels")) {
                    continue;
                }
                File f = entry.resolveIn(unpackDir).toFile();
                if (StringUtils.contains(f.getAbsolutePath(), "/" + dataset + "/labels")) {
                    f = new File(f.getAbsolutePath().replace("/" + dataset + "/labels", ""));
                }
                if (entry.isDirectory()) {
                    if (!f.isDirectory() && !f.mkdirs()) {
                        throw new IOException("failed to create directory " + f);
                    }
                } else {
                    File parent = f.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("failed to create directory " + parent);
                    }
                    try (OutputStream o = Files.newOutputStream(f.toPath())) {
                        IOUtils.copy(i, o);
                        unpacked++;
                    }
                }
            }
        }
        LOGGER.info("Completing unpacking {} dataset from ZIP archive {} with {} files unpacked", dataset,
                    testDataArchive, unpacked);
        Assertions.assertTrue(unpacked > 0, "No files unpacked from test data, was dataset name correct?");
    }
}
