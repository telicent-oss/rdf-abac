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

package io.telicent.jena.abac.fuseki.server;

import com.sun.net.httpserver.HttpServer;
import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.core.AttributesStoreAuthServer;
import io.telicent.jena.abac.fuseki.FMod_ABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.jena.abac.labels.LabelsStore;
import org.apache.jena.fuseki.main.FusekiServer;
import org.apache.jena.fuseki.main.sys.FusekiModules;
import org.apache.jena.fuseki.system.FusekiLogging;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.riot.web.HttpNames;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.exec.RowSet;
import org.apache.jena.sparql.exec.http.QueryExecHTTPBuilder;
import org.apache.jena.system.Txn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Users who share a username must each be authorised with the attributes resolved for their own token.
 */
class TestSharedUsernameAttributes {
    static {
        FusekiLogging.setLogging();
    }

    private static final String QUERY = "SELECT ?o { ?s ?p ?o }";
    private static final Node S = NodeFactory.createURI("http://example/s");
    private static final Node P = NodeFactory.createURI("http://example/p");

    /** Two users, both called "sam", with different attributes. */
    private static final Map<String, String> USERINFO = Map.of(
            "token-a", "{ \"preferred_name\":\"sam\", \"attributes\":{ \"abac_attributes\":[\"dept=a\"] } }",
            "token-b", "{ \"preferred_name\":\"sam\", \"attributes\":{ \"abac_attributes\":[\"dept=b\"] } }");

    private HttpServer authServer;
    private FusekiServer server;

    @BeforeEach
    void start() throws Exception {
        authServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        authServer.createContext("/userinfo", ex -> {
            String authz = ex.getRequestHeaders().getFirst(HttpNames.hAuthorization);
            String body = authz == null ? null : USERINFO.get(authz.substring("Bearer ".length()));
            byte[] bytes = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(body == null ? 401 : 200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        });
        authServer.setExecutor(Executors.newFixedThreadPool(8));
        authServer.start();
        System.setProperty("ABAC_USERINFO_URL",
                           "http://127.0.0.1:" + authServer.getAddress().getPort() + "/userinfo");

        LabelsStore labels = Labels.createLabelsStoreMem();
        DatasetGraph base = DatasetGraphFactory.createTxnMem();
        Quad forA = Quad.create(Quad.defaultGraphIRI, S, P, NodeFactory.createLiteralString("a"));
        Quad forB = Quad.create(Quad.defaultGraphIRI, S, P, NodeFactory.createLiteralString("b"));
        DatasetGraph dsg = ABAC.authzDataset(base, null, labels, Label.fromText("!"),
                                             new AttributesStoreAuthServer(null));
        // In a transaction, which also covers the labels store
        Txn.executeWrite(dsg, () -> {
            base.add(forA);
            base.add(forB);
            labels.add(forA.asTriple(), Label.fromText("dept=a"));
            labels.add(forB.asTriple(), Label.fromText("dept=b"));
        });

        server = FusekiServer.create().port(0)
                             .fusekiModules(FusekiModules.create(List.of(new FMod_ABAC())))
                             .add("/ds", dsg)
                             .addFilter("/ds/*", new UserInfoEnrichmentFilter())
                             .build()
                             .start();
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop();
        if (authServer != null) authServer.stop(0);
        System.clearProperty("ABAC_USERINFO_URL");
    }

    private Set<String> visible(String token) {
        List<String> values = new ArrayList<>();
        try (var qExec = QueryExecHTTPBuilder.service(server.datasetURL("/ds") + "/query")
                                             .query(QUERY)
                                             .httpHeader(HttpNames.hAuthorization, "Bearer " + token)
                                             .build()) {
            RowSet rows = qExec.select();
            rows.forEachRemaining(b -> values.add(b.get("o").getLiteralLexicalForm()));
        }
        return Set.copyOf(values);
    }

    @Test
    void givenUsersWithSameUsername_whenQuerying_thenEachSeesOnlyTheirOwnData() {
        assertEquals(Set.of("a"), visible("token-a"));
        assertEquals(Set.of("b"), visible("token-b"));
        // And again, now that both tokens are cached
        assertEquals(Set.of("a"), visible("token-a"));
        assertEquals(Set.of("b"), visible("token-b"));
    }

    @Test
    void givenUsersWithSameUsername_whenQueryingConcurrently_thenEachSeesOnlyTheirOwnData() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<String>> wrong = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                String token = (i % 2 == 0) ? "token-a" : "token-b";
                Set<String> expected = Set.of(token.equals("token-a") ? "a" : "b");
                wrong.add(pool.submit(() -> expected.equals(visible(token)) ? null : token));
            }
            List<String> failures = new ArrayList<>();
            for (Future<String> f : wrong) {
                String failure = f.get();
                if (failure != null) failures.add(failure);
            }
            assertEquals(List.of(), failures, "Queries that saw another user's data");
        } finally {
            pool.shutdownNow();
        }
    }
}
