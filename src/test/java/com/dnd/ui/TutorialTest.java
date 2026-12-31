package com.dnd.ui;

import com.dnd.auth.User;
import com.dnd.cli.core.CampaignContext;
import com.dnd.cli.core.CliSession;
import com.dnd.cli.storage.CampaignStorage;
import com.dnd.cloud.Cloud;
import com.dnd.cloud.CloudConfig;
import com.dnd.cloud.LocalCloudStore;
import com.dnd.ui.i18n.TranslationService;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Labeled;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class TutorialTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private CloudConfig oldConfig;
    private String oldHome;
    private UiSession session;
    private Stage stage;

    @BeforeClass public static void toolkit() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        Runnable start = () -> { Platform.setImplicitExit(false); ready.countDown(); };
        try { Platform.startup(start); } catch (IllegalStateException running) { Platform.runLater(start); }
        assertTrue(ready.await(20, TimeUnit.SECONDS));
    }

    @Before public void open() throws Exception {
        oldConfig = Cloud.config();
        Cloud.override(new LocalCloudStore(), new CloudConfig(false, "", "", "", ""));
        oldHome = System.getProperty("dnd.home");
        System.setProperty("dnd.home", temp.newFolder().getAbsolutePath());
        onFx(() -> {
            stage = new Stage();
            CampaignStorage storage = new CampaignStorage(temp.newFolder().toPath());
            CliSession cli = new CliSession(storage, null);
            session = new UiSession(cli, storage, stage);
            login("Frodo");
            session.setDm(true);
            cli.setCampaignContext(new CampaignContext("Quest", temp.newFolder().toPath()));
            stage.show();
        });
    }

    @After public void cleanup() throws Exception {
        onFx(() -> { for (Window w : List.copyOf(Window.getWindows())) w.hide(); });
        if (oldHome == null) System.clearProperty("dnd.home"); else System.setProperty("dnd.home", oldHome);
        Cloud.override(null, oldConfig);
    }

    @Test public void everyStepPointsAtSomethingOnItsScreen() throws Exception {
        onFx(() -> {
            for (SceneType type : Tutorial.CHAPTERS.keySet()) {
                session.setDm(type != SceneType.PLAYER_ONLINE_SESSION);
                session.getRouter().goTo(type);
                assertTrue(type + " has no tutorial", active());
                for (Tutorial.Step step : Tutorial.CHAPTERS.get(type)) {
                    assertTrue(type + " lacks " + step.target(),
                        step.target() == null || scene().lookup("#" + step.target()) != null);
                }
            }
        });
    }

    @Test public void finishedChapterStaysAwayButOtherScreensStillExplainThemselves() throws Exception {
        onFx(() -> {
            session.getRouter().goTo(SceneType.LANDING);
            var screenButton = scene().lookup("#tour-gm");
            for (int i = 0; i < Tutorial.CHAPTERS.get(SceneType.LANDING).size(); i++) {
                assertTrue(active());
                cardButton(i == Tutorial.CHAPTERS.get(SceneType.LANDING).size() - 1 ? "Done" : "Next").fire();
            }
            assertFalse(active());
            assertSame(screenButton, scene().lookup("#tour-gm"));
            session.getRouter().goTo(SceneType.LANDING);
            assertFalse(active());
            session.getRouter().goTo(SceneType.DM_MENU);
            assertTrue(active());
        });
    }

    @Test public void skippingEndsEveryChapterForThatAccountOnlyAndGuideBringsItBack() throws Exception {
        onFx(() -> {
            session.getRouter().goTo(SceneType.LANDING);
            cardButton("Skip tutorial").fire();
            session.getRouter().goTo(SceneType.DM_MENU);
            assertFalse(active());
            assertTrue(new TutorialProgress(Path.of(System.getProperty("dnd.home"), "data", "tutorial.json"))
                .isSeen("frodo", SceneType.PLAYER_ONLINE_SESSION.name()));

            ((Button) scene().lookup("#tour-guide")).fire();
            Scene guide = Window.getWindows().stream().filter(w -> w != stage && w instanceof Stage)
                .map(Window::getScene).findFirst().orElseThrow();
            ((Button) guide.lookup("#guide-retake")).fire();
            assertFalse(guide.getWindow().isShowing());
            assertTrue(active());
            cardButton("Skip tutorial").fire();

            login("Sam");
            session.getRouter().goTo(SceneType.DM_MENU);
            assertTrue(active());
        });
    }

    @Test public void firstWindowKeepsItsBottomBarAfterTheTutorial() throws Exception {
        onFx(() -> {
            ReportUi.install();
            stage.hide();
            Stage first = new Stage();
            var storage = new CampaignStorage(temp.newFolder().toPath());
            session = new UiSession(new CliSession(storage, null), storage, first);
            stage = first;
            login("Frodo");
            session.getRouter().goTo(SceneType.LANDING);
            assertFalse(active());
            first.show();
            assertTrue(active());
            cardButton("Skip tutorial").fire();
            assertTrue(scene().getRoot() instanceof javafx.scene.layout.BorderPane pane && pane.getBottom() != null);
        });
    }

    @Test public void tutorialIsFullyTranslatedIntoGeorgian() {
        var georgian = TranslationService.createDefault();
        georgian.setLanguage("ka");
        List<String> texts = new java.util.ArrayList<>();
        Tutorial.CHAPTERS.values().forEach(steps -> steps.forEach(s -> { texts.add(s.title()); texts.add(s.text()); }));
        assertEquals(List.of(), texts.stream().filter(t -> t.equals(georgian.lookup(t))).toList());
    }

    @Test public void keyboardReachesOnlyTheTutorial() throws Exception {
        onFx(() -> {
            session.getRouter().goTo(SceneType.LANDING);
            Button gm = (Button) scene().lookup("#tour-gm");
            gm.setOnAction(e -> fail("The screen under the tutorial was used"));
            gm.requestFocus();
            press(gm, KeyCode.SPACE);
            assertTrue(active());
            press(gm, KeyCode.ENTER);
            assertNotNull(cardButton("Back"));
            press(gm, KeyCode.ESCAPE);
            assertFalse(active());
        });
    }

    private static void press(Button target, KeyCode code) {
        for (var type : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
            javafx.event.Event.fireEvent(target, new KeyEvent(type, "", "", code, false, false, false, false));
        }
    }

    private void login(String name) {
        User user = new User();
        user.setUsername(name);
        session.setCurrentUser(user);
    }

    /** Scroll pane content can only be looked up once its skin exists. */
    private Scene scene() {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        return stage.getScene();
    }

    private boolean active() { return scene().lookup("#tutorial-overlay") != null; }

    private Button cardButton(String text) {
        return scene().lookup("#tutorial-card").lookupAll(".button").stream().map(Button.class::cast)
            .filter(b -> b.isVisible() && text.equals(((Labeled) b).getText())).findFirst().orElseThrow();
    }

    private interface Work { void run() throws Exception; }
    private static void onFx(Work work) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Platform.runLater(() -> {
            try { work.run(); } catch (Throwable problem) { error.set(problem); } finally { done.countDown(); }
        });
        assertTrue(done.await(25, TimeUnit.SECONDS));
        if (error.get() != null) throw new AssertionError(error.get());
    }
}