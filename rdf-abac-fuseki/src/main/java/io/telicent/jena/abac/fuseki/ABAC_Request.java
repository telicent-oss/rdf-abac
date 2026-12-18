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

import java.util.function.Function;

import io.telicent.jena.abac.ABAC;
import io.telicent.jena.abac.AttributeValueSet;
import io.telicent.jena.abac.attributes.AttributeExpr;
import io.telicent.jena.abac.core.AttributesStore;
import io.telicent.jena.abac.core.AttributesStoreAuthServer;
import io.telicent.jena.abac.core.CxtABAC;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.core.HierarchyGetter;
import io.telicent.jena.abac.core.Track;
import org.apache.jena.atlas.lib.Lib;
import org.apache.jena.atlas.logging.FmtLog;
import org.apache.jena.fuseki.servlets.HttpAction;
import org.apache.jena.fuseki.servlets.ServletOps;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.web.HttpSC;

/**
 * Functions for any ABAC-aware operation.
 */
@SuppressWarnings({ "java:S101", "java:S125", "java:S1488" })
public class ABAC_Request {

    private ABAC_Request() {
        // No-op.
    }

    /**
     * Provide the dataset suitable for this operation.
     * <p>
     * If this operation is not against an ABAC dataset, there is no user available, or the user is forbidden to access
     * this dataset then a suitable error is thrown which should abort further processing of the request.
     * </p>
     */
    public static DatasetGraph decideDataset(HttpAction action, DatasetGraph requestDSG, Function<HttpAction, String> getUser) {
        if ( ! ( requestDSG instanceof DatasetGraphABAC ) ) {
            String msg = String.format("%s : Wrong type of dataset for ABAC query: %s", action.getDatasetName(), requestDSG.getClass().getSimpleName());
            reject(action, HttpSC.BAD_REQUEST_400, msg);
        }

        DatasetGraphABAC dsgz = (DatasetGraphABAC)requestDSG;

        String requestUser = getUser.apply(action);
        if ( requestUser == null )
            reject(action, HttpSC.BAD_REQUEST_400, "No user");
        //FmtLog.info(action.log, "[%d] User %s", action.id, requestUser);

        AttributeValueSet attributes = attributesForRequest(action, dsgz, requestUser);
        if ( attributes == null )
            reject(action, HttpSC.FORBIDDEN_403, "No request attributes for user = "+requestUser);

        HierarchyGetter function = a -> dsgz.attributesStore().getHierarchy(a);

        CxtABAC cxt = CxtABAC.context(attributes, function, dsgz);
        FmtLog.info(action.log, "[%d] User %s : %s", action.id, requestUser, attributes);

        if ( Lib.equalsIgnoreCase("true", action.getRequestParameter("debug")) )
            cxt.tracking(Track.DEBUG);

        AttributeExpr accessAttributes = dsgz.getAccessAttributes();
        if ( accessAttributes != null && ! accessAttributes.eval(cxt).getBoolean() )
            reject(action, HttpSC.FORBIDDEN_403, "Access for user = "+requestUser);

        DatasetGraph dsg = ABAC.filterDataset(dsgz, cxt);
        return dsg;
    }

    /**
     * Gets the attributes of the user making a request, for a dataset.
     * <p>
     * Where the dataset's attribute store says attributes come with the request (see
     * {@link AttributesStore#attributesFromRequest()}), they are taken from the request attribute
     * {@link AttributesStoreAuthServer#ATTR_ABAC_ATTRIBUTES}, so each request is authorised with the attributes
     * resolved for its own token. Usernames aren't unique, so these must not be looked up by username.
     * </p>
     * <p>
     * Otherwise, or if an upstream component has not provided them on the request, the attributes are looked up in
     * the dataset's attribute store by username, as before.
     * </p>
     *
     * @param action  Action
     * @param dsgz    ABAC dataset
     * @param user    Username
     * @return Attributes, or {@code null} if the user is unknown
     */
    static AttributeValueSet attributesForRequest(HttpAction action, DatasetGraphABAC dsgz, String user) {
        if ( dsgz.attributesStore() != null && dsgz.attributesStore().attributesFromRequest() && action.getRequest() != null ) {
            Object fromRequest = action.getRequest().getAttribute(AttributesStoreAuthServer.ATTR_ABAC_ATTRIBUTES);
            if ( fromRequest instanceof AttributeValueSet attributes )
                return attributes;
        }
        return dsgz.attributesForUser().apply(user);
    }

    /**
     * Reject request, with logging of the reason.
     * This function throws an exception and does not return normally.
     */
    /*package*/ static void reject(HttpAction action, int statusCode, String errorMessage) {
        // Does not return.
        FmtLog.warn(action.log, "[%d] Rejected: %s", action.id, errorMessage);
        ServletOps.error(statusCode, errorMessage);
    }
}
