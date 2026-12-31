package com.dnd.ui.scenes.player;

import com.dnd.data.CampaignRepositories;
import com.dnd.data.PlayerProfileStore;
import com.dnd.lan.LanSheet;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.ui.ImageStore;
import com.dnd.ui.UiSession;
import com.dnd.ui.scenes.BaseScene;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/** A player-mode screen that shows a character's read-only sheet. */
abstract class PlayerSheetScene extends BaseScene {
    PlayerSheetScene(UiSession uiSession) { super(uiSession); }

    /** Adds the sheet to {@code content}. GM notes live outside the character, so they are never part of it. */
    final void showSheet(VBox content, PlayerCharacter pc, CampaignRepositories repos) {
        PlayerProfileStore profiles = new PlayerProfileStore(
            uiSession.isLoggedIn() ? uiSession.getCurrentUser().getUsername() : null);
        profiles.applyTo(pc);
        JsonNode sheet = LanSheet.build(pc, repos, "", s -> s, com.dnd.data.JsonMappers.create());
        ImageView portrait = new ImageView();
        portrait.setFitWidth(180);
        portrait.setFitHeight(180);
        portrait.setPreserveRatio(true);
        Image image = ImageStore.load(profiles.hasOwnPortrait(pc.getId())
            ? profiles.imagesRoot() : uiSession.campaignRoot(), pc.getImagePath());
        if (image != null) portrait.setImage(image);
        VBox overview = new VBox(6, title(sheet.path("name").asText()),
            body(sheet.path("race").asText() + "  |  " + sheet.path("className").asText()
                + (sheet.path("subclass").asText().isBlank() ? "" : " (" + sheet.path("subclass").asText() + ")")
                + "  |  Level " + sheet.path("level").asText()),
            body("HP: " + sheet.path("hp").path("current").asText() + " / " + sheet.path("hp").path("max").asText()
                + "  |  AC: " + sheet.path("armorClass").asText()
                + "  |  Speed: " + sheet.path("speed").asText()
                + "  |  Initiative: " + sheet.path("initiative").asText()),
            body("XP: " + pc.getXp() + (pc.getMaxMana() > 0
                ? "  |  Mana: " + pc.getCurrentMana() + " / " + pc.getMaxMana() : "")),
            body("Proficiency: " + sheet.path("proficiency").asText()
                + "  |  Passive perception: " + sheet.path("passivePerception").asText()
                + "  |  Hit dice: " + sheet.path("hitDice").asText()));
        if (pc.getDescription() != null && !pc.getDescription().isBlank()) {
            Label description = body(pc.getDescription());
            description.setWrapText(true);
            overview.getChildren().add(description);
        }
        content.getChildren().add(new HBox(20, portrait, overview));
        addRows(content, "Ability scores", sheet.path("abilities"), n ->
            n.path("name").asText() + ": " + n.path("score").asText()
                + " (" + n.path("mod").asText() + "), save " + n.path("save").asText());
        addRows(content, "Skills", sheet.path("skills"), n ->
            n.path("name").asText() + ": " + n.path("bonus").asText());
        addRows(content, "Attacks", sheet.path("attacks"), n ->
            n.path("name").asText() + "  " + n.path("toHit").asText() + "  " + n.path("damage").asText());
        addRows(content, "Actions", sheet.path("actions"), PlayerSheetScene::detail);
        addRows(content, "Features", sheet.path("classFeatures"), PlayerSheetScene::detail);
        addRows(content, "Passive abilities", sheet.path("passives"), PlayerSheetScene::detail);
        addRows(content, "Spells / Abilities", sheet.path("spells"), PlayerSheetScene::detail);
        addRows(content, "Inventory", sheet.path("items"), n ->
            detail(n) + "  x" + n.path("quantity").asText() + (n.path("equipped").asBoolean() ? " (equipped)" : ""));
        addRows(content, "Spell slots", sheet.path("slots"), n -> n.path("label").asText() + ": "
            + n.path("current").asText() + " / " + n.path("max").asText());
        addRows(content, "Effects", sheet.path("effects"), PlayerSheetScene::detail);
        if (sheet.has("casting")) {
            JsonNode casting = sheet.path("casting");
            content.getChildren().addAll(sectionLabel("Spellcasting"),
                body(casting.path("ability").asText() + "  |  Save DC " + casting.path("saveDc").asText()
                    + "  |  Attack " + casting.path("attack").asText()));
        }
        addText(content, "Proficiencies and languages", sheet.path("proficiencies").asText());
        addText(content, "Additional features", sheet.path("features").asText());
        addText(content, "Notes", sheet.path("notes").asText());
        addText(content, "Backstory", pc.getBackstory());
    }

    private void addText(VBox content, String heading, String text) {
        if (text == null || text.isBlank()) return;
        Label label = body(text);
        label.setWrapText(true);
        com.dnd.ui.i18n.UiTranslator.skip(label);
        content.getChildren().addAll(sectionLabel(heading), label);
    }

    private static String detail(JsonNode node) {
        String description = node.path("description").asText();
        String uses = node.path("uses").asText();
        return node.path("name").asText() + (uses.isBlank() ? "" : " (" + uses + ")")
            + (description.isBlank() ? "" : " — " + description);
    }

    private void addRows(VBox content, String heading, JsonNode rows,
                         java.util.function.Function<JsonNode, String> format) {
        if (!rows.isArray() || rows.isEmpty()) return;
        content.getChildren().add(sectionLabel(heading));
        for (JsonNode row : rows) {
            Label label = body(format.apply(row));
            label.setWrapText(true);
            com.dnd.ui.i18n.UiTranslator.skip(label);
            content.getChildren().add(label);
        }
    }
}
