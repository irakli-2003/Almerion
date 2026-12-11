package com.dnd.ui;

import com.dnd.data.AppHome;
import com.dnd.ui.i18n.UiTranslator;
import com.dnd.update.InstallScope;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Stage;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Asks users of an older all-users installation to reinstall Almerion for their own Windows
 * account, because app updates keep the existing installation where it is.
 */
public final class InstallScopePrompt {
    private static final Logger LOGGER = Logger.getLogger(InstallScopePrompt.class.getName());
    private static final String DISMISSED = "install-scope-notice-dismissed";

    private InstallScopePrompt() {}

    public static void showIfNeeded(Stage owner) {
        Path folder = InstallScope.sharedInstallFolder().orElse(null);
        if (folder == null) return;
        Path dismissed = AppHome.resolve("data", DISMISSED);
        if (Files.exists(dismissed)) return;

        ButtonType installedApps = new ButtonType("Open Installed apps", ButtonBar.ButtonData.LEFT);
        ButtonType download = new ButtonType("Get the installer", ButtonBar.ButtonData.LEFT);
        ButtonType later = new ButtonType("Remind me later", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType never = new ButtonType("Don't show again", ButtonBar.ButtonData.OTHER);
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "", installedApps, download, later, never);
        if (owner != null && owner.isShowing()) alert.initOwner(owner);
        alert.setTitle("Almerion installation");
        alert.setHeaderText("Almerion is installed for every Windows user on this PC");
        alert.setContentText(UiTranslator.text(
            "Almerion now installs only for the Windows account that runs setup, so other people using this PC "
                + "can't see or open it. Updates keep the current installation where it is, so switch once:")
            + "\n\n" + UiTranslator.text("1. Close Almerion.")
            + "\n" + UiTranslator.text("2. In Installed apps, uninstall Almerion. Windows may ask for an administrator.")
            + "\n" + UiTranslator.text("3. Download the latest installer and run it while signed in to your own Windows account.")
            + "\n\n" + UiTranslator.text("Your campaigns, accounts and settings are kept: they are stored in your Windows profile, not in the app folder.")
            + "\n\n" + UiTranslator.text("Installed in: " + folder));
        alert.getDialogPane().setMinWidth(560);
        var css = InstallScopePrompt.class.getResource("/com/dnd/ui/styles/dnd-theme.css");
        if (css != null) alert.getDialogPane().getStylesheets().add(css.toExternalForm());
        ButtonType choice = alert.showAndWait().orElse(later);
        if (choice == installedApps) {
            open(() -> new ProcessBuilder("explorer.exe", "ms-settings:appsfeatures").start());
        } else if (choice == download) {
            open(() -> java.awt.Desktop.getDesktop().browse(URI.create(InstallScope.RELEASES_PAGE)));
        } else if (choice == never) {
            try {
                Files.createDirectories(dismissed.getParent());
                Files.writeString(dismissed, "dismissed\n");
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Could not remember that the installation notice was dismissed", e);
            }
        }
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void open(Action action) {
        Thread t = new Thread(() -> {
            try {
                action.run();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Could not open the installation help", e);
            }
        }, "install-scope-help");
        t.setDaemon(true);
        t.start();
    }
}
