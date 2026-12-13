package com.wt.mse.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

public final class AtomicFiles
{
    private AtomicFiles()
    {
    }

    /**
     * Writes to a temporary file and moves it into place, so a crash mid-write never leaves a half-written file.
     *
     * @param ownerOnly on Linux/macOS, make the file readable only by the user the server runs as (used for the
     *                  password hash and session tokens)
     */
    public static void writeString(Path target, String content, boolean ownerOnly) throws IOException
    {
        write(target, content.getBytes(StandardCharsets.UTF_8), ownerOnly);
    }

    /** Like {@link #writeString}, for binary content readable by others. */
    public static void writeBytes(Path target, byte[] content) throws IOException
    {
        write(target, content, false);
    }

    private static void write(Path target, byte[] content, boolean ownerOnly) throws IOException
    {
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temp = parent.resolve(target.getFileName() + ".tmp");
        Files.write(temp, content);

        if(ownerOnly && Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null)
        {
            Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
        }

        try
        {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        catch(AtomicMoveNotSupportedException e)
        {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
