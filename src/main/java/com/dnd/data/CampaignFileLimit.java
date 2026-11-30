package com.dnd.data;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;

public final class CampaignFileLimit {
    public static final long MAX_BYTES = 100L * 1024 * 1024;
    public static final String MESSAGE = "GitHub sync allows up to 100 MiB per file.";

    private CampaignFileLimit() {}

    public static void check(Path source) throws IOException {
        check(Files.size(source), source.getFileName().toString());
    }

    public static void check(long bytes, String name) throws TooLargeException {
        if (bytes > MAX_BYTES) throw new TooLargeException(name);
    }

    public static void copy(Path source, Path target, CopyOption... options) throws IOException {
        check(source);
        String name = source.getFileName().toString();
        Path temp = Files.createTempFile(target.getParent(), ".almerion-import-", ".tmp");
        try {
            try (var in = Files.newInputStream(source); var out = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                for (int n; (n = in.read(buffer)) != -1; ) {
                    total += n;
                    check(total, name);
                    out.write(buffer, 0, n);
                }
            }
            Files.move(temp, target, options);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static final class TooLargeException extends IOException {
        private TooLargeException(String name) {
            super(name + ": " + MESSAGE);
        }
    }
}
