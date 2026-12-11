package com.dnd.update;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Tells whether the running Windows app is an older all-users installation (in Program Files).
 * Since 1.5.0 setup installs for the current Windows account only, and jar updates never move an
 * existing installation, so such copies must be uninstalled and installed again.
 */
public final class InstallScope {
    public static final String RELEASES_PAGE = "https://github.com/irakli-2003/Almerion/releases/latest";

    private InstallScope() {}

    /** The all-users installation folder of the running app, if it is one. */
    public static Optional<Path> sharedInstallFolder() {
        return sharedInstallFolder(System.getProperty("jpackage.app-path"), System.getenv());
    }

    static Optional<Path> sharedInstallFolder(String appPath, Map<String, String> env) {
        if (appPath == null || appPath.isBlank()) return Optional.empty();
        Path app;
        try {
            app = Path.of(appPath).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
        return Stream.of("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)")
            .map(env::get)
            .filter(dir -> dir != null && !dir.isBlank())
            .map(dir -> {
                try {
                    return Path.of(dir).toAbsolutePath().normalize();
                } catch (InvalidPathException e) {
                    return null;
                }
            })
            .filter(dir -> dir != null && !app.equals(dir) && startsWithIgnoreCase(app, dir))
            .findFirst()
            .map(unused -> app.getParent() == null ? app : app.getParent());
    }

    private static boolean startsWithIgnoreCase(Path path, Path prefix) {
        if (path.getNameCount() < prefix.getNameCount()) return false;
        if (!String.valueOf(path.getRoot()).equalsIgnoreCase(String.valueOf(prefix.getRoot()))) return false;
        for (int i = 0; i < prefix.getNameCount(); i++) {
            if (!path.getName(i).toString().equalsIgnoreCase(prefix.getName(i).toString())) return false;
        }
        return true;
    }
}
