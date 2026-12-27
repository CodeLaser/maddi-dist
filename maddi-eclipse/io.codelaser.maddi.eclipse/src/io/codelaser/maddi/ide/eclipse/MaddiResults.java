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

package io.codelaser.maddi.ide.eclipse;

import io.codelaser.maddi.ide.client.AnalysisModel;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * What the runs have established, shared by the display surfaces (like the IntelliJ {@code MaddiAnalysisService}
 * cache): the latest result of every analysed project, as one. A run covers a project and those it requires;
 * the others keep what an earlier run said of them (CodeLaser/maddi-dist#2). {@link #update} is called off the UI thread by the analysis job;
 * listeners marshal to the UI thread themselves.
 */
public final class MaddiResults {

    private static final MaddiResults INSTANCE = new MaddiResults();

    private volatile AnalysisModel.Result latest;
    private final Set<IProject> analysed = ConcurrentHashMap.newKeySet();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private MaddiResults() {
    }

    public static MaddiResults get() {
        return INSTANCE;
    }

    /** @param covered the projects the run analysed */
    public void update(AnalysisModel.Result result, Set<IProject> covered) {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        this.latest = combine(this.latest, result, uri -> {
            IFile file = MaddiMarkers.locate(root, uri); // null: its project is closed or gone
            return file != null && file.exists() && !covered.contains(file.getProject());
        });
        this.analysed.addAll(covered);
        MaddiLibrary.get().reset(); // what the daemon said of the library belongs to the previous result
        notifyListeners();
    }

    /**
     * {@code fresh}, with the elements and findings of {@code previous} in the files that {@code keep} accepts. What is
     * said of a run (its outcome, its parse errors) is the fresh one's.
     */
    public static AnalysisModel.Result combine(AnalysisModel.Result previous, AnalysisModel.Result fresh,
                                               Predicate<String> keep) {
        if (previous == null) return fresh;
        Map<String, Boolean> kept = new HashMap<>(); // asked once per file
        Predicate<String> keepFile = uri -> uri != null && kept.computeIfAbsent(uri, keep::test);
        List<AnalysisModel.Finding> findings = new ArrayList<>(nonNull(fresh.findings()));
        nonNull(previous.findings()).stream().filter(f -> keepFile.test(f.uri())).forEach(findings::add);
        List<AnalysisModel.ElementAnnotation> elements = new ArrayList<>(nonNull(fresh.elementAnnotations()));
        nonNull(previous.elementAnnotations()).stream().filter(e -> keepFile.test(e.uri())).forEach(elements::add);
        return new AnalysisModel.Result(fresh.requestId(), List.copyOf(findings), List.copyOf(elements),
                fresh.initializationProblems(), fresh.parseErrorCount(), fresh.hintsLoaded(), fresh.elapsedMillis(),
                fresh.outcome());
    }

    private static <T> List<T> nonNull(List<T> list) {
        return list == null ? List.of() : list;
    }

    /**
     * Fold in values the daemon streamed mid-run, so hints appear before the analysis finishes. Merges by
     * element (see {@link AnalysisModel#merge}) — a frame is one pass, not a complete picture — and nothing
     * is ever retracted, so what is on screen only gets more complete.
     */
    public AnalysisModel.Result mergePartial(AnalysisModel.PartialResult partial) {
        AnalysisModel.Result merged = AnalysisModel.merge(this.latest, partial);
        this.latest = merged;
        notifyListeners();
        return merged; // so the caller can report how much is established without re-reading the field
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    public AnalysisModel.Result latest() {
        return latest;
    }

    /** The projects that a finished run covered since Eclipse started: those {@link #latest()} speaks for. */
    public Set<IProject> analysed() {
        return Set.copyOf(analysed);
    }

    public List<AnalysisModel.Finding> findings() {
        AnalysisModel.Result r = latest;
        return r == null ? List.of() : r.findings();
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }
}
