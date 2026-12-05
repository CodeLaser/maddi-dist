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
package io.codelaser.maddi.ide.daemon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.codelaser.maddi.cst.api.element.CompilationUnit;
import io.codelaser.maddi.cst.api.element.SourceSet;
import io.codelaser.maddi.cst.api.expression.Expression;
import io.codelaser.maddi.cst.api.info.FieldInfo;
import io.codelaser.maddi.cst.api.info.MethodInfo;
import io.codelaser.maddi.cst.api.info.TypeInfo;
import io.codelaser.maddi.cst.api.runtime.Runtime;
import io.codelaser.maddi.inspection.api.frontend.SourceFrontEnd;
import io.codelaser.maddi.inspection.api.frontend.SourceFrontEnds;

/**
 * A project read by a front end of another language (SourceFrontEnd, -Dmaddi.frontends): the daemon hands it the
 * source set in place of the Java parse, and analyses what it builds as it analyses Java. The front end here reads
 * {@code *.toy} files and builds, for each, a class with an int field and a method assigning it, with the file's URI.
 */
public class TestSourceFrontEnd {

    /** Each {@code X.toy}: {@code class X { int count; void increment() { this.count = 1; } }}. */
    public static class Toy implements SourceFrontEnd {
        @Override
        public String name() {
            return "toy";
        }

        @Override
        public boolean claims(SourceSet sourceSet, Path workingDirectory) {
            return !toyFiles(new Context(null, workingDirectory, line -> { }).sourceDirectories(sourceSet)).isEmpty();
        }

        private static List<Path> toyFiles(List<Path> directories) {
            return directories.stream().flatMap(d -> {
                try (Stream<Path> files = Files.list(d)) {
                    return files.filter(p -> p.toString().endsWith(".toy")).toList().stream();
                } catch (IOException e) {
                    return Stream.empty();
                }
            }).toList();
        }

        @Override
        public Result build(Runtime r, SourceSet sourceSet, Context context) {
            context.progress().accept("building " + sourceSet.name());
            List<TypeInfo> types = toyFiles(context.sourceDirectories(sourceSet)).stream().map(file -> {
                String name = file.getFileName().toString().replace(".toy", "");
                CompilationUnit cu = r.newCompilationUnitBuilder().setPackageName("x").setSourceSet(sourceSet)
                        .setURI(file.toUri()).build();
                TypeInfo type = r.newTypeInfo(cu, name);
                TypeInfo.Builder tb = type.builder().setTypeNature(r.typeNatureClass())
                        .setParentClass(r.objectParameterizedType()).addTypeModifier(r.typeModifierPublic())
                        .setSource(r.newParserSource("-", 1, 1, 4, 1));
                tb.computeAccess(); // a member's access combines with its type's
                FieldInfo count = r.newFieldInfo("count", false, r.intParameterizedType(), type);
                count.builder().addFieldModifier(r.fieldModifierPrivate()).setSource(r.newParserSource("-", 2, 5, 2, 14))
                        .setInitializer(r.newEmptyExpression()).computeAccess().commit();
                tb.addField(count);
                MethodInfo increment = r.newMethod(type, "increment", r.methodTypeMethod());
                Expression assign = r.newAssignmentBuilder().setTarget(r.newVariableExpression(r.newFieldReference(count)))
                        .setValue(r.newInt(1)).build();
                increment.builder().setReturnType(r.voidParameterizedType())
                        .addMethodModifier(r.methodModifierPublic()).setSource(r.newParserSource("-", 3, 5, 3, 40))
                        .setMethodBody(r.newBlockBuilder().addStatement(r.newExpressionAsStatementBuilder()
                                .setExpression(assign).setSource(r.newParserSource("0", 3, 26, 3, 38)).build()).build())
                        .commitParameters().computeAccess().commit();
                tb.addMethod(increment);
                tb.commitMethods();
                tb.commit();
                cu.setTypes(List.of(type));
                return type;
            }).toList();
            return new Result(types, List.of("a toy front end"), false);
        }
    }

    @AfterEach
    public void clear() {
        System.clearProperty(SourceFrontEnds.PROPERTY);
    }

    @Test
    public void analysedAsJavaWouldBe(@TempDir Path dir) throws Exception {
        Path frontEnds = Files.createDirectories(dir.resolve("frontends/toy"));
        try (OutputStream os = Files.newOutputStream(frontEnds.resolve("toy.jar"));
             JarOutputStream jar = new JarOutputStream(os)) {
            jar.putNextEntry(new JarEntry("META-INF/services/" + SourceFrontEnd.class.getName()));
            jar.write((Toy.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        System.setProperty(SourceFrontEnds.PROPERTY, dir.resolve("frontends").toString());

        Path project = Files.createDirectories(dir.resolve("project"));
        DaemonProtocol.Result r = DaemonAnalysisFixture.analyze(project, "Counter.toy", "toy\n");

        assertTrue(r.initializationProblems().contains("toy: a toy front end"), r.initializationProblems()::toString);
        DaemonProtocol.ElementAnnotation increment = r.elementAnnotations().stream()
                .filter(e -> "METHOD".equals(e.kind()) && e.fqn().startsWith("x.Counter.increment"))
                .findFirst().orElseThrow(() -> new AssertionError(r.elementAnnotations().toString()));
        assertEquals(project.resolve("src/Counter.toy").toUri().toString(), increment.uri());
        assertEquals(3, increment.beginLine());
        assertTrue(increment.displayAnnotations().stream().noneMatch(a -> a.startsWith("@NotModified")),
                () -> "increment assigns a field: " + increment.displayAnnotations());
        assertTrue(r.elementAnnotations().stream().anyMatch(e -> "TYPE".equals(e.kind()) && "x.Counter".equals(e.fqn())));
    }
}
