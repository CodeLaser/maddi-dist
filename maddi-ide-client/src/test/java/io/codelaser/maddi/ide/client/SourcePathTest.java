/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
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

package io.codelaser.maddi.ide.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

public class SourcePathTest {

    @Test
    public void ofUri() {
        assertEquals("/x/a b/A.java", SourcePath.of("file:///x/a%20b/A.java"));
        assertEquals("/x/A.java", SourcePath.of("file:/x/A.java"));
        assertEquals("C:/x/A.java", SourcePath.of("file:///C:/x/A.java"));
        assertEquals("C:/x/A.java", SourcePath.of("file:/C:/x/A.java"));
        assertEquals("jdt://contents/A.class", SourcePath.of("jdt://contents/A.class"));
        assertEquals("/x/A.java", SourcePath.of("/x/A.java"));
        assertNull(SourcePath.of(null));
    }
}
