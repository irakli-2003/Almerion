package com.dnd.update;

import org.junit.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;

public class InstallScopeTest {
    private static final Map<String, String> ENV = Map.of(
        "ProgramFiles", "C:\\Program Files",
        "ProgramFiles(x86)", "C:\\Program Files (x86)",
        "LOCALAPPDATA", "C:\\Users\\gm\\AppData\\Local");

    @Test
    public void allUsersInstallInProgramFilesIsShared() {
        assertEquals(Optional.of(Path.of("C:\\Program Files\\Almerion")),
            InstallScope.sharedInstallFolder("c:\\program files\\Almerion\\Almerion.exe", ENV));
        assertEquals(Optional.of(Path.of("C:\\Program Files (x86)\\Almerion")),
            InstallScope.sharedInstallFolder("C:\\Program Files (x86)\\Almerion\\Almerion.exe", ENV));
    }

    @Test
    public void perUserOrSourceRunIsNotShared() {
        assertEquals(Optional.empty(),
            InstallScope.sharedInstallFolder("C:\\Users\\gm\\AppData\\Local\\Almerion\\Almerion.exe", ENV));
        assertEquals(Optional.empty(), InstallScope.sharedInstallFolder("C:\\Program Files Extra\\Almerion.exe", ENV));
        assertEquals(Optional.empty(), InstallScope.sharedInstallFolder(null, ENV));
        assertEquals(Optional.empty(),
            InstallScope.sharedInstallFolder("C:\\Program Files\\Almerion\\Almerion.exe", Map.of()));
    }
}
