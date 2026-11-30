package com.dnd.cli;

import com.dnd.cli.core.CliSession;
import com.dnd.cli.core.FakeConsoleIO;
import com.dnd.cli.core.Page;
import com.dnd.cli.core.CommandSpec;
import com.dnd.cli.pages.MapSessionPage;
import com.dnd.cli.storage.CampaignStorage;
import com.dnd.data.CampaignRepositories;
import com.dnd.model.world.map.GameMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;

import static org.junit.Assert.*;

public class MapDraftTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void deletedMapIsNotResurrectedAndDraftCanBeRecovered() {
        CampaignRepositories repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("map", "Dungeon", 2, 1));
        var loaded = repos.maps().loadForEditing("map");
        MapSessionPage page = new MapSessionPage(loaded, repos, null);
        loaded.map().getCell(0, 0).setSightBlocking(true);
        repos.maps().delete("map");
        FakeConsoleIO console = new FakeConsoleIO("Recovery");
        CliSession session = new CliSession(new CampaignStorage(temp.getRoot().toPath()), console);
        command(page, "save").getAction().execute(session);
        assertTrue(page.hasUnsavedChanges());
        assertNull(repos.maps().getById("map"));
        assertTrue(console.getAllOutput().contains("Failed to save"));
        command(page, "recover").getAction().execute(session);
        assertFalse(page.hasUnsavedChanges());
        assertEquals(Boolean.TRUE, repos.maps().list().get(0).getCell(0, 0).getSightBlocking());
        assertNull(repos.maps().getById("map"));
    }

    @Test public void unsavedPageRequiresExplicitDiscardToLeave() {
        CampaignRepositories repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("map", "Dungeon", 2, 1));
        var loaded = repos.maps().loadForEditing("map");
        Page parent = new Page() {
            public String getTitle() { return "Parent"; }
            public String getBody() { return ""; }
            public List<CommandSpec> getCommands() { return List.of(); }
        };
        MapSessionPage page = new MapSessionPage(loaded, repos, parent);
        repos.maps().delete("map");
        FakeConsoleIO console = new FakeConsoleIO("save", "back", "no", "back", "discard", "exit");
        CliSession session = new CliSession(new CampaignStorage(temp.getRoot().toPath()), console);
        CliApp.runLoop(page, session);
        String output = console.getAllOutput();
        assertEquals(2, output.split("Type discard to leave", -1).length - 1);
        assertTrue(output.contains("Parent"));
    }

    private static CommandSpec command(Page page, String key) {
        return page.getCommands().stream().filter(c -> c.getKey().equals(key)).findFirst().orElseThrow();
    }
}
