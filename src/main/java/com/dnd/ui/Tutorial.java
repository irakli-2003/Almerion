package com.dnd.ui;

import com.dnd.data.AppHome;
import javafx.application.Platform;
import javafx.event.EventHandler;
import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.Shape;
import javafx.stage.PopupWindow;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The first-login tutorial. Each main screen has a chapter that points at its real buttons, shown the
 * first time an account reaches that screen. Skipping any chapter ends the whole tutorial.
 */
public final class Tutorial {
    /** {@code target} is the id of the node to point at, or null for a card in the middle of the window. */
    record Step(String target, String title, String text) {}

    static final Map<SceneType, List<Step>> CHAPTERS = new EnumMap<>(Map.of(
        SceneType.LANDING, List.of(
            new Step(null, "Welcome to Almerion",
                "This short tour shows the main buttons, one screen at a time. You can skip it now and take it again "
                    + "later: open a campaign as Game Master and click “Guide”."),
            new Step("tour-language", "Language",
                "Change the language of the whole app here. The same button is at the bottom of every window."),
            new Step("tour-gm", "Game Master",
                "Choose this to create a campaign, prepare it and run the game."),
            new Step("tour-player", "Player",
                "Choose this to join a campaign that someone else runs and play your own character. "
                    + "The tour continues on the screen you open next.")),
        SceneType.CAMPAIGN_SELECTION, List.of(
            new Step("tour-create", "Create a campaign",
                "Start here if the list is empty. A new campaign comes with a ready-made starter world, "
                    + "unless you choose to start blank."),
            new Step("tour-campaigns", "Your campaigns",
                "The campaigns you run are listed here. Double-click one to open it."),
            new Step("tour-invite", "Invite players",
                "Select a campaign, then invite a friend with their account code. They find the code under “Join Campaign”."),
            new Step("tour-join", "Join a campaign",
                "Your own account code and the invitations you have received are here."),
            new Step("tour-github", "Work on several computers",
                "Optional: link a free GitHub account to keep a campaign the same on all your computers "
                    + "or to prepare it together with another GM."),
            new Step("tour-backups", "Backups",
                "Save a whole campaign to one file, bring it back, or return to an earlier restore point.")),
        SceneType.DM_MENU, List.of(
            new Step("tour-prepare", "Prepare the session",
                "Write your session notes in the storyline, keep secrets in the lore book, and place locations on the world map. "
                    + "Battle maps open from links in your notes."),
            new Step("tour-host", "Share the game with players",
                "Start here on game day. Players can follow in a browser on your network, in this app over the internet, "
                    + "or on the Almerion website with live maps."),
            new Step("tour-members", "Members",
                "Accept players and connect each account to its character."),
            new Step("tour-music", "Music",
                "Play music and sounds from this computer. The starter pack in the Music Panel adds free playlists."),
            new Step("tour-players", "Player characters",
                "Every character has a card here. Click a card to edit it, or create a new character step by step."),
            new Step("tour-world", "Worldbuilding",
                "All creatures, maps, items, spells and rules of your campaign. Open a list to add your own or change what is there."),
            new Step("tour-guide", "Guide",
                "Not sure how something is done? The guide explains it step by step. You can also take this tour again from there.")),
        SceneType.PLAYER_ONLINE_SESSION, List.of(
            new Step("tour-join", "Join a campaign",
                "Give your account code to your GM, or enter the join code your GM gave you."),
            new Step("tour-my-campaigns", "Your campaigns",
                "Campaigns you belong to appear here. When the GM starts a session, click “Join Live Session”. "
                    + "If no character is linked to you yet, you can look through the free ones and tell your GM which you want."))
    ));

    private static final String ACTIVE = "almerion.tutorial";
    private static final double GAP = 14;
    private static final double MARGIN = 12;
    private static final double CARD_WIDTH = 380;

    private static TutorialProgress progress;
    private static Path progressHome;

    private final Scene scene;
    private final SceneType type;
    private final String username;
    private final List<Step> steps;
    private final Parent screen;
    private int index;
    private final StackPane wrapper = new StackPane();
    private final Pane overlay = new Pane();
    private final Rectangle frame = new Rectangle();
    private final Label title = new Label();
    private final Label text = new Label();
    private final Label count = new Label();
    private final Button skip = button("Skip tutorial", this::skip);
    private final Button back = button("Back", () -> show(index - 1));
    private final Button next = button("Next", this::next);
    private final HBox buttons = new HBox(8);
    private final VBox card = new VBox(10);
    private final Runnable pulse = this::follow;
    private final EventHandler<KeyEvent> keys = this::onKey;
    private final Map<ScrollPane, Double> scrolled = new java.util.HashMap<>();
    private String placed = "";
    private String scrollKey = "";

    private Tutorial(Scene scene, SceneType type, String username, List<Step> steps) {
        this.scene = scene;
        this.type = type;
        this.username = username;
        this.steps = steps;
        this.screen = scene.getRoot();
    }

    /** Starts the chapter for {@code type} over {@code scene} unless this account has already seen it. */
    static void showFor(SceneType type, Scene scene, String username) {
        List<Step> chapter = CHAPTERS.get(type);
        if (chapter == null || scene.getProperties().containsKey(ACTIVE) || progress().isSeen(username, type.name())) return;
        Window window = scene.getWindow();
        if (window != null && !window.isShowing()) {
            // The first window gets its bottom bar only once it is showing; the overlay has to go around that too.
            window.addEventHandler(WindowEvent.WINDOW_SHOWN, new EventHandler<>() {
                @Override public void handle(WindowEvent e) {
                    window.removeEventHandler(WindowEvent.WINDOW_SHOWN, this);
                    if (window.getScene() == scene) showFor(type, scene, username);
                }
            });
            return;
        }
        // Content inside a ScrollPane joins the scene only once its skin exists.
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        List<Step> available = chapter.stream()
            .filter(s -> s.target() == null || scene.lookup("#" + s.target()) != null).toList();
        if (available.stream().allMatch(s -> s.target() == null)) return;
        new Tutorial(scene, type, username, available).start();
    }

    /** Forgets what the account has seen, so every chapter is shown again. */
    public static void restart(String username) {
        progress().reset(username);
    }

    private static TutorialProgress progress() {
        Path home = AppHome.root();
        if (progress == null || !home.equals(progressHome)) {
            progress = TutorialProgress.load();
            progressHome = home;
        }
        return progress;
    }

    private void start() {
        scene.getProperties().put(ACTIVE, true);
        frame.getStyleClass().add("tutorial-frame");
        frame.setMouseTransparent(true);
        title.getStyleClass().add("section-label");
        title.setWrapText(true);
        text.getStyleClass().add("body-label");
        text.setWrapText(true);
        text.setMinHeight(Region.USE_PREF_SIZE);
        count.getStyleClass().add("muted-label");
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        buttons.getChildren().addAll(skip, space, count, back, next);
        buttons.setAlignment(Pos.CENTER_LEFT);
        count.setMinWidth(Region.USE_PREF_SIZE);
        card.setId("tutorial-card");
        card.getStyleClass().add("tutorial-card");
        card.getChildren().addAll(title, text, buttons);
        overlay.setId("tutorial-overlay");
        overlay.getChildren().addAll(new Rectangle(), frame, card);

        scene.setRoot(new StackPane());
        wrapper.getChildren().addAll(screen, overlay);
        scene.setRoot(wrapper);
        scene.addEventFilter(KeyEvent.ANY, keys);
        scene.addPostLayoutPulseListener(pulse);
        show(0);
    }

    private void show(int step) {
        index = Math.max(0, step);
        Step now = steps.get(index);
        title.setText(now.title());
        text.setText(now.text());
        count.setText((index + 1) + " / " + steps.size());
        back.setVisible(index > 0);
        back.setManaged(index > 0);
        next.setText(index == steps.size() - 1 ? "Done" : "Next");
        placed = "";
        scrollKey = "";
        next.requestFocus();
        Platform.requestNextPulse();
    }

    private void next() {
        if (index < steps.size() - 1) show(index + 1);
        else finish(List.of(type.name()));
    }

    private void skip() {
        finish(CHAPTERS.keySet().stream().map(Enum::name).toList());
    }

    private void finish(List<String> chapters) {
        progress().markSeen(username, chapters);
        scene.removeEventFilter(KeyEvent.ANY, keys);
        scene.removePostLayoutPulseListener(pulse);
        wrapper.getChildren().clear();
        scene.setRoot(screen);
        scene.getProperties().remove(ACTIVE);
        scrolled.forEach(ScrollPane::setVvalue);
    }

    private void onKey(KeyEvent e) {
        if (popupOpen()) return;
        boolean pressed = e.getEventType() == KeyEvent.KEY_PRESSED;
        List<Button> order = new ArrayList<>(List.of(skip, back, next));
        order.removeIf(b -> !b.isVisible());
        int focused = order.indexOf(scene.getFocusOwner());
        switch (e.getCode()) {
            case SPACE -> {
                if (focused >= 0) return;
            }
            case ESCAPE -> {
                if (pressed) skip();
            }
            case ENTER -> {
                if (pressed) (focused < 0 ? next : order.get(focused)).fire();
            }
            case TAB, LEFT, RIGHT -> {
                boolean backwards = e.getCode() == javafx.scene.input.KeyCode.LEFT || e.isShiftDown();
                if (pressed) order.get(Math.floorMod(focused + (backwards ? -1 : 1), order.size())).requestFocus();
            }
            default -> { }
        }
        e.consume();
    }

    private boolean popupOpen() {
        return Window.getWindows().stream().anyMatch(w -> w instanceof PopupWindow p && !(p instanceof Tooltip)
            && p.isShowing() && p.getOwnerWindow() == scene.getWindow());
    }

    /** Lists load in the background and windows are resized, so the target is followed on every pulse. */
    private void follow() {
        double w = overlay.getWidth();
        double h = overlay.getHeight();
        if (w <= 0 || h <= 0) return;
        Node target = steps.get(index).target() == null ? null : screen.lookup("#" + steps.get(index).target());
        if (target != null) scrollTo(target);
        Bounds hole = target == null ? null : visibleBounds(target);
        double buttonsWidth = buttons.prefWidth(-1) + card.snappedLeftInset() + card.snappedRightInset();
        double cardWidth = Math.min(Math.max(CARD_WIDTH, buttonsWidth), w - 2 * MARGIN);
        double cardHeight = Math.min(card.prefHeight(cardWidth), h - 2 * MARGIN);
        String key = w + "," + h + "," + cardHeight + "," + hole;
        if (key.equals(placed)) return;
        placed = key;

        Shape shade = new Rectangle(w, h);
        frame.setVisible(hole != null);
        if (hole != null) {
            frame.setX(hole.getMinX());
            frame.setY(hole.getMinY());
            frame.setWidth(hole.getWidth());
            frame.setHeight(hole.getHeight());
            shade = Shape.subtract(shade, new Rectangle(hole.getMinX(), hole.getMinY(), hole.getWidth(), hole.getHeight()));
        }
        shade.setFill(Color.rgb(0, 0, 0, 0.62));
        shade.setMouseTransparent(true);
        overlay.getChildren().set(0, shade);
        double[] at = place(hole, cardWidth, cardHeight, w, h);
        card.setPrefWidth(cardWidth);
        card.relocate(at[0], at[1]);
    }

    /** Below the target, else above, right or left of it; over its lower corner when nothing else fits. */
    static double[] place(Bounds hole, double cw, double ch, double w, double h) {
        if (hole == null) return new double[] {(w - cw) / 2, (h - ch) / 2};
        double x = clamp(hole.getMinX() + (hole.getWidth() - cw) / 2, MARGIN, w - cw - MARGIN);
        double y = clamp(hole.getMinY() + (hole.getHeight() - ch) / 2, MARGIN, h - ch - MARGIN);
        if (hole.getMaxY() + GAP + ch + MARGIN <= h) return new double[] {x, hole.getMaxY() + GAP};
        if (hole.getMinY() - GAP - ch - MARGIN >= 0) return new double[] {x, hole.getMinY() - GAP - ch};
        if (hole.getMaxX() + GAP + cw + MARGIN <= w) return new double[] {hole.getMaxX() + GAP, y};
        if (hole.getMinX() - GAP - cw - MARGIN >= 0) return new double[] {hole.getMinX() - GAP - cw, y};
        return new double[] {w - cw - MARGIN, h - ch - MARGIN};
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(value, max));
    }

    private Bounds visibleBounds(Node target) {
        Bounds b = overlay.sceneToLocal(target.localToScene(target.getLayoutBounds()));
        double x0 = Math.max(b.getMinX() - 5, 2);
        double y0 = Math.max(b.getMinY() - 5, 2);
        double x1 = Math.min(b.getMaxX() + 5, overlay.getWidth() - 2);
        double y1 = Math.min(b.getMaxY() + 5, overlay.getHeight() - 2);
        return x1 <= x0 || y1 <= y0 ? null : new BoundingBox(x0, y0, x1 - x0, y1 - y0);
    }

    private void scrollTo(Node target) {
        for (Parent p = target.getParent(); p != null; p = p.getParent()) {
            if (!(p instanceof ScrollPane pane) || pane.getContent() == null) continue;
            Node content = pane.getContent();
            double contentHeight = content.getLayoutBounds().getHeight();
            double view = pane.getViewportBounds().getHeight();
            Bounds in = content.sceneToLocal(target.localToScene(target.getLayoutBounds()));
            String key = contentHeight + "," + view + "," + in.getMinY();
            if (key.equals(scrollKey)) return;
            scrollKey = key;
            if (contentHeight <= view || view <= 0) return;
            scrolled.putIfAbsent(pane, pane.getVvalue());
            double top = in.getHeight() >= view ? in.getMinY() - 8 : in.getMinY() - (view - in.getHeight()) / 2;
            pane.setVvalue(clamp(top / (contentHeight - view), 0, 1));
            return;
        }
    }

    private static Button button(String caption, Runnable action) {
        Button b = new Button(caption);
        b.getStyleClass().add("dnd-button");
        b.setOnAction(e -> action.run());
        return b;
    }
}