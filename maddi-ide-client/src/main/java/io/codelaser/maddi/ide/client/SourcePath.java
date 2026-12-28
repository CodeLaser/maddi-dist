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

import java.net.URI;

/** From the {@code uri} of a finding or an annotation to the path of its source file. */
public final class SourcePath {

    private SourcePath() {
    }

    /**
     * {@code /x/A.java} for {@code file:///x/A.java}, and {@code C:/x/A.java} for {@code file:///C:/x/A.java}, whose URI
     * path is {@code /C:/x/A.java}: with {@code /} on every system, as IntelliJ has its paths. Anything that is not a
     * {@code file:} URI stays as it is.
     */
    public static String of(String uri) {
        if (uri == null || !uri.startsWith("file:")) return uri;
        try {
            String path = URI.create(uri).getPath();
            if (path == null) return uri;
            return path.matches("/[A-Za-z]:/.*") ? path.substring(1) : path;
        } catch (IllegalArgumentException e) {
            return uri;
        }
    }
}
