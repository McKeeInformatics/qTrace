package io.qtrace;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Writing the files qTrace keeps (an image's .qtrace, ~/.qTrace/config.json...) so that they are replaced whole or
 * not at all: the content goes to a temporary file next to the target, reaches the disk, then takes the target's
 * place in one rename. QuPath killed, a full disk or a lost network share in the middle leave the old file intact.
 * Secrets have their own writer with the same guarantee ({@link SecretFiles}).
 */
public final class AtomicFiles {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private AtomicFiles() {}

    /** Writes {@code content} (UTF-8) to {@code file}, creating its folders; the file keeps its permissions. */
    public static void writeString(Path file, String content) throws IOException {
        write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    public static void write(Path file, byte[] content) throws IOException {
        Path target = file.toAbsolutePath();
        Path dir = target.getParent();
        Files.createDirectories(dir);
        // Hidden, and not ending in .qtrace / .json: no reader that lists the folder takes it for a record
        Path tmp = dir.resolve("." + target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                out.write(content);
            }
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ch.force(true);   // on the disk before it replaces anything
            }
            copyPermissions(target, tmp);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Moves a file qTrace could not read out of the way, so that nothing writes over it:
     * {@code <name>.unreadable-<yyyyMMdd-HHmmss>} next to it (a number is added if that name is taken).
     * @return where its bytes are now
     */
    public static Path setAside(Path file) throws IOException {
        String base = file.getFileName() + ".unreadable-" + LocalDateTime.now().format(STAMP);
        Path kept = file.resolveSibling(base);
        // An atomic rename may replace a file already there: a name is taken only once it is free
        for (int n = 1; Files.exists(kept, LinkOption.NOFOLLOW_LINKS); n++) kept = file.resolveSibling(base + "-" + n);
        try {
            return Files.move(file, kept, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            return Files.move(file, kept);
        }
    }

    /** POSIX: the new file gets the permissions of the one it replaces (a project shared by a group stays readable). */
    private static void copyPermissions(Path from, Path to) {
        try {
            if (!Files.exists(from)) return;
            var view = Files.getFileAttributeView(from, PosixFileAttributeView.class);
            if (view == null) return;
            Files.setPosixFilePermissions(to, view.readAttributes().permissions());
        } catch (IOException | UnsupportedOperationException ignored) {
            // the default permissions then, as a new file gets
        }
    }
}
