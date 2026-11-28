package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.data.MapRepository;
import com.dnd.model.character.CharacterClass;
import com.dnd.model.character.CharacterRace;
import com.dnd.ui.*;
import com.dnd.ui.components.EntityForm;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import com.dnd.ui.components.ImageFolders;

import java.io.File;
import java.util.*;

public class EntityDetailScene extends BaseScene {

    public EntityDetailScene(UiSession uiSession) { super(uiSession); }

    @Override
    public Scene build() {
        EntityCategory cat = uiSession.getActiveEntityCategory();
        String entityId = uiSession.getActiveEntityId();
        boolean isNew = (entityId == null);

        VBox root = new VBox(0);
        root.getStyleClass().add("root");
        // Players are opened straight from the DM Menu's own card row (never via the generic
        // Entity List), so Back must return there too - otherwise it lands on the redundant
        // bare player list, which is otherwise unreachable and thus indistinguishable from a bug.
        SceneType backTarget = cat == EntityCategory.PLAYER ? SceneType.DM_MENU : SceneType.ENTITY_LIST;
        boolean[] mapSaveFailed = {false};
        HBox back = backBar(backTarget);
        ((Button) back.getChildren().getFirst()).setOnAction(e -> {
            if (mapSaveFailed[0]) {
                Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "These map edits have not been saved. Save a copy first, or discard them and leave.",
                    ButtonType.CANCEL, ButtonType.OK);
                confirm.setHeaderText("Discard unsaved map edits?");
                styleDialog(confirm);
                if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
            }
            uiSession.getRouter().goTo(backTarget);
        });
        root.getChildren().add(back);

        ScrollPane scroll = new ScrollPane();
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: #1a1a2e;");

        VBox content = new VBox(16);
        content.setPadding(new Insets(20, 60, 40, 60));

        String catLabel = cat != null ? cat.name() : "";
        content.getChildren().add(title(isNew ? "New " + catLabel : "Edit " + catLabel));

        CampaignRepositories repos = new CampaignRepositories(uiSession.campaignRoot());
        MapRepository.LoadedMap mapLoad = !isNew && cat == EntityCategory.MAP
            ? repos.maps().loadForEditing(entityId) : null;
        Object entity = isNew ? null : cat == EntityCategory.MAP
            ? (mapLoad == null ? null : mapLoad.map()) : getEntity(repos, cat, entityId);

        ImageView imageView = new ImageView();
        // Portraits are the point of a character page; never let them shrink to a thumbnail.
        boolean portrait = cat == EntityCategory.PLAYER || cat == EntityCategory.NPC
            || cat == EntityCategory.MONSTER || cat == EntityCategory.BEAST;
        double imageSize = portrait ? 260 : 180;
        imageView.setFitWidth(imageSize);
        imageView.setFitHeight(imageSize);
        imageView.setPreserveRatio(true);
        imageView.setSmooth(true);
        String currentImgPath = entity != null ? getImagePath(entity) : null;
        if (currentImgPath != null && uiSession.campaignRoot() != null) {
            Image img = ImageStore.load(uiSession.campaignRoot(), currentImgPath);
            if (img != null) imageView.setImage(img);
        }

        final String[] newImagePath = {currentImgPath};
        Button uploadImageBtn = btn("Upload Image", () -> {
            FileChooser fc = ImageFolders.imageChooser("Select Image");
            File chosen = fc.showOpenDialog(null);
            if (chosen != null && uiSession.campaignRoot() != null) {
                try {
                    String id = isNew ? "new_" + System.currentTimeMillis() : entityId;
                    String relative = ImageStore.copyImage(uiSession.campaignRoot(),
                        (cat != null ? cat.name().toLowerCase() : "misc") + "s", id, chosen);
                    newImagePath[0] = relative;
                    imageView.setImage(ImageStore.load(uiSession.campaignRoot(), relative));
                } catch (Exception ex) {
                    Alert alert = new Alert(Alert.AlertType.ERROR, "Failed to upload: " + ex.getMessage());
                    styleDialog(alert);
                    alert.showAndWait();
                }
            }
        });

        StackPane imageFrame = new StackPane(imageView);
        imageFrame.setMinSize(imageSize + 8, imageSize + 8);
        imageFrame.setPrefSize(imageSize + 8, imageSize + 8);
        imageFrame.setMaxSize(imageSize + 8, imageSize + 8);
        imageFrame.setStyle("-fx-border-color: #c9a84c; -fx-border-width: 1px; -fx-background-color: #12121f;");
        HBox imageSection = new HBox(16, imageFrame, uploadImageBtn);
        imageSection.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        content.getChildren().add(imageSection);

        if (uiSession.isDm() && entity instanceof com.dnd.model.character.PlayerCharacter pc) {
            content.getChildren().add(btn("GM character note", () -> CharacterNotesUi.open(this, pc)));
            content.getChildren().add(ProgressionPanel.build(this, repos, pc,
                () -> uiSession.getRouter().goTo(SceneType.ENTITY_DETAIL)));
            content.getChildren().add(sheetSummary(repos, pc));
        }

        Map<String, List<EntityForm.Ref>> catalogs = catalogsFor(repos);
        final EntityForm[] form = new EntityForm[1];
        final com.dnd.ui.components.ItemKinds.Kind[] itemKind = {null};
        VBox formHolder = new VBox();
        if (cat == EntityCategory.ITEM) {
            // Each item kind has its own fields (a blueprint's materials, a fuel's value...), so
            // the form is built from the concrete class, and new items pick their kind first.
            itemKind[0] = com.dnd.ui.components.ItemKinds.of((com.dnd.model.item.Item) entity);
            Label kindNote = body(itemKind[0].note());
            kindNote.setWrapText(true);
            kindNote.setStyle(EntityForm.HINT_STYLE);
            Runnable rebuild = () -> {
                Class<?> type = entity != null ? entity.getClass() : itemKind[0].javaClass();
                form[0] = EntityForm.of(type, entity, skippedProperties(cat), catalogs);
                formHolder.getChildren().setAll(form[0].getNode());
                kindNote.setText(itemKind[0].note());
            };
            if (isNew) {
                ComboBox<com.dnd.ui.components.ItemKinds.Kind> kinds = new ComboBox<>(
                    javafx.collections.FXCollections.observableArrayList(com.dnd.ui.components.ItemKinds.ALL));
                kinds.setValue(itemKind[0]);
                kinds.valueProperty().addListener((obs, o, n) -> {
                    if (n == null) return;
                    itemKind[0] = n;
                    rebuild.run();
                });
                HBox kindRow = new HBox(10, body("Item kind:"), kinds);
                kindRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
                content.getChildren().add(kindRow);
            } else {
                content.getChildren().add(body("Item kind: " + itemKind[0].label()));
            }
            content.getChildren().add(kindNote);
            rebuild.run();
        } else {
            form[0] = EntityForm.of(getEntityClass(cat), entity, skippedProperties(cat), catalogs);
            formHolder.getChildren().setAll(form[0].getNode());
        }
        content.getChildren().add(formHolder);

        Label errorLabel = body("");
        errorLabel.setStyle("-fx-text-fill: #e07070;");
        errorLabel.setWrapText(true);

        Button saveBtn = null;
        if (uiSession.isDm()) {
            saveBtn = btn("Save", () -> {
                try {
                    Object target = isNew
                        ? (itemKind[0] != null ? itemKind[0].create() : createNewEntity(cat)) : entity;
                    form[0].writeTo(target);
                    setImagePath(target, newImagePath[0]);
                    // Width/height are edited here as plain fields, but only GameMap's own
                    // constructor builds a matching grid - keep grid dimensions in sync so the
                    // map can actually be opened afterwards in the Map Editor/View.
                    if (target instanceof com.dnd.model.world.map.GameMap gm) {
                        gm.ensureGridSize();
                    }
                    if (cat == EntityCategory.MAP && !isNew) {
                        if (mapLoad == null) throw new MapRepository.MapConflictException();
                        repos.maps().saveIfUnchanged((com.dnd.model.world.map.GameMap) target, mapLoad.revision(), false);
                    } else {
                        saveEntity(repos, cat, target);
                    }
                    uiSession.getRouter().goTo(backTarget);
                } catch (Exception ex) {
                    if (cat == EntityCategory.MAP && !isNew) mapSaveFailed[0] = true;
                    errorLabel.setText("Save failed: " + ex.getMessage());
                }
            });
        }

        scroll.setContent(content);
        root.getChildren().add(scroll);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        if (saveBtn != null) {
            // Kept outside the scroll pane so Save stays at the bottom of the window on long forms.
            HBox saveBar = new HBox(16, saveBtn, errorLabel);
            if (cat == EntityCategory.MAP && !isNew && entity instanceof com.dnd.model.world.map.GameMap gm) {
                saveBar.getChildren().add(btn("Save Copy...", () -> {
                    try {
                        form[0].writeTo(gm);
                        setImagePath(gm, newImagePath[0]);
                        gm.ensureGridSize();
                        saveMapCopy(repos.maps(), gm);
                    } catch (Exception ex) {
                        mapSaveFailed[0] = true;
                        errorLabel.setText("Save copy failed: " + ex.getMessage());
                    }
                }));
            }
            if (cat == EntityCategory.PLAYER && !isNew && entity != null) {
                Button deleteBtn = btn("Delete Character", () -> {
                    String name = invokeString(entity, "getName");
                    Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                        "Delete character '" + (name != null && !name.isBlank() ? name : entityId)
                            + "'? This cannot be undone.", ButtonType.OK, ButtonType.CANCEL);
                    styleDialog(confirm);
                    confirm.showAndWait().ifPresent(bt -> {
                        if (bt != ButtonType.OK) return;
                        try {
                            repos.players().delete(entityId);
                            uiSession.getRouter().goTo(backTarget);
                        } catch (Exception ex) {
                            errorLabel.setText("Delete failed: " + ex.getMessage());
                        }
                    });
                });
                deleteBtn.setStyle("-fx-text-fill: #e07070;");
                saveBar.getChildren().add(deleteBtn);
            }
            saveBar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            saveBar.setPadding(new Insets(10, 60, 10, 60));
            saveBar.setStyle("-fx-background-color: #14142a; -fx-border-color: #4a3c1c; -fx-border-width: 1 0 0 0;");
            HBox.setHgrow(errorLabel, Priority.ALWAYS);
            root.getChildren().add(saveBar);
        }
        return wrapInScene(root);
    }

    @Override public boolean prepareHistoryChange() {
        return confirmDiscard("Undo or redo reloads this character or entity editor. Discard any unsaved edits and continue?"
            + " Choose Cancel to return and save them first.");
    }

    @Override public boolean prepareCampaignClose() {
        return confirmDiscard("GitHub sync includes saved files only. Discard any unsaved edits and close the campaign?"
            + " Choose Cancel to return and save them first.");
    }

    private boolean confirmDiscard(String message) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
        styleDialog(confirm);
        return confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private Object getEntity(CampaignRepositories repos, EntityCategory cat, String id) {
        if (cat == null) return null;
        return switch (cat) {
            case PLAYER             -> repos.players().getById(id);
            case NPC                -> repos.npcs().getById(id);
            case MONSTER            -> repos.monsters().getById(id);
            case BEAST              -> repos.beasts().getById(id);
            case ITEM               -> repos.items().getById(id);
            case SPELL              -> repos.spells().getById(id);
            case PLACE              -> repos.places().getById(id);
            case MAP                -> repos.maps().getById(id);
            case CLASS              -> repos.classes().getById(id);
            case RACE               -> repos.races().getById(id);
            case DAMAGE_TYPE        -> repos.damageTypes().getById(id);
            case EFFECT             -> repos.effects().getById(id);
            case LANGUAGE           -> repos.languages().getById(id);
            case ALCHEMY_INGREDIENT -> repos.alchemyIngredients().getById(id);
            case BOOK               -> repos.books().getById(id);
            case DICE               -> repos.dice().getById(id);
        };
    }

    @SuppressWarnings("unchecked")
    private void saveEntity(CampaignRepositories repos, EntityCategory cat, Object entity) {
        if (cat == null) throw new IllegalArgumentException("No category");
        switch (cat) {
            case PLAYER             -> repos.players().save((com.dnd.model.character.PlayerCharacter) entity);
            case NPC                -> repos.npcs().save((com.dnd.model.creature.Npc) entity);
            case MONSTER            -> repos.monsters().save((com.dnd.model.creature.Monster) entity);
            case BEAST              -> repos.beasts().save((com.dnd.model.creature.Beast) entity);
            case ITEM               -> repos.items().save((com.dnd.model.item.Item) entity);
            case SPELL              -> repos.spells().save((com.dnd.model.magic.Spell) entity);
            case PLACE              -> repos.places().save((com.dnd.model.world.Place) entity);
            case MAP                -> repos.maps().add((com.dnd.model.world.map.GameMap) entity);
            case CLASS              -> repos.classes().save((CharacterClass) entity);
            case RACE               -> repos.races().save((CharacterRace) entity);
            case DAMAGE_TYPE        -> repos.damageTypes().save((com.dnd.model.combat.DamageType) entity);
            case EFFECT             -> repos.effects().save((com.dnd.model.combat.Effect) entity);
            case LANGUAGE           -> repos.languages().save((com.dnd.model.world.Language) entity);
            case ALCHEMY_INGREDIENT -> repos.alchemyIngredients().save((com.dnd.model.alchemy.AlchemyIngredient) entity);
            case BOOK               -> repos.books().save((com.dnd.model.item.books.Book) entity);
            case DICE               -> repos.dice().save((com.dnd.model.world.Dice) entity);
        }
    }

    private Object createNewEntity(EntityCategory cat) throws Exception {
        if (cat == null) throw new IllegalArgumentException("No category");
        if (cat == EntityCategory.ITEM) {
            return com.dnd.model.item.books.Book.class.getDeclaredConstructor().newInstance();
        }
        Class<?> cls = switch (cat) {
            case PLAYER             -> com.dnd.model.character.PlayerCharacter.class;
            case NPC                -> com.dnd.model.creature.Npc.class;
            case MONSTER            -> com.dnd.model.creature.Monster.class;
            case BEAST              -> com.dnd.model.creature.Beast.class;
            case SPELL              -> com.dnd.model.magic.Spell.class;
            case PLACE              -> com.dnd.model.world.Place.class;
            case MAP                -> com.dnd.model.world.map.GameMap.class;
            case CLASS              -> CharacterClass.class;
            case RACE               -> CharacterRace.class;
            case DAMAGE_TYPE        -> com.dnd.model.combat.DamageType.class;
            case EFFECT             -> com.dnd.model.combat.Effect.class;
            case LANGUAGE           -> com.dnd.model.world.Language.class;
            case ALCHEMY_INGREDIENT -> com.dnd.model.alchemy.AlchemyIngredient.class;
            case BOOK               -> com.dnd.model.item.books.Book.class;
            case DICE               -> com.dnd.model.world.Dice.class;
            default                 -> throw new IllegalArgumentException("Cannot create: " + cat);
        };
        return cls.getDeclaredConstructor().newInstance();
    }

    /**
     * Properties the generic form must not try to edit.
     *
     * <p>A map's grid, layers, drawings and groups are the Map Editor's job - rendering them as
     * a reflective form would produce thousands of controls. Password material is never shown,
     * and the portrait has its own uploader above the form.</p>
     */
    static Set<String> skippedProperties(EntityCategory cat) {
        Set<String> skipped = new LinkedHashSet<>(Set.of("imagePath", "passwordHash", "passwordSalt"));
        if (cat == EntityCategory.PLAYER) {
            skipped.addAll(Set.of("featureUses", "cooldowns"));
        }
        if (cat == EntityCategory.MAP) {
            skipped.addAll(Set.of("grid", "layers", "drawings", "groups", "mapLinks", "partyPosition", "initiativePosition"));
        }
        return skipped;
    }

    /**
     * Id options per property name, so reference fields render as name drop-downs (or tick lists
     * for id collections) instead of asking the DM to type a raw id.
     */
    static Map<String, List<EntityForm.Ref>> catalogsFor(CampaignRepositories repos) {
        Map<String, List<EntityForm.Ref>> catalogs = new LinkedHashMap<>();
        catalogs.put("_statSchema", List.of(new EntityForm.Ref("schema", "schema", repos.statSchema())));
        catalogs.put("_repositories", List.of(new EntityForm.Ref("repositories", "repositories", repos)));
        catalogs.put("classId", refs(repos.classes().list()));
        catalogs.put("raceId", refs(repos.races().list()));
        catalogs.put("mapId", refs(repos.maps().list()));
        catalogs.put("itemId", refs(repos.items().list()));
        catalogs.put("spellId", refs(repos.spells().list()));
        catalogs.put("typeId", refs(repos.damageTypes().list()));
        catalogs.put("diceId", refs(repos.dice().list()));
        catalogs.put("languages", refs(repos.languages().list()));
        catalogs.put("effects", refs(repos.effects().list()));
        catalogs.put("triggeredEffects", refs(repos.effects().list()));
        catalogs.put("productId", refs(repos.items().list()));
        catalogs.put("toolIds", refs(repos.items().list().stream()
            .filter(i -> i instanceof com.dnd.model.item.crafting.Tool).toList()));
        catalogs.put("knownBlueprints", refs(repos.items().list().stream()
            .filter(i -> i instanceof com.dnd.model.item.crafting.Blueprint).toList()));
        catalogs.put("defaultSpells", refs(repos.spells().list()));
        catalogs.put("defaultItems", refs(repos.items().list()));
        catalogs.put("effectId", refs(repos.effects().list()));
        // A spell's required items: anything that is used up for consumables, kit for tools.
        catalogs.put("requiredConsumables", refs(repos.items().list().stream()
            .filter(i -> !(i instanceof com.dnd.model.item.crafting.Tool
                || i instanceof com.dnd.model.item.crafting.Blueprint
                || i instanceof com.dnd.model.item.crafting.Device)).toList()));
        catalogs.put("requiredTools", refs(repos.items().list().stream()
            .filter(i -> !(i instanceof com.dnd.model.item.crafting.Material
                || i instanceof com.dnd.model.item.crafting.Fuel
                || i instanceof com.dnd.model.item.alchemy.AlchemyItem
                || i instanceof com.dnd.model.item.crafting.Blueprint)).toList()));
        List<EntityForm.Ref> abilities = new ArrayList<>();
        for (var def : repos.statSchema().getAbilities()) {
            abilities.add(new EntityForm.Ref(def.id(), def.name()));
        }
        catalogs.put("savingThrowProficiencies", abilities);
        catalogs.put("primaryAbilities", abilities);
        catalogs.put("spellcastingAbility", abilities);
        List<EntityForm.Ref> savingThrows = new ArrayList<>();
        savingThrows.add(new EntityForm.Ref("none", "None"));
        savingThrows.addAll(abilities);
        catalogs.put("savingThrow", savingThrows);
        return catalogs;
    }

    /**
     * The sheet numbers the app works out (or the GM's overrides), so blank "auto" fields in
     * the Sheet section below can be read at a glance, plus the player-access password.
     */
    private javafx.scene.Node sheetSummary(CampaignRepositories repos, com.dnd.model.character.PlayerCharacter pc) {
        CharacterClass cls = pc.getClassId() == null ? null : repos.classes().getById(pc.getClassId());
        CharacterRace race = pc.getRaceId() == null ? null : repos.races().getById(pc.getRaceId());
        Label values = body("");
        values.setWrapText(true);
        try {
            com.dnd.model.rules.FeatureRules.Kit kit = com.dnd.model.rules.FeatureRules.kit(pc, cls, race);
            java.util.function.Function<String, com.dnd.model.item.Item> items = repos.items()::getById;
            var ac = com.dnd.model.rules.SheetValues.armorClass(pc, kit, items);
            List<String> parts = new ArrayList<>();
            parts.add("AC " + ac.total() + " (" + ac.breakdown() + ")");
            parts.add("Initiative " + com.dnd.model.rules.SheetValues.signed(com.dnd.model.rules.SheetValues.initiative(pc)));
            parts.add("Speed " + com.dnd.model.rules.SheetValues.speed(pc, race, kit, items) + " ft");
            parts.add("Proficiency " + com.dnd.model.rules.SheetValues.signed(com.dnd.model.rules.SheetValues.proficiencyBonus(pc)));
            parts.add("Passive perception " + com.dnd.model.rules.SheetValues.passivePerception(pc));
            parts.add("Hit dice " + com.dnd.model.rules.SheetValues.hitDice(pc, cls));
            List<String> saves = new ArrayList<>();
            for (var a : repos.statSchema().getAbilities()) {
                saves.add(a.abbreviation() + " "
                    + com.dnd.model.rules.SheetValues.signed(com.dnd.model.rules.SheetValues.savingThrow(pc, cls, a.id())));
            }
            parts.add("Saves " + String.join(" ", saves));
            String casting = com.dnd.model.rules.SheetValues.spellcastingAbility(pc, cls);
            if (casting != null) {
                parts.add("Spell save DC " + com.dnd.model.rules.SheetValues.spellSaveDc(pc, cls)
                    + ", spell attack " + com.dnd.model.rules.SheetValues.signed(com.dnd.model.rules.SheetValues.spellAttackBonus(pc, cls))
                    + " (" + casting.toUpperCase(java.util.Locale.ROOT) + ")");
            }
            values.setText(String.join("  ·  ", parts));
        } catch (RuntimeException e) {
            values.setText("Could not work out the sheet values: " + e.getMessage());
        }
        com.dnd.ui.i18n.UiTranslator.skip(values);
        Label title = new Label("Calculated values");
        title.getStyleClass().add("section-label");
        Label hint = body("As printed on the character sheet, as of the last save. Blank fields in the Sheet section use these.");
        hint.setWrapText(true);
        hint.setStyle(EntityForm.HINT_STYLE);

        Label passwordState = body("");
        Runnable showPassword = () -> passwordState.setText(pc.hasPassword()
            ? "Player password: set" : "Player password: none (anyone can open this character as a player)");
        showPassword.run();
        Button setPassword = btn("Set player password", () -> {
            if (askPlayerPassword(pc, repos)) showPassword.run();
        });
        HBox passwordRow = new HBox(12, passwordState, setPassword);
        passwordRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox box = new VBox(6, title, values, hint, passwordRow);
        box.setPadding(new Insets(10));
        box.setMaxWidth(920);
        box.setStyle("-fx-border-color: #4a3c1c; -fx-border-width: 1px; -fx-background-color: #14142a;");
        return box;
    }

    private static List<EntityForm.Ref> refs(List<?> entities) {
        List<EntityForm.Ref> refs = new ArrayList<>();
        for (Object entity : entities) {
            String id = invokeString(entity, "getId");
            if (id != null) {
                refs.add(new EntityForm.Ref(id, invokeString(entity, "getName"), entity));
            }
        }
        return refs;
    }

    private static String invokeString(Object entity, String method) {
        try {
            Object value = entity.getClass().getMethod(method).invoke(entity);
            return value != null ? value.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Class<?> getEntityClass(EntityCategory cat) {
        if (cat == null) return null;
        return switch (cat) {
            case PLAYER             -> com.dnd.model.character.PlayerCharacter.class;
            case NPC                -> com.dnd.model.creature.Npc.class;
            case MONSTER            -> com.dnd.model.creature.Monster.class;
            case BEAST              -> com.dnd.model.creature.Beast.class;
            case ITEM               -> com.dnd.model.item.Item.class;
            case SPELL              -> com.dnd.model.magic.Spell.class;
            case PLACE              -> com.dnd.model.world.Place.class;
            case MAP                -> com.dnd.model.world.map.GameMap.class;
            case CLASS              -> CharacterClass.class;
            case RACE               -> CharacterRace.class;
            case DAMAGE_TYPE        -> com.dnd.model.combat.DamageType.class;
            case EFFECT             -> com.dnd.model.combat.Effect.class;
            case LANGUAGE           -> com.dnd.model.world.Language.class;
            case ALCHEMY_INGREDIENT -> com.dnd.model.alchemy.AlchemyIngredient.class;
            case BOOK               -> com.dnd.model.item.books.Book.class;
            case DICE               -> com.dnd.model.world.Dice.class;
        };
    }

    private String getImagePath(Object entity) {
        try { return (String) entity.getClass().getMethod("getImagePath").invoke(entity); }
        catch (Exception e) { return null; }
    }

    private void setImagePath(Object entity, String path) {
        try { entity.getClass().getMethod("setImagePath", String.class).invoke(entity, path); }
        catch (Exception ignored) {}
    }

}
