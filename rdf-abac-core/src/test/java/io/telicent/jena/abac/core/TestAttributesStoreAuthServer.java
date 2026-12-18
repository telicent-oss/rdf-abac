package io.telicent.jena.abac.core;

import io.telicent.jena.abac.AE;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.attributes.Attribute;
import io.telicent.jena.abac.attributes.ValueTerm;
import org.apache.jena.graph.Graph;
import org.apache.jena.riot.RDFDataMgr;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TestAttributesStoreAuthServer {

    private final String uid = "id-" + System.nanoTime();
    private final String uname = "user-" + System.nanoTime();

    private Path tmpTurtle;

    private HttpClient mockHttpClient;
    private HttpResponse mockHttpResponse;

    @BeforeEach
    void setUp() throws IOException {
        tmpTurtle = Files.createTempFile("abac-hierarchies-", ".ttl");
        Files.writeString(tmpTurtle, "");
        assertTrue(Files.exists(tmpTurtle));
        // Sanity: can load empty graph
        Graph g = RDFDataMgr.loadGraph(tmpTurtle.toAbsolutePath().toString());
        assertNotNull(g);
        mockHttpClient = mock(HttpClient.class);
        mockHttpResponse = mock(HttpResponse.class);
    }

    @AfterEach
    void cleanup() throws IOException {
        if (tmpTurtle != null) {
            Files.deleteIfExists(tmpTurtle);
        }

        // Reset caches to avoid test isolation issues
        AttributesStoreAuthServer.resetCaches();
    }

    @Nested
    @DisplayName("Static caches")
    class StaticCaches {

        @Test
        @DisplayName("addIdAndUserName + getCachedUsername")
        void idUserCache() {
            assertNull(AttributesStoreAuthServer.getCachedUsername(uid));
            AttributesStoreAuthServer.addIdAndUserName(uid, uname);
            assertEquals(uname, AttributesStoreAuthServer.getCachedUsername(uid));
        }

        @Test
        @DisplayName("addIdAndAttributes + getCachedAttributes keeps users with the same username apart")
        void idAttributesCache() {
            AttributeValueSet a = AttributeValueSet.of("dept=a");
            AttributeValueSet b = AttributeValueSet.of("dept=b");
            assertNull(AttributesStoreAuthServer.getCachedAttributes("token-a"));
            AttributesStoreAuthServer.addIdAndUserName("token-a", "sam");
            AttributesStoreAuthServer.addIdAndUserName("token-b", "sam");
            AttributesStoreAuthServer.addIdAndAttributes("token-a", a);
            AttributesStoreAuthServer.addIdAndAttributes("token-b", b);
            assertEquals(a, AttributesStoreAuthServer.getCachedAttributes("token-a"));
            assertEquals(b, AttributesStoreAuthServer.getCachedAttributes("token-b"));
            // Nothing is published under the shared username
            assertNull(new AttributesStoreAuthServer(null, null).attributes("sam"));
        }

        @Test
        @DisplayName("Attributes come from the request for the auth server store only")
        void attributesFromRequest() {
            AttributesStoreAuthServer authServer = new AttributesStoreAuthServer(null, null);
            AttributesStoreLocal local = new AttributesStoreLocal();
            assertTrue(authServer.attributesFromRequest());
            assertFalse(local.attributesFromRequest());
            assertTrue(new AttributeStoreCache(authServer, java.time.Duration.ofMinutes(1), java.time.Duration.ofMinutes(1))
                               .attributesFromRequest());
            assertFalse(new AttributeStoreCache(local, java.time.Duration.ofMinutes(1), java.time.Duration.ofMinutes(1))
                                .attributesFromRequest());
        }

        @Test
        @DisplayName("addUserNameAndAttributes + attributes() + users()")
        void userAttributesCache() {
            AttributeValueSet avs = AttributeValueSet.of("role=admin", "clearance=TS");
            AttributesStoreAuthServer.addUserNameAndAttributes(uname, avs);

            AttributesStoreAuthServer store = new AttributesStoreAuthServer(null, null);
            assertEquals(avs, store.attributes(uname));

            Set<String> users = store.users();
            assertTrue(users.contains(uname));
        }
    }

    @Nested
    @DisplayName("Constructor branches & hierarchy calls")
    class ConstructorsAndHierarchy {

        @Test
        @DisplayName("Underlying Remote Hierarchy")
        @SuppressWarnings("unchecked")
        void test_remoteHierarchy_() {
            // given
            AttributesStoreAuthServer asr = new AttributesStoreAuthServer("http://localhost:8080/{name}", mockHttpClient);
            when(mockHttpClient.sendAsync(any(), any())).thenReturn(CompletableFuture.completedFuture(mockHttpResponse));
            when(mockHttpResponse.statusCode()).thenReturn(200);
            String responseBody = """
                    {
                      "uuid" : "7fdbb786-37e4-3f6c-be99-c9fbb473aa2a" ,
                      "name" : "findHierarchy" ,
                      "tiers" : [
                          "dog" ,
                          "baby" ,
                          "junior" ,
                          "middle" ,
                          "eldest" ,
                          "matriarch"
                        ] ,
                      "levels" : [
                          "dog" ,
                          "baby" ,
                          "junior" ,
                          "middle" ,
                          "eldest" ,
                          "matriarch"
                        ]
                    }
                    """;
            InputStream testStream = new ByteArrayInputStream(responseBody.getBytes());
            when(mockHttpResponse.body()).thenReturn(testStream);
            // when, then
            assertNull(asr.attributes("missingUser"));
            assertTrue(asr.users().isEmpty());
            assertNotNull(asr.getHierarchy(Attribute.create("findHierarchy")));
        }


        @Test
        @DisplayName("Local file branch: empty TTL -> no hierarchies")
        void localFileBranch_noHierarchy() {
            AttributesStoreAuthServer store = new AttributesStoreAuthServer(tmpTurtle.toAbsolutePath().toString());
            assertNull(store.getHierarchy(Attribute.create("clearance")));
            assertFalse(store.hasHierarchy(Attribute.create("clearance")));
        }

        @Test
        @DisplayName("Remote URI branch (FileUtils.isURI true): constructor path covered")
        void remoteUriBranch_constructorCovered() {
            // http://... is recognized as a URI; we just exercise constructor branch.
            AttributesStoreAuthServer store = new AttributesStoreAuthServer("http://auth.example/hierarchy/{attr}");
            assertNotNull(store); // do not call getHierarchy() to avoid network in AttributesStoreRemote
        }

        @Test
        @DisplayName("Null hierarchy URL")
        void noHierarchyBranch() {
            AttributesStoreAuthServer store1 = new AttributesStoreAuthServer((String) null);
            assertNull(store1.getHierarchy(Attribute.create("x")));
            assertFalse(store1.hasHierarchy(Attribute.create("x")));
        }

        @Test
        @DisplayName("Blank hierarchy URL")
        void emptyHierarchyBranch() {
            AttributesStoreAuthServer store2 = new AttributesStoreAuthServer("");
            assertNull(store2.getHierarchy(Attribute.create("y")));
            assertFalse(store2.hasHierarchy(Attribute.create("y")));
        }

        @Test
        @DisplayName("Classification hierarchy look-up after null URL")
        void classificationHierarchyBranch() {
            AttributesStoreAuthServer store = new AttributesStoreAuthServer(null);
            assertTrue(store.hasHierarchy(Attribute.create("classification")));
            assertNotNull(store.getHierarchy(Attribute.create("CLASSIFICATION")));
        }

        @ParameterizedTest(name = "{index}: {3}")
        @MethodSource("provideExpressions")
        void classificationHierarchyTests(String expression, String attributesToUse, boolean expectedResult, String failureMessage) {
            assertHierarchy(expression, attributesToUse, expectedResult, failureMessage);
        }

        static Stream<Arguments> provideExpressions() {
            return Stream.concat(provideSpecificExpressions("clearance"), provideSpecificExpressions("classification"));
        }

        static Stream<Arguments> provideSpecificExpressions(String clearanceOrClassification) {
            return Stream.of(
                    Arguments.of(clearanceOrClassification + "=S", clearanceOrClassification + "=TS, unrelated=PG", true, "Top Secret access should be able to view Secret documents"),
                    Arguments.of(clearanceOrClassification + "=TS", clearanceOrClassification + "=O, unrelated=RV", false, "Ordinary access should not be able to view Top Secret documents"),
                    Arguments.of(clearanceOrClassification + "=O", clearanceOrClassification + "=OS", true, "Official Secret access should be able to view Ordinary documents"),
                    Arguments.of(clearanceOrClassification + "=S", clearanceOrClassification + "=S, unrelated=RW", true, "Secret access should be able to view Secret documents"),
                    Arguments.of("unrelated=KK", clearanceOrClassification + "=TS", false, "Unrelated label should not be able to view Top Secret documents"),
                    Arguments.of(clearanceOrClassification + "=XX", clearanceOrClassification + "=TS, unrelated=TA", false, "Top Secret access should not be able to view unrecognised documents"),
                    Arguments.of(clearanceOrClassification + "=YY", clearanceOrClassification + "=YY, unrelated=DD", true, "Unrecognised hierarchy should work if access is the same"),
                    Arguments.of(clearanceOrClassification + "=TS && unrelated=EK", clearanceOrClassification + "=TS", false, "Even if classifications match, missing attributes should fail"),
                    Arguments.of(clearanceOrClassification + "=O || unrelated=BP", clearanceOrClassification + "=S", true, "Classifications match and missing attributes are in || clause so not required")
            );
        }

        static void assertHierarchy(String expression, String attributesToUse, boolean expected, String message) {
            ValueTerm vTerm = AE.eval(expression, attributesToUse, AttributesStoreAuthServer::getClassificationHierarchy);
            assertEquals(expected, vTerm.getBoolean(), message);
        }
    }
}
