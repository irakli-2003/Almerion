package com.dnd.data;

import com.dnd.music.AudioFiles;
import com.dnd.ui.ImageStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class CampaignFileLimitTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void acceptsAnAssetAtTheLimitButDoesNotOverwriteItWithAnOversizedFile() throws Exception {
        Path root = temp.newFolder("campaign").toPath();
        Path source = temp.newFile("map.png").toPath();
        long limit = 104_857_600L;
        resize(source, limit);
        String saved = ImageStore.copyImage(root, "maps", "dungeon", source.toFile());
        assertEquals(limit, Files.size(root.resolve(saved)));

        resize(source, limit + 1);
        var error = assertThrows(CampaignFileLimit.TooLargeException.class,
            () -> ImageStore.copyImage(root, "maps", "dungeon", source.toFile()));
        assertTrue(error.getMessage().contains("100 MiB"));
        assertEquals(limit, Files.size(root.resolve(saved)));
    }

    @Test public void oversizedAudioIsNotCopiedOrAddedFromTheCampaignsOwnMusicFolder() throws Exception {
        Path root = temp.newFolder("campaign").toPath();
        Path source = temp.newFile("theme.mp3").toPath();
        resize(source, 104_857_601L);
        assertThrows(CampaignFileLimit.TooLargeException.class, () -> AudioFiles.importFile(root, source));
        Path music = root.resolve("music");
        assertFalse(Files.exists(music));

        Path existing = Files.move(source, Files.createDirectory(music).resolve("theme.mp3"));
        assertThrows(CampaignFileLimit.TooLargeException.class, () -> AudioFiles.importFile(root, existing));
        assertEquals(104_857_601L, Files.size(existing));
    }

    @Test public void oversizedDownloadsWithOrWithoutContentLengthLeaveNoCachedFile() throws Exception {
        Path root = temp.newFolder("campaign").toPath();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/declared.mp3", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
                exchange.sendResponseHeaders(200, 104_857_601L);
            }
        });
        server.createContext("/chunked.mp3", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
                exchange.sendResponseHeaders(200, 0);
                var out = exchange.getResponseBody();
                byte[] block = new byte[64 * 1024];
                block[0] = 'I';
                block[1] = 'D';
                block[2] = '3';
                for (int i = 0; i < 1600; i++) out.write(block);
                out.write(0);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            for (String endpoint : new String[]{"/declared.mp3", "/chunked.mp3"}) {
                assertThrows(CampaignFileLimit.TooLargeException.class,
                    () -> AudioFiles.download(root, base + endpoint, null));
                try (var files = Files.list(root.resolve(AudioFiles.CACHE_DIR))) {
                    assertEquals(0, files.count());
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void resize(Path path, long size) throws Exception {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            file.setLength(size);
        }
    }
}
