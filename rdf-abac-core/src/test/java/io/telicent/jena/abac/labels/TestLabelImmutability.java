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

package io.telicent.jena.abac.labels;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TestLabelImmutability {

    @ParameterizedTest
    @ValueSource(strings = { "constructor", "getData", "data" })
    void givenLabel_whenExternalArrayIsModified_thenValueAndHashCodeAreUnchanged(String source) {
        byte[] input = "classification=S".getBytes(StandardCharsets.UTF_8);
        Label label = new Label(input, StandardCharsets.UTF_8);
        Label expected = Label.fromText("classification=S");
        int originalHash = label.hashCode();

        byte[] external = switch (source) {
            case "constructor" -> input;
            case "getData" -> label.getData();
            case "data" -> label.data();
            default -> throw new IllegalArgumentException(source);
        };
        external[external.length - 1] = 'O';

        assertEquals("classification=S", label.getText());
        assertEquals(expected, label);
        assertEquals(originalHash, label.hashCode());
    }
}
