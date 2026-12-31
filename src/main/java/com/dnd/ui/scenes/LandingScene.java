package com.dnd.ui.scenes;

import com.dnd.ui.SceneType;
import com.dnd.ui.UiSession;
import com.dnd.ui.i18n.LanguagePicker;
import com.dnd.update.UpdateChecker;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

public class LandingScene extends BaseScene {
    public LandingScene(UiSession uiSession) { super(uiSession); }

    @Override
    public Scene build() {
        VBox root = centeredVBox(20);
        root.getStyleClass().add("root");

        root.getChildren().addAll(
            title("⚔  Almerion  ⚔"),
            subtitle(uiSession.isLoggedIn()
                ? "Logged in as " + uiSession.getCurrentUser().getUsername() + " - choose your role to begin"
                : "Choose your role to begin"),
            spacer(),
            tour("tour-gm", btn("Game Master", () -> PlayerModeUi.enterGm(this))),
            // Players don't pick a campaign: the GM hosts one and their token grants entry to it.
            tour("tour-player", btn("Player", () -> PlayerModeUi.enterPlayer(this))),
            spacer(),
            btn("Log Out", () -> { uiSession.setCurrentUser(null); uiSession.getRouter().goTo(SceneType.LOGIN); })
        );
        String version = UpdateChecker.currentVersion();
        if (version != null) {
            Label versionLabel = body("Version " + version);
            versionLabel.getStyleClass().add("muted-label");
            root.getChildren().add(versionLabel);
        }
        tour("tour-language", LanguagePicker.pinTopRight(root));

        return wrapInScene(root);
    }
}
