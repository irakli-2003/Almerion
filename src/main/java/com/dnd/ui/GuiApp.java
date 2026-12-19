package com.dnd.ui;

import com.dnd.cli.core.CliSession;
import com.dnd.cli.core.SystemConsoleIO;
import com.dnd.cli.storage.CampaignStorage;
import com.dnd.ui.i18n.AppSettings;
import com.dnd.ui.i18n.TranslationService;
import com.dnd.ui.i18n.UiTranslator;
import javafx.application.Application;
import javafx.stage.Stage;

import java.util.Scanner;

public class GuiApp extends Application {
    @Override
    public void start(Stage primaryStage) {
        com.dnd.security.WindowsCertificateTrust.initialize();
        UiFonts.load();
        WindowOrder.install();
        TooltipPersistence.install();
        UiTranslator.install(TranslationService.createDefault(), AppSettings.load());
        primaryStage.getIcons().setAll(AppIcons.icons());
        AppIcons.install();
        ReportUi.install();
        CampaignStorage storage = new CampaignStorage();
        storage.ensureInitialized();
        CliSession session = new CliSession(storage, new SystemConsoleIO(new Scanner(System.in)));
        UiSession uiSession = new UiSession(session, storage, primaryStage);
        String version = com.dnd.update.UpdateChecker.currentVersion();
        primaryStage.setTitle(version == null
            ? "Almerion: Tabletop RPG Campaign Manager"
            : "Almerion: Tabletop RPG Campaign Manager v" + version);
        primaryStage.setWidth(900);
        primaryStage.setHeight(650);
        // "Windowed full screen": maximized with the OS chrome still visible, not true
        // (chromeless) full-screen mode - matches what the user asked for on every launch.
        primaryStage.setMaximized(true);
        Runnable close = () -> {
            var hostedSync = session.isOnline() && session.getFirebaseSync().isHost() ? session.getFirebaseSync() : null;
            if (session.isOnline()) session.setFirebaseSync(null);
            uiSession.lockPrivateAccount();
            // Network clean-up (hosted session, tunnel, server) must not freeze the window; wait a bounded time.
            Thread cleanup = new Thread(() -> {
                if (hostedSync != null) {
                    try {
                        hostedSync.delete();
                    } catch (RuntimeException failure) {
                        System.err.println("Could not remove the hosted session on exit; access expires automatically: " + failure.getMessage());
                    }
                }
                var companion = com.dnd.web.CompanionHost.current();
                if (companion != null) companion.stop();
                com.dnd.cloud.Cloud.signOut();
                javafx.application.Platform.runLater(primaryStage::close);
            }, "almerion-exit-cleanup");
            cleanup.setDaemon(true);
            cleanup.start();
            var deadline = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(10));
            deadline.setOnFinished(e -> primaryStage.close());
            deadline.play();
        };
        primaryStage.setOnCloseRequest(e -> {
            e.consume();
            if (!com.dnd.ui.scenes.WebCompanionWindow.confirmClose()) return;
            uiSession.getRouter().leaveCampaign(close);
        });
        uiSession.getRouter().goTo(SceneType.LOGIN);
        primaryStage.show();
        Thread.startVirtualThread(() -> {
            try {
                var root = com.dnd.data.CampaignRestorePoints.deviceRoot(
                    storage.getCustomCampaignRoot().resolve("campaign"));
                com.dnd.data.CampaignRestorePoints.enforceDeviceRetention(root);
            } catch (java.io.IOException | SecurityException e) {
                System.getLogger(GuiApp.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not enforce local restore-point retention.", e);
            }
        });
        PatchNotesPrompt.showIfNeeded(primaryStage);
        InstallScopePrompt.showIfNeeded(primaryStage);
        UpdatePrompt.checkInBackground(primaryStage, () -> uiSession.getRouter().leaveCampaign(() -> {
            if (com.dnd.update.UpdateChecker.restart()) {
                close.run();
            } else {
                if (uiSession.isDm() && uiSession.getRouter().isCampaignOpen() && uiSession.campaignRoot() != null) {
                    com.dnd.sync.CampaignSyncService.shared().opened(uiSession.campaignRoot());
                }
                new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING,
                    "The app could not restart. The update will be applied next time.").showAndWait();
            }
        }));
    }

    @Override
    public void stop() {
        // Fallback for JavaFX shutdowns that did not go through the primary window's close request.
        com.dnd.sync.CampaignSyncService.shared().shutdown(20_000);
        com.dnd.ui.music.MusicPlayer.get().shutdown();
        com.dnd.lan.LanSessionServer.stopShared();
        var companion = com.dnd.web.CompanionHost.current();
        if (companion != null) {
            Thread stopper = new Thread(companion::stop, "almerion-companion-stop");
            stopper.setDaemon(true);
            stopper.start();
            try {
                stopper.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static void launch(String[] args) {
        Application.launch(GuiApp.class, args);
    }
}
