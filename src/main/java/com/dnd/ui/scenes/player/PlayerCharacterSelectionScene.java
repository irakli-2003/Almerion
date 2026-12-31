package com.dnd.ui.scenes.player;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.ui.SceneType;
import com.dnd.ui.UiSession;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.List;

public class PlayerCharacterSelectionScene extends PlayerSheetScene {
    public PlayerCharacterSelectionScene(UiSession uiSession) { super(uiSession); }

    @Override
    public Scene build() {
        VBox root = new VBox(0);
        root.getStyleClass().add("root");
        root.getChildren().add(backBar(SceneType.PLAYER_ONLINE_SESSION));
        root.getChildren().add(com.dnd.ui.scenes.PlayerModeUi.banner(this));

        VBox content = new VBox(16);
        content.setPadding(new Insets(30, 60, 40, 60));

        Label error = body("");
        error.setStyle("-fx-text-fill: #e07070;");

        CampaignRepositories repos = new CampaignRepositories(
            uiSession.getSession().getCampaignContext().getPath());

        // Only characters the DM hasn't already handed to someone else are offered, so this
        // fallback can't be used to walk into another player's sheet.
        String username = uiSession.isLoggedIn() ? uiSession.getCurrentUser().getUsername() : null;
        List<PlayerCharacter> roster = repos.players().list();
        List<PlayerCharacter> assigned = roster.stream().filter(pc -> pc.isOwnedBy(username)).toList();
        List<PlayerCharacter> players = assigned.isEmpty() ? roster.stream()
            .filter(pc -> pc.getOwnerUsername() == null || pc.getOwnerUsername().isBlank()).toList() : assigned;

        ListView<String> list = new ListView<>();
        list.getStyleClass().add("dnd-list-view");
        for (PlayerCharacter pc : players) {
            String label = pc.getName() != null && !pc.getName().isEmpty() ? pc.getName() : pc.getId();
            list.getItems().add(label);
        }
        list.setPrefHeight(200);

        PasswordField passField = passwordField("Password (if required)");
        Label passHint = body("Enter password if this character is password protected.");

        Button selectBtn = btn("Play This Character", () -> {
            int idx = list.getSelectionModel().getSelectedIndex();
            if (idx < 0) { error.setText("Please select a character."); return; }
            PlayerCharacter pc = PlayerVitalsPanel.availableCharacter(repos, players.get(idx).getId(), username);
            if (pc == null) { error.setText("That character is no longer available. Refresh the list."); return; }
            if (!pc.isOwnedBy(username) && pc.hasPassword()) {
                if (!pc.checkPassword(passField.getText())) {
                    error.setText("Incorrect password.");
                    return;
                }
            }
            uiSession.getSession().setActivePlayerCharacterId(pc.getId());
            uiSession.getRouter().goTo(SceneType.PLAYER_HOME);
        });

        VBox sheet = new VBox(12);
        list.getSelectionModel().selectedIndexProperty().addListener((o, old, now) -> {
            sheet.getChildren().clear();
            int idx = now.intValue();
            PlayerCharacter pc = idx < 0 ? null
                : PlayerVitalsPanel.availableCharacter(repos, players.get(idx).getId(), username);
            if (pc == null) return;
            if (pc.isOwnedBy(username) || pc.freeToBrowse()) showSheet(sheet, pc, repos);
            else sheet.getChildren().add(body("This character is password protected, so its sheet is hidden."));
        });

        content.getChildren().addAll(
            title("Choose Your Character"),
            subtitle("Campaign: " + uiSession.getSession().getCampaignContext().getName()),
            body(players.isEmpty()
                ? "No characters are available to you in this session. Ask your GM to assign one to your account."
                : assigned.isEmpty() ? "Waiting for a link? Ask your GM to assign your sheet, then refresh. "
                    + "Select a character to read its sheet. You can also play an unassigned one."
                    : "Choose one of the characters your GM linked to your account."),
            list, passHint, passField, error, selectBtn,
            btn("Refresh characters", () -> uiSession.getRouter().goTo(SceneType.PLAYER_CHARACTER_SELECTION)),
            sheet
        );
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        root.getChildren().add(scroll);
        return wrapInScene(root);
    }
}
