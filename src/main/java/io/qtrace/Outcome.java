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
 *
 */
package io.qtrace;

/**
 * How an operation the user asked for ended (a stamp, a replay, an export...). Whoever ran it
 * says so through {@link Outcomes}; a module shows it. Never sent for what the user cancelled.
 *
 * @param source the tool, e.g. "Stamp": a new outcome takes the place of the same tool's last one
 * @param title  what happened, in a few words
 * @param detail on what, or why it failed; "" when there is nothing to add
 */
public record Outcome(Kind kind, String source, String title, String detail) {

    /** PARTIAL: it went through, but something the user counts on is missing. */
    public enum Kind { DONE, PARTIAL, FAILED }

    public Outcome {
        if (kind == null || title == null) throw new IllegalArgumentException("an outcome has a kind and a title");
        source = source == null ? "" : source;
        detail = detail == null ? "" : detail.strip();
    }

    public static Outcome done(String source, String title, String detail) {
        return new Outcome(Kind.DONE, source, title, detail);
    }

    public static Outcome partial(String source, String title, String detail) {
        return new Outcome(Kind.PARTIAL, source, title, detail);
    }

    public static Outcome failed(String source, String title, String detail) {
        return new Outcome(Kind.FAILED, source, title, detail);
    }

    /** Why it failed, in words: Java's own file errors only say a path. */
    public static String reason(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        if (t instanceof java.nio.file.AccessDeniedException e && e.getFile() != null) {
            java.nio.file.Path folder = java.nio.file.Path.of(e.getFile()).getParent();
            return QTraceI18n.f("outcome.why.denied", folder != null ? folder.toString() : e.getFile());
        }
        if (t instanceof java.nio.file.NoSuchFileException e && e.getFile() != null)
            return QTraceI18n.f("outcome.why.notFound", e.getFile());
        return t.getMessage() != null && !t.getMessage().isBlank() ? t.getMessage() : t.getClass().getSimpleName();
    }
}
