package io.telicent.jena.abac;

import io.telicent.jena.abac.core.AttributesStoreLocal;
import io.telicent.jena.abac.core.DatasetGraphABAC;
import io.telicent.jena.abac.labels.Labels;
import io.telicent.jena.abac.labels.LabelsStore;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.core.DatasetGraphWrapper;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class TestDatasetGraphABACClose {

    /** A labels store that records whether it was closed, optionally failing when it is. */
    private static LabelsStore labelsStore(AtomicBoolean closed, boolean fail) {
        LabelsStore delegate = Labels.createLabelsStoreMem();
        return (LabelsStore) java.lang.reflect.Proxy.newProxyInstance(LabelsStore.class.getClassLoader(),
                new Class<?>[] { LabelsStore.class }, (proxy, method, args) -> {
                    if (method.getName().equals("close") && method.getParameterCount() == 0) {
                        closed.set(true);
                        if (fail) throw new IllegalStateException("labels close failed");
                        return null;
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static DatasetGraphWrapper failingBase() {
        return new DatasetGraphWrapper(DatasetGraphFactory.createTxnMem()) {
            @Override
            public void close() {
                throw new IllegalStateException("base close failed");
            }
        };
    }

    @Test
    void labelsStoreIsClosedEvenWhenTheDatasetFailsToClose() {
        AtomicBoolean labelsClosed = new AtomicBoolean();
        var dataset = new DatasetGraphABAC(failingBase(), null, labelsStore(labelsClosed, false), null,
                                           new AttributesStoreLocal());
        var error = assertThrows(IllegalStateException.class, dataset::close);
        assertEquals("base close failed", error.getMessage());
        assertTrue(labelsClosed.get(), "labels store left open");
    }

    @Test
    void bothFailuresAreReported() {
        AtomicBoolean labelsClosed = new AtomicBoolean();
        var dataset = new DatasetGraphABAC(failingBase(), null, labelsStore(labelsClosed, true), null,
                                           new AttributesStoreLocal());
        var error = assertThrows(IllegalStateException.class, dataset::close);
        assertEquals("base close failed", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertTrue(labelsClosed.get());
    }

    @Test
    void cleanCloseClosesBoth() {
        AtomicBoolean labelsClosed = new AtomicBoolean();
        var dataset = new DatasetGraphABAC(DatasetGraphFactory.createTxnMem(), null, labelsStore(labelsClosed, false),
                                           null, new AttributesStoreLocal());
        assertDoesNotThrow(dataset::close);
        assertTrue(labelsClosed.get());
    }
}
