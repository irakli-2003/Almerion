package com.dnd.ui.scenes.player;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.ui.SceneType;
import com.dnd.ui.UiSession;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;

public class PlayerHomeScene extends PlayerSheetScene {
    public PlayerHomeScene(UiSession uiSession) { super(uiSession); }

    @Override
    public Scene build() {
        VBox root = new VBox(0);
        root.getStyleClass().add("root");
        root.getChildren().addAll(backBar(SceneType.PLAYER_ONLINE_SESSION),
            com.dnd.ui.scenes.PlayerModeUi.banner(this));

        VBox content = new VBox(18);
        content.setPadding(new Insets(20, 40, 40, 40));
        Label mapState = body(com.dnd.security.FirebaseSessionSync.PROJECTOR_DISABLED);
        mapState.setWrapText(true);
        VBox mapArea = new VBox(8, sectionLabel("Shared map"), mapState);
        mapArea.setMinHeight(240);
        VBox sheet = new VBox(12);
        content.getChildren().addAll(mapArea,
            new PlayerTurnPanel(uiSession, uiSession.getSession().getActivePlayerCharacterId()), sheet);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        root.getChildren().add(scroll);
        refreshSheet(sheet);

        Scene scene = wrapInScene(root);
        var sync = uiSession.getSession().getFirebaseSync();
        if (sync != null && !sync.isHost()) {
            final String[] lastSnapshot = {null};
            javafx.animation.Timeline refresh = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
                javafx.util.Duration.seconds(1), e -> {
                    String latest = sync.getAppliedSnapshot();
                    if (latest != null && !latest.equals(lastSnapshot[0])) {
                        lastSnapshot[0] = latest;
                        refreshSheet(sheet);
                    }
                }));
            refresh.setCycleCount(javafx.animation.Animation.INDEFINITE);
            refresh.play();
            scene.windowProperty().addListener((o, oldWindow, newWindow) -> {
                if (oldWindow != null && newWindow == null) {
                    refresh.stop();
                }
            });
        }
        return scene;
    }

    private void refreshSheet(VBox content) {
        CampaignRepositories repos = new CampaignRepositories(uiSession.campaignRoot());
        String id = uiSession.getSession().getActivePlayerCharacterId();
        String username = uiSession.isLoggedIn() ? uiSession.getCurrentUser().getUsername() : null;
        PlayerCharacter pc = PlayerVitalsPanel.availableCharacter(repos, id, username);
        content.getChildren().clear();
        if (pc == null) {
            content.getChildren().add(body("Character not found."));
            return;
        }
        showSheet(content, pc, repos);
        content.getChildren().add(new FlowPane(10, 10,
            btn("Edit My Profile", () -> uiSession.getRouter().goTo(SceneType.CHARACTER_PROFILE)),
            btn("Level up", () -> com.dnd.ui.scenes.UpgradeRequestsUi.show(this)),
            btn("Class Upgrade Tree", () -> com.dnd.ui.scenes.UpgradeTreeWindow.showCharacter(this, repos, pc, () -> {}, false)),
            com.dnd.ui.scenes.SessionChatUi.button(this),
            btn("Online Session", () -> uiSession.getRouter().goTo(SceneType.PLAYER_ONLINE_SESSION))));
    }
}
