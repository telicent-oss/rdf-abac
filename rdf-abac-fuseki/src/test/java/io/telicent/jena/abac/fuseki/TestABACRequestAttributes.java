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

package io.telicent.jena.abac.fuseki;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AE;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.core.AttributeStoreCache;
import io.telicent.jena.abac.core.AttributesStore;
import io.telicent.jena.abac.core.AttributesStoreAuthServer;
import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Label;
import io.telicent.jena.abac.labels.Labels;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.jena.fuseki.servlets.HttpAction;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Which attributes {@link ABAC_Request} uses for a request.
 */
class TestABACRequestAttributes {

    private static final AttributeValueSet FROM_REQUEST = attributes("dept=request");
    private static final AttributeValueSet FROM_STORE = attributes("dept=store");

    private static AttributeValueSet attributes(String attributeValue) {
        return AttributeValueSet.of(List.of(AE.parseAttrValue(attributeValue)));
    }

    private static DatasetGraphABAC dataset(AttributesStore store) {
        return ABAC.authzDataset(DatasetGraphFactory.createTxnMem(), null, Labels.createLabelsStoreMem(),
                                 Label.fromText("!"), store);
    }

    private static HttpAction action(Object requestAttributes) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AttributesStoreAuthServer.ATTR_ABAC_ATTRIBUTES)).thenReturn(requestAttributes);
        HttpAction action = mock(HttpAction.class);
        when(action.getRequest()).thenReturn(request);
        return action;
    }

    private static AttributesStoreLocal localStore() {
        AttributesStoreLocal local = new AttributesStoreLocal();
        local.put("sam", FROM_STORE);
        return local;
    }

    @Test
    void givenAuthServerStore_whenRequestCarriesAttributes_thenRequestAttributesUsed() {
        DatasetGraphABAC dsg = dataset(new AttributesStoreAuthServer(null));
        assertEquals(FROM_REQUEST, ABAC_Request.attributesForRequest(action(FROM_REQUEST), dsg, "sam"));
    }

    @Test
    void givenCachedAuthServerStore_whenRequestCarriesAttributes_thenRequestAttributesUsed() {
        AttributesStore cached = new AttributeStoreCache(new AttributesStoreAuthServer(null), Duration.ofMinutes(1),
                                                         Duration.ofMinutes(1));
        assertEquals(FROM_REQUEST, ABAC_Request.attributesForRequest(action(FROM_REQUEST), dataset(cached), "sam"));
    }

    @Test
    void givenAuthServerStore_whenRequestCarriesNoAttributes_thenStoreLookedUpByUsername() {
        DatasetGraphABAC dsg = dataset(new AttributesStoreAuthServer(null));
        // Nothing cached under this username, so the user is unknown
        assertNull(ABAC_Request.attributesForRequest(action(null), dsg, "nobody-" + System.nanoTime()));
        assertNull(ABAC_Request.attributesForRequest(action("not attributes"), dsg, "nobody-" + System.nanoTime()));
    }

    @Test
    void givenLocalStore_whenRequestCarriesAttributes_thenStoreAttributesUsed() {
        DatasetGraphABAC dsg = dataset(localStore());
        assertEquals(FROM_STORE, ABAC_Request.attributesForRequest(action(FROM_REQUEST), dsg, "sam"));
    }

    @Test
    void givenLocalStore_whenRequestCarriesNoAttributes_thenStoreAttributesUsed() {
        DatasetGraphABAC dsg = dataset(localStore());
        assertEquals(FROM_STORE, ABAC_Request.attributesForRequest(action(null), dsg, "sam"));
    }
}
