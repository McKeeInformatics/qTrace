/*
 * qTrace — QuPath workflow provenance extension
 * Copyright (C) 2026 Romain Tourte
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package io.qtrace;

import java.time.Instant;

import javax.script.ScriptException;

import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.scripting.ScriptParameters;
import qupath.lib.scripting.languages.ExecutableLanguage;
import qupath.lib.scripting.languages.ScriptLanguage;

/**
 * Stands in for the Script Editor tab's language while a "Run for project" runs: QuPath calls it once per
 * image, on its scripting thread, with the image it opened from disk, before it saves it. It records the run
 * on that image ({@link ProjectRun}) around the real language, which runs the script exactly as it would:
 * same parameters, same result, same exception.
 */
final class ProjectRunLanguage extends ScriptLanguage implements ExecutableLanguage {

    private final ScriptLanguage language;
    private final ExecutableLanguage executable;
    private final ProjectRun run;
    private final java.util.function.IntConsumer beforeFirst;
    private final java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);

    ProjectRunLanguage(ScriptLanguage language, ProjectRun run) {
        this(language, run, null);
    }

    /** @param beforeFirst called once, with the run's size, before the script runs on its first image */
    ProjectRunLanguage(ScriptLanguage language, ProjectRun run, java.util.function.IntConsumer beforeFirst) {
        super(language.getName(), language.getExtensions());
        this.language = language;
        this.executable = (ExecutableLanguage) language;
        this.run = run;
        this.beforeFirst = beforeFirst;
    }

    /** The language it stands in for, put back once the run is over. */
    ScriptLanguage wrapped() { return language; }

    @Override
    public qupath.lib.scripting.languages.ScriptAutoCompletor getAutoCompletor() { return language.getAutoCompletor(); }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Object execute(ScriptParameters params) throws ScriptException {
        ImageData<?> data = params.getImageData();
        if (data == null) return executable.execute(params);
        if (beforeFirst != null && first.getAndSet(false)) beforeFirst.accept(params.getBatchSize());
        int index = params.getBatchIndex(), size = params.getBatchSize();
        String script = params.getScript();
        Instant started = Instant.now();
        var step = run.start(data.getHistoryWorkflow(), script, index, size, started);
        Throwable failure = null;
        try {
            return executable.execute(params);
        } catch (ScriptException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            Project project = params.getProject();
            ProjectImageEntry<?> entry = null;
            try { if (project != null) entry = project.getEntry((ImageData) data); } catch (RuntimeException ignored) {}
            String name = entry != null ? entry.getImageName() : null;
            run.finish(data.getHistoryWorkflow(), step, script, index, size, started, Instant.now(), failure, entry, name);
        }
    }
}
