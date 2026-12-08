/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.telicent.smart.cache.security.data.plugins.rdf.abac;

import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.LabelsStore;
import io.telicent.smart.cache.storage.BackupRestoreCapable;
import io.telicent.smart.cache.storage.CompactCapable;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.testng.Assert;
import org.testng.annotations.Test;
import static org.mockito.Mockito.*;

public class TestRdfAbacMaintenanceCapabilities {
    @Test
    public void capabilitiesRemainOwnedByDataset() throws Exception {
        LabelsStore store = mock(LabelsStore.class, withSettings().extraInterfaces(io.telicent.smart.cache.storage.labels.LabelsStore.class, BackupRestoreCapable.class, CompactCapable.class));
        DatasetGraphABAC dataset = mock(DatasetGraphABAC.class);
        when(dataset.getLabelsStore()).thenReturn(store);
        Assert.assertTrue(dataset.getLabelsStore() instanceof BackupRestoreCapable);
        Assert.assertTrue(dataset.getLabelsStore() instanceof CompactCapable);
        verify(store, never()).close();
        verifyNoInteractions(store);
    }
}
