package com.dnd.ui.scenes;

import com.dnd.cloud.CampaignDirectory;
import com.dnd.cloud.CampaignMeta;
import com.dnd.cloud.CampaignRecord;
import com.dnd.cloud.Cloud;
import com.dnd.cloud.CloudKeys;
import com.dnd.data.AppHome;
import com.dnd.data.CampaignRepositories;
import com.dnd.data.LiveMapDrafts;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.web.CharacterAssignments;
import com.dnd.web.CloudflaredTunnel;
import com.dnd.web.CompanionHost;
import com.dnd.web.CompanionHosting;
import com.dnd.web.CompanionServer;
import com.dnd.web.CompanionWorlds;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * The GM's "Live maps on the web" window: choose which characters each member may follow, pick the
 * shared map, and start or stop hosting. During the pilot only the app administrator may host;
 * the window says so and the hosting controls stay disabled for everyone else.
 */
public final class WebCompanionWindow {
    private static final Path SETTINGS = AppHome.resolve("data", "web-companion.properties");
    private static final String HOLDER = "Live maps on the web (hosting)";
    private static Feed feed;

    private final BaseScene owner;
    private final Path campaignRoot;
    private final String campaignId;
    private final String user;
    private final String campaignName;
    private final CampaignRepositories repos;
    private final CharacterAssignments assignments;
    private final Properties settings = loadSettings();
    private final VBox hosting = new VBox(10);
    private final VBox people = new VBox(10);
    private final VBox viewers = new VBox(6);
    private final Label serverStatus = new Label();
    private final Label tunnelStatus = new Label();
    private final Label viewerStatus = new Label();
    private final Label message = new Label();
    private final TextField link = new TextField();
    private final ToggleButton toggle = new ToggleButton("Host live maps");
    private Button stopButton;
    private Stage stage;
    private boolean mayHost;

    private WebCompanionWindow(BaseScene owner, Path campaignRoot, String campaignId, String user, String campaignName) {
        this.owner = owner;
        this.campaignRoot = campaignRoot;
        this.campaignId = campaignId;
        this.user = user;
        this.campaignName = campaignName == null ? "" : campaignName;
        this.repos = new CampaignRepositories(campaignRoot);
        this.assignments = CharacterAssignments.of(campaignRoot);
    }

    public static void open(BaseScene owner, Path campaignRoot, String user, String campaignName) {
        String id = campaignRoot == null ? null : CampaignMeta.idOf(campaignRoot).orElse(null);
        if (id == null || user == null || user.isBlank()) {
            owner.showInfo("This campaign isn't registered",
                "Claim the campaign in Campaign Selection first; web viewers are checked against its members.");
            return;
        }
        new WebCompanionWindow(owner, campaignRoot, id, user, campaignName).show();
    }

    /** True while this app is hosting live maps. */
    public static boolean hosting() { return CompanionHost.current() != null; }

    /** Asks before closing the app while players are watching; true when it may close. */
    public static boolean confirmClose() {
        CompanionHost host = CompanionHost.current();
        if (host == null) return true;
        if (!host.status().viewers().isEmpty() && !confirm("Stop hosting live maps?",
                host.status().viewers().size() + " player(s) are watching. Closing the app disconnects them."))
            return false;
        stopHosting();
        return true;
    }

    private void show() {
        stage = new Stage();
        stage.setTitle("Live maps on the web");
        stage.initOwner(com.dnd.ui.WindowOrder.current());
        VBox content = new VBox(16, owner.title("Live maps on the web"),
            owner.body("Players sign in on the Almerion website and follow, read only, what their character sees on "
                + "your shared map. Hidden squares, hidden tokens, GM notes and the full map picture never leave this computer."),
            hosting, owner.sectionLabel("Players and their characters"), people,
            owner.sectionLabel("Watching now"), viewers);
        content.setPadding(new Insets(20));
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        stage.setScene(owner.themedScene(scroll, 700, 720));
        Timeline poll = new Timeline(new KeyFrame(Duration.seconds(2), e -> renderStatus()));
        poll.setCycleCount(Timeline.INDEFINITE);
        poll.play();
        stage.setOnHidden(e -> poll.stop());
        stage.show();
        hosting.getChildren().setAll(owner.body("Checking whether this account may host..."));
        String key = CloudKeys.of(user);
        owner.background(() -> {
            try {
                CompanionHosting.requireMayHost(Cloud.store(), campaignId, key);
                return "";
            } catch (CompanionHosting.NotAllowedException e) {
                return e.getMessage();
            }
        }, denied -> {
            mayHost = denied.isEmpty();
            renderHosting(denied);
        }, error -> renderHosting(BaseScene.friendlyError(error)));
        reloadPeople();
    }

    // ── Hosting controls ────────────────────────────────────────────────────

    private void renderHosting(String denied) {
        if (!mayHost) {
            hosting.getChildren().setAll(owner.body(denied.isEmpty() ? "Hosting isn't available." : denied),
                owner.body("Players follow the characters linked to their account; this list updates on its own."));
            return;
        }
        Map<String, String> maps = new LinkedHashMap<>();
        try {
            maps.putAll(repos.maps().names());
        } catch (RuntimeException e) {
            hosting.getChildren().setAll(owner.body("The campaign's maps couldn't be read: " + BaseScene.friendlyError(e)));
            return;
        }
        ComboBox<String> map = new ComboBox<>();
        map.getItems().addAll(maps.keySet());
        map.setConverter(new javafx.util.StringConverter<>() {
            public String toString(String id) { return id == null ? "" : maps.getOrDefault(id, id); }
            public String fromString(String s) { throw new UnsupportedOperationException(); }
        });
        String savedMap = settings.getProperty("map." + campaignId);
        map.setValue(maps.containsKey(savedMap) ? savedMap : maps.keySet().stream().findFirst().orElse(null));

        ChoiceBox<CompanionHost.TunnelMode> mode = new ChoiceBox<>();
        mode.getItems().addAll(CompanionHost.TunnelMode.values());
        mode.setConverter(new javafx.util.StringConverter<>() {
            public String toString(CompanionHost.TunnelMode m) {
                if (m == null) return "";
                return switch (m) {
                    case QUICK_TUNNEL -> "Cloudflare quick tunnel (new link each time)";
                    case OWN_ADDRESS -> "My own tunnel address";
                    case LOCAL_ONLY -> "This computer only (testing)";
                };
            }
            public CompanionHost.TunnelMode fromString(String s) { throw new UnsupportedOperationException(); }
        });
        mode.setValue(parseMode(settings.getProperty("mode")));
        TextField cloudflared = owner.textField("cloudflared location (blank: find it automatically)");
        cloudflared.setText(settings.getProperty("cloudflared", ""));
        Button locate = owner.btn("Locate cloudflared…", () -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Locate cloudflared");
            var file = chooser.showOpenDialog(stage);
            if (file != null) cloudflared.setText(file.getAbsolutePath());
        });
        Button download = owner.btn("Copy download link", () -> copy(CloudflaredTunnel.DOWNLOAD_PAGE));
        Label cloudflaredFound = new Label();
        Runnable detect = () -> cloudflaredFound.setText(CloudflaredTunnel.locate(cloudflared.getText()).isPresent()
            ? "cloudflared found." : "cloudflared not found. Install it from Cloudflare's download page, then locate it.");
        cloudflared.textProperty().addListener((o, a, b) -> detect.run());
        detect.run();
        TextField own = owner.textField("https://maps.example.com");
        own.setText(settings.getProperty("ownAddress", ""));
        TextField port = owner.textField("Port");
        port.setText(settings.getProperty("port", String.valueOf(CompanionServer.DEFAULT_PORT)));
        VBox quick = new VBox(6, new HBox(8, cloudflared, locate, download), cloudflaredFound, cloudflaredHelp());
        Runnable modeChanged = () -> {
            quick.setVisible(mode.getValue() == CompanionHost.TunnelMode.QUICK_TUNNEL);
            quick.setManaged(quick.isVisible());
            own.setVisible(mode.getValue() == CompanionHost.TunnelMode.OWN_ADDRESS);
            own.setManaged(own.isVisible());
        };
        mode.valueProperty().addListener((o, a, b) -> modeChanged.run());
        modeChanged.run();

        link.setEditable(false);
        link.setPrefColumnCount(36);
        Button copyLink = owner.btn("Copy link", () -> { if (!link.getText().isBlank()) copy(link.getText()); });
        toggle.setOnAction(e -> {
            if (toggle.isSelected()) {
                toggle.setSelected(false);
                int portNumber;
                try {
                    portNumber = Integer.parseInt(port.getText().trim());
                    if (portNumber < 1024 || portNumber > 65535) throw new NumberFormatException();
                } catch (NumberFormatException ex) {
                    owner.showInfo("Choose another port", "The port must be a number between 1024 and 65535.");
                    return;
                }
                if (map.getValue() == null) {
                    owner.showInfo("No map to share", "Create a map first, then choose it here.");
                    return;
                }
                settings.setProperty("map." + campaignId, map.getValue());
                settings.setProperty("mode", mode.getValue().name());
                settings.setProperty("cloudflared", cloudflared.getText().trim());
                settings.setProperty("ownAddress", own.getText().trim());
                settings.setProperty("port", String.valueOf(portNumber));
                saveSettings(settings);
                start(new CompanionHost.Options(portNumber, mode.getValue(), cloudflared.getText().trim(),
                    own.getText().trim()), map.getValue());
            } else {
                stopWithConfirm();
            }
        });
        stopButton = owner.btn("Stop hosting", this::stopWithConfirm);
        stopButton.setId("stop-hosting");
        FlowPane indicators = new FlowPane(16, 6, serverStatus, tunnelStatus, viewerStatus);
        message.setWrapText(true);
        message.setMaxWidth(640);
        hosting.getChildren().setAll(
            labelled("Shared map", map), labelled("Players connect through", mode), quick, own,
            labelled("Port", port),
            new HBox(12, toggle, stopButton, indicators), new HBox(8, link, copyLink), message);
        renderStatus();
    }

    private void stopWithConfirm() {
        CompanionHost host = CompanionHost.current();
        if (host != null && !host.status().viewers().isEmpty() && !confirm("Stop hosting live maps?",
                host.status().viewers().size() + " player(s) are watching and will be disconnected.")) {
            renderStatus();
            return;
        }
        stopHosting();
        renderStatus();
    }

    private void start(CompanionHost.Options options, String mapId) {
        String hostKey = CloudKeys.of(user);
        toggle.setDisable(true);
        message.setText("Starting...");
        owner.background(() -> CompanionHost.start(new CompanionHost.Context(Cloud.store(), Cloud::isOffline, campaignId,
                campaignName, hostKey, CompanionHosting.webOrigin(Cloud.config().webOrigin(), CompanionHost.projectIdOf(Cloud.config().databaseUrl())),
                campaignRoot),
            options, status -> Platform.runLater(this::renderStatus)), host -> {
            toggle.setDisable(false);
            try {
                feed = new Feed(repos, host, mapId, user);
            } catch (RuntimeException e) {
                stopHosting();
                owner.showError("Couldn't share the map", e);
            }
            renderStatus();
        }, error -> {
            toggle.setDisable(false);
            message.setText(BaseScene.friendlyError(error));
            renderStatus();
        });
    }

    private static void stopHosting() {
        Feed f = feed;
        feed = null;
        if (f != null) f.stop();
        CompanionHost host = CompanionHost.current();
        if (host != null) host.stop();
    }

    private void renderStatus() {
        CompanionHost host = CompanionHost.current();
        if (stopButton != null) stopButton.setDisable(host == null);
        if (host == null) {
            toggle.setSelected(false);
            serverStatus.setText("Server: off");
            tunnelStatus.setText("Link: none");
            viewerStatus.setText("Players: 0");
            link.setText("");
            renderViewers(List.of());
            return;
        }
        CompanionHost.Status status = host.status();
        toggle.setSelected(true);
        serverStatus.setText("Server: " + words(status.server()));
        tunnelStatus.setText("Link: " + (status.link() != null ? "live" : words(status.tunnel())));
        viewerStatus.setText("Players: " + status.viewers().size());
        link.setText(status.link() == null ? "" : status.link());
        if (status.message() != null && !status.message().isBlank()) message.setText(status.message());
        renderViewers(status.viewers());
    }

    private void renderViewers(List<CompanionServer.Viewer> list) {
        if (list.isEmpty()) {
            viewers.getChildren().setAll(owner.body("Nobody is watching."));
            return;
        }
        Map<String, String> names = characterNames();
        viewers.getChildren().clear();
        for (CompanionServer.Viewer v : list) {
            Button disconnect = owner.btn("Disconnect", () -> {
                CompanionHost host = CompanionHost.current();
                if (host != null) host.server().ifPresent(s -> s.disconnect(v.accountKey()));
            });
            HBox row = new HBox(10, new Label(v.username() + " — " + names.getOrDefault(v.characterId(), "character")),
                disconnect);
            row.setAlignment(Pos.CENTER_LEFT);
            viewers.getChildren().add(row);
        }
    }

    // ── Assignments ─────────────────────────────────────────────────────────

    /** Who follows which character on the web, worked out from the campaign's character links. */
    record LinkedPeople(CampaignRecord record, List<PlayerCharacter> characters) { }

    private void reloadPeople() {
        people.getChildren().setAll(owner.body("Loading members..."));
        owner.background(() -> syncLinks(repos, campaignId, user), this::renderPeople,
            error -> people.getChildren().setAll(owner.body(BaseScene.friendlyError(error))));
    }

    /**
     * Grants each campaign member exactly the characters linked to their account (Campaign
     * Members → Characters), so the GM never maps people by hand. Runs off the UI thread.
     */
    static LinkedPeople syncLinks(CampaignRepositories repos, String campaignId, String gm) {
        CampaignRecord record = CampaignDirectory.shared().find(campaignId).orElse(null);
        if (record == null || !record.isDm(gm)) return new LinkedPeople(record, List.of());
        List<PlayerCharacter> characters = repos.players().list();
        Map<String, List<String>> links = new LinkedHashMap<>();
        Map<String, Long> epochs = new LinkedHashMap<>();
        record.members.forEach((key, member) -> {
            List<String> linked = characters.stream()
                .filter(pc -> pc.getId() != null && pc.isOwnedBy(member.username)).map(PlayerCharacter::getId).toList();
            if (linked.isEmpty()) return;
            links.put(key, linked);
            epochs.put(key, member.epoch != null ? member.epoch
                : CampaignDirectory.shared().ensureEpoch(campaignId, gm, key));
        });
        CharacterAssignments.of(repos.campaignRoot()).matchLinks(epochs, links, CloudKeys.of(gm));
        return new LinkedPeople(record, characters);
    }

    private void renderPeople(LinkedPeople linked) {
        CampaignRecord record = linked.record();
        if (record == null) {
            people.getChildren().setAll(owner.body("This campaign isn't in the directory."));
            return;
        }
        if (!record.isDm(user)) {
            people.getChildren().setAll(owner.body("Only a Game Master of this campaign can see who follows which character."));
            return;
        }
        people.getChildren().setAll(owner.body("Each player automatically follows the characters linked to their account. "
            + "To change who plays whom, open Campaign Members and use Characters beside the player."));
        record.members.values().stream()
            .sorted(java.util.Comparator.comparing(m -> m.username, String.CASE_INSENSITIVE_ORDER))
            .forEach(member -> {
                String names = linked.characters().stream().filter(pc -> pc.isOwnedBy(member.username))
                    .map(pc -> pc.getName() == null || pc.getName().isBlank() ? pc.getId() : pc.getName())
                    .collect(java.util.stream.Collectors.joining(", "));
                String role = member.role == CampaignRecord.Role.DM
                    ? " (" + com.dnd.ui.i18n.UiTranslator.text("Game Master") + ")" : "";
                Label row = new Label(member.username + role + " — "
                    + (names.isEmpty() ? com.dnd.ui.i18n.UiTranslator.text("no character linked") : names));
                row.setWrapText(true);
                people.getChildren().add(row);
            });
        people.getChildren().add(owner.btn("Refresh", this::reloadPeople));
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private TitledPane cloudflaredHelp() {
        VBox steps = new VBox(6);
        steps.setMaxWidth(600);
        for (String line : List.of(
            "cloudflared is Cloudflare's free tunnel program. It gives players a web link to this computer without "
                + "changing your router.",
            "1. Click \"Copy download link\" and open the link in your browser.",
            "2. Under Windows, download the 64-bit file (cloudflared-windows-amd64.exe).",
            "3. Save it in any folder you keep, for example Documents. It doesn't need installing.",
            "4. Click \"Locate cloudflared…\" and choose the downloaded file.",
            "5. When \"cloudflared found.\" appears, click \"Host live maps\".",
            "If Windows asks whether to allow it on the network, choose Allow. Almerion starts and stops cloudflared "
                + "for you; you never need to run it yourself.")) {
            Label step = new Label(line);
            step.setWrapText(true);
            steps.getChildren().add(step);
        }
        TitledPane help = new TitledPane("How do I get cloudflared?", steps);
        help.setExpanded(false);
        help.setAnimated(false);
        return help;
    }

    private Map<String, String> characterNames() {
        Map<String, String> names = new LinkedHashMap<>();
        try {
            for (PlayerCharacter pc : repos.players().list()) names.put(pc.getId(), pc.getName());
        } catch (RuntimeException ignored) {
            // Names are cosmetic here.
        }
        return names;
    }

    private HBox labelled(String text, javafx.scene.Node control) {
        Label label = new Label(text);
        label.setMinWidth(180);
        HBox row = new HBox(10, label, control);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static String words(CompanionHost.State state) {
        return switch (state) {
            case STOPPED -> "off";
            case STARTING -> "starting";
            case RUNNING -> "running";
            case FAILED -> "problem";
        };
    }

    private static CompanionHost.TunnelMode parseMode(String value) {
        try {
            return value == null ? CompanionHost.TunnelMode.QUICK_TUNNEL : CompanionHost.TunnelMode.valueOf(value);
        } catch (IllegalArgumentException e) {
            return CompanionHost.TunnelMode.QUICK_TUNNEL;
        }
    }

    private static void copy(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private static boolean confirm(String header, String text) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText(header);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private static Properties loadSettings() {
        Properties p = new Properties();
        if (Files.isRegularFile(SETTINGS)) {
            try (InputStream in = Files.newInputStream(SETTINGS)) {
                p.load(in);
            } catch (IOException ignored) {
                // Defaults.
            }
        }
        return p;
    }

    private static void saveSettings(Properties p) {
        try {
            Files.createDirectories(SETTINGS.getParent());
            try (OutputStream out = Files.newOutputStream(SETTINGS)) {
                p.store(out, "Almerion web companion hosting");
            }
        } catch (IOException ignored) {
            // Settings are a convenience.
        }
    }

    /**
     * Feeds the shared live map draft to the server: recomputes every assigned character's view on
     * the JavaFX thread when the map changes, and at least once a second for token moves made by
     * other windows.
     */
    static final class Feed {
        private final CampaignRepositories repos;
        private final CompanionHost host;
        private final LiveMapDrafts.Draft draft;
        private final String sceneId = UUID.randomUUID().toString();
        private final Timeline timer;
        private final Object listenerKey = new Object();
        private Map<String, String> names = Map.of();
        private long namesLoadedAt;
        private final String gm;
        private final java.util.concurrent.atomic.AtomicBoolean syncing = new java.util.concurrent.atomic.AtomicBoolean();
        private long linksSyncedAt;

        Feed(CampaignRepositories repos, CompanionHost host, String mapId, String gm) {
            this.repos = repos;
            this.host = host;
            this.gm = gm;
            this.draft = LiveMapDrafts.acquire(repos, mapId, HOLDER);
            draft.listen(listenerKey, this::refresh);
            host.server().ifPresent(s -> s.setPlayerActions(
                new com.dnd.web.CompanionPlayers(repos.campaignRoot(), mapId, host.assignments())));
            timer = new Timeline(new KeyFrame(Duration.seconds(1), e -> refresh()));
            timer.setCycleCount(Timeline.INDEFINITE);
            timer.play();
            refresh();
        }

        private void refresh() {
            if (CompanionHost.current() != host) {
                stop();
                return;
            }
            long now = System.currentTimeMillis();
            if (now - namesLoadedAt > 10_000) {
                try {
                    Map<String, String> next = new LinkedHashMap<>();
                    for (PlayerCharacter pc : repos.players().list())
                        if (pc.getId() != null) next.put(pc.getId(), pc.getName() == null ? "" : pc.getName());
                    names = Map.copyOf(next);
                    host.assignments().retainCharacters(names.keySet());
                } catch (RuntimeException ignored) {
                    // Keep the last list; a failed read must not drop anyone's grants.
                }
                namesLoadedAt = now;
            }
            if (now - linksSyncedAt > 30_000 && syncing.compareAndSet(false, true)) {
                linksSyncedAt = now;
                Thread sync = new Thread(() -> {
                    try {
                        syncLinks(repos, host.context().campaignId(), gm);
                    } catch (RuntimeException e) {
                        java.util.logging.Logger.getLogger(WebCompanionWindow.class.getName())
                            .fine("Character links couldn't be refreshed: " + e.getClass().getSimpleName());
                    } finally {
                        syncing.set(false);
                    }
                }, "almerion-companion-links");
                sync.setDaemon(true);
                sync.start();
            }
            List<String> assigned = host.assignments().all().stream().map(CharacterAssignments.Grant::characterId)
                .distinct().toList();
            try {
                host.publish(CompanionWorlds.build(draft.map(), sceneId, repos.campaignRoot(), names, assigned,
                    (map, viewer) -> sightOf(repos, map, viewer)));
            } catch (RuntimeException e) {
                java.util.logging.Logger.getLogger(WebCompanionWindow.class.getName())
                    .warning("Live map view couldn't be computed: " + e.getClass().getSimpleName());
            }
        }

        void stop() {
            timer.stop();
            draft.unlisten(listenerKey);
            draft.release(HOLDER);
        }
    }

    /** A viewer's range with the bonuses of their race, class and equipped items added to their own and their effects'. */
    static com.dnd.model.world.map.SightRanges.Result sightOf(CampaignRepositories repos,
                                                              com.dnd.model.world.map.GameMap map,
                                                              com.dnd.model.world.map.PlayerToken viewer) {
        PlayerCharacter pc = viewer.getCharacter();
        int bonus = 0;
        boolean light = false;
        if (pc != null) {
            try {
                var race = pc.getRaceId() == null ? null : repos.races().getById(pc.getRaceId());
                if (race != null) bonus += race.getSightBonus();
                var cls = pc.getClassId() == null ? null : repos.classes().getById(pc.getClassId());
                if (cls != null) bonus += cls.getSightBonus();
                if (pc.getItems() != null) {
                    for (var owned : pc.getItems()) {
                        if (!owned.isEquipped() || owned.getItemId() == null) continue;
                        var item = repos.items().getById(owned.getItemId());
                        if (item == null) continue;
                        bonus += item.getSightBonus();
                        light |= item.isLightSource();
                    }
                }
            } catch (RuntimeException ignored) {
                // A catalog that can't be read costs the bonuses, not the view.
            }
        }
        return com.dnd.model.world.map.SightRanges.of(map, viewer, bonus, light);
    }
}
