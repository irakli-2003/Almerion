package com.dnd.ui.scenes;

import com.dnd.ui.UiSession;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;

public abstract class BaseScene {
    protected final UiSession uiSession;
    private final long roleGeneration;
    private static final String CSS_PATH = "/com/dnd/ui/styles/dnd-theme.css";

    protected BaseScene(UiSession uiSession) {
        this.uiSession = uiSession;
        roleGeneration = uiSession == null ? 0 : uiSession.roleGeneration();
    }

    public abstract Scene build();

    protected Scene wrapInScene(javafx.scene.Parent root) {
        return themedScene(root, 900, 650);
    }

    /** Builds a {@link Scene} of the given size with the app's stylesheet applied, for windows/dialogs that shouldn't use the default 900x650 size. */
    protected Scene themedScene(Parent root, double width, double height) {
        Scene scene = new Scene(root, width, height);
        com.dnd.ui.ReportUi.bind(scene, this);
        scene.getStylesheets().add(getClass().getResource(CSS_PATH).toExternalForm());
        scene.windowProperty().addListener((o, previous, window) -> {
            if (window == null) return;
            window.showingProperty().addListener((property, was, showing) -> {
                if (showing && !isCurrentRole()) window.hide();
            });
        });
        return scene;
    }

    protected boolean isCurrentRole() {
        return uiSession == null || roleGeneration == uiSession.roleGeneration();
    }

    /**
     * Applies the app's dark-blue stylesheet to a {@link Dialog}'s (Alert, TextInputDialog,
     * ChoiceDialog, ...) own {@code DialogPane}. Dialogs open in their own {@code Scene} that
     * does NOT inherit stylesheets from the scene that spawned them, so without this they
     * render with JavaFX's default white/light-gray look.
     */
    /**
     * Asks for the password a player types to open {@code pc} (in player mode or in the browser
     * during a local-network session) and saves it; empty removes it.
     *
     * @return true when the password was changed
     */
    protected boolean askPlayerPassword(com.dnd.model.character.PlayerCharacter pc, com.dnd.data.CampaignRepositories repos) {
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle("Player password");
        dialog.setHeaderText("Password a player types to open " + pc.getName() + " in player mode or in the browser."
            + " Leave empty to remove it.");
        PasswordField field = new PasswordField();
        dialog.getDialogPane().setContent(field);
        dialog.getDialogPane().getButtonTypes().addAll(javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);
        dialog.setResultConverter(b -> b == javafx.scene.control.ButtonType.OK ? field.getText() : null);
        styleDialog(dialog);
        javafx.application.Platform.runLater(field::requestFocus);
        var answer = dialog.showAndWait();
        if (answer.isEmpty()) return false;
        String text = answer.get();
        pc.setPassword(text == null || text.isBlank() ? null : text);
        repos.players().save(pc);
        return true;
    }

    protected void styleDialog(Dialog<?> dialog) {
        com.dnd.ui.WindowOrder.adopt(dialog);
        dialog.getDialogPane().getStylesheets().add(getClass().getResource(CSS_PATH).toExternalForm());
        // Translated captions are often longer than the English ones; never cut them off with "...".
        Runnable fitButtons = () -> {
            for (javafx.scene.control.ButtonType type : dialog.getDialogPane().getButtonTypes()) {
                javafx.scene.Node node = dialog.getDialogPane().lookupButton(type);
                if (node instanceof Button b) {
                    b.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
                    javafx.scene.control.ButtonBar.setButtonUniformSize(b, false);
                }
            }
        };
        fitButtons.run();
        dialog.addEventHandler(javafx.scene.control.DialogEvent.DIALOG_SHOWING, e -> fitButtons.run());
    }

    protected Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("title-label");
        return l;
    }

    protected Label subtitle(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("subtitle-label");
        return l;
    }

    protected Label body(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("body-label");
        l.setMaxWidth(600);
        return l;
    }

    protected Label sectionLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("section-label");
        return l;
    }

    protected VBox toolGroup(String title, javafx.scene.Node... controls) {
        FlowPane buttons = new FlowPane(8, 8, controls);
        VBox group = new VBox(8, sectionLabel(title), buttons);
        group.setPrefWidth(320);
        group.getStyleClass().addAll("dm-subgroup", "tool-group");
        buttons.prefWrapLengthProperty().bind(group.widthProperty().subtract(24));
        return group;
    }

    public boolean prepareHistoryChange() { return true; }

    public boolean prepareCampaignClose() { return true; }

    /** Called before the main window navigates away from this screen; false keeps the user here. */
    public boolean prepareLeave() { return true; }

    protected Button btn(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("dnd-button");
        b.setOnAction(e -> action.run());
        return b;
    }

    /** Marks a control the first-login tutorial points at ({@link com.dnd.ui.Tutorial}). */
    protected static <T extends javafx.scene.Node> T tour(String id, T node) {
        node.setId(id);
        return node;
    }

    protected Button dangerBtn(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("danger-button");
        b.setOnAction(e -> action.run());
        return b;
    }

    protected boolean saveMapCopy(com.dnd.data.MapRepository maps, com.dnd.model.world.map.GameMap map) {
        var dialog = new javafx.scene.control.TextInputDialog(map.getName() + " (recovery copy)");
        dialog.setTitle("Save map copy");
        dialog.setHeaderText("Save these unsaved edits as a separate GM map. The original is not changed.");
        styleDialog(dialog);
        var name = dialog.showAndWait();
        if (name.isEmpty()) return false;
        try {
            maps.saveCopy(map, name.get());
            var notice = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION,
                "Saved a separate map copy. Review it before using it.", javafx.scene.control.ButtonType.OK);
            styleDialog(notice);
            notice.showAndWait();
            return true;
        } catch (RuntimeException e) {
            showError("Could not save map copy", e);
            return false;
        }
    }

    protected boolean saveMapCopy(com.dnd.data.LiveMapDrafts.Draft draft) {
        var dialog = new javafx.scene.control.TextInputDialog(draft.map().getName() + " (recovery copy)");
        dialog.setTitle("Save map copy");
        dialog.setHeaderText("Save these unsaved edits as a separate GM map. The original is not changed.");
        styleDialog(dialog);
        var name = dialog.showAndWait();
        if (name.isEmpty()) return false;
        try {
            draft.saveCopy(name.get());
            showInfo("Map copy saved", "Saved a separate map copy. Review it before using it.");
            return true;
        } catch (RuntimeException error) {
            showError("Could not save map copy", error);
            return false;
        }
    }

    protected static boolean isMapRecoveryEvent(javafx.event.Event event) {
        Object target = event.getTarget();
        if (!(target instanceof javafx.scene.Node node)) return false;
        for (javafx.scene.Node current = node; current != null; current = current.getParent()) {
            if ("shared-map-recovery".equals(current.getId()) || "shared-map-export".equals(current.getId()))
                return true;
        }
        return false;
    }

    protected TextField textField(String prompt) {
        TextField tf = new TextField();
        tf.setPromptText(prompt);
        tf.getStyleClass().add("dnd-text-field");
        tf.setMaxWidth(400);
        return tf;
    }

    protected PasswordField passwordField(String prompt) {
        PasswordField pf = new PasswordField();
        pf.setPromptText(prompt);
        pf.getStyleClass().add("dnd-text-field");
        pf.setMaxWidth(400);
        return pf;
    }

    /**
     * Builds a {@link CheckBox} with an explicit, single-fire toggle handler.
     *
     * <p>Some environments (e.g. remote-desktop input) can deliver a click event to the
     * default {@code CheckBox} skin twice, which toggles the selection twice and makes the
     * control appear permanently "stuck" from the user's point of view. Handling the toggle
     * manually and consuming the mouse event guarantees exactly one state flip per click.</p>
     */
    protected CheckBox checkBox(String label) {
        CheckBox cb = new CheckBox(label);
        cb.getStyleClass().add("dnd-check-box");
        // Event FILTERS run in the capturing phase, before the control's own skin/behavior
        // handles the event in the bubbling phase. Consuming here fully replaces the
        // built-in toggle-on-click behavior with our own single, deterministic toggle,
        // instead of layering a second toggle on top of it (which is what caused the
        // reported "checkbox can't be unchecked" bug: two toggles per click net to no change).
        cb.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            cb.requestFocus();
            cb.setSelected(!cb.isSelected());
            e.consume();
        });
        return cb;
    }

    protected Region spacer() {
        Region r = new Region();
        VBox.setVgrow(r, Priority.ALWAYS);
        return r;
    }

    protected Region hSpacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    protected VBox centeredVBox(int spacing) {
        VBox box = new VBox(spacing);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(40));
        return box;
    }

    protected HBox backBar(com.dnd.ui.SceneType backTo) {
        Button back = new Button("← Back");
        back.getStyleClass().add("dnd-button");
        back.setOnAction(e -> uiSession.getRouter().goTo(backTo));
        HBox bar = new HBox(back);
        bar.setPadding(new Insets(12, 20, 0, 20));
        return bar;
    }

    /**
     * Shows a one-time verification/reset code on screen, explaining exactly why it
     * couldn't be emailed. Without the concrete reason the two common setup failures
     * (a Gmail account missing an App Password, and a network blocking outbound SMTP)
     * are indistinguishable to the user.
     */
    protected void showCodeFallbackDialog(String codeLabel, String code, String emailError) {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING);
        alert.setTitle("Email could not be sent");
        alert.setHeaderText("Your " + codeLabel + " is: " + code);
        alert.setContentText("The code above is valid - use it to continue.\n\nIt wasn't emailed because:\n"
            + (emailError == null || emailError.isBlank() ? "SMTP is not configured yet." : emailError));
        alert.getDialogPane().setPrefWidth(560);
        styleDialog(alert);
        alert.showAndWait();
    }

    /** Runs slow (network) work off the UI thread and hands the result back on it. */
    protected <T> void background(java.util.function.Supplier<T> work, java.util.function.Consumer<T> done,
                                  java.util.function.Consumer<Throwable> failed) {
        if (uiSession != null) uiSession.beginBackgroundAction();
        Thread thread = new Thread(() -> {
            try {
                T result = work.get();
                javafx.application.Platform.runLater(() -> {
                    if (uiSession != null) uiSession.endBackgroundAction();
                    if (isCurrentRole()) done.accept(result);
                });
            } catch (Throwable t) {
                javafx.application.Platform.runLater(() -> {
                    if (uiSession != null) uiSession.endBackgroundAction();
                    if (isCurrentRole()) failed.accept(t);
                    else java.util.logging.Logger.getLogger(BaseScene.class.getName())
                        .log(java.util.logging.Level.WARNING, "Background action failed after changing roles", t);
                });
            }
        }, "dnd-background");
        thread.setDaemon(true);
        thread.start();
    }

    protected void showError(String header, Throwable error) {
        if (!isCurrentRole()) {
            java.util.logging.Logger.getLogger(BaseScene.class.getName())
                .log(java.util.logging.Level.WARNING, "Action failed after changing roles", error);
            return;
        }
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR);
        alert.setHeaderText(header);
        alert.setContentText(friendlyError(error));
        styleDialog(alert);
        alert.showAndWait();
    }

    protected void showMapConflict(com.dnd.data.LiveMapDrafts.Draft draft, Throwable error) {
        var export = new javafx.scene.control.ButtonType("Export draft...", javafx.scene.control.ButtonBar.ButtonData.OTHER);
        var alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.ERROR,
            friendlyError(error) + "\n\nExport a separate recovery copy before resolving the conflict.",
            export, javafx.scene.control.ButtonType.OK);
        alert.setHeaderText("Shared map conflict");
        styleDialog(alert);
        if (alert.showAndWait().orElse(javafx.scene.control.ButtonType.OK) != export) return;
        exportMapDraft(draft);
    }

    protected void exportMapDraft(com.dnd.data.LiveMapDrafts.Draft draft) {
        var chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Export map draft");
        chooser.setInitialFileName("map-draft.json");
        var file = chooser.showSaveDialog(uiSession.primaryStage());
        if (file == null) return;
        try {
            draft.export(file.toPath());
            showInfo("Map draft exported", "The recovery copy contains the complete GM map. Keep it private.");
        } catch (java.io.IOException failure) {
            showError("Could not export map draft", failure);
        }
    }

    protected void showInfo(String header, String text) {
        if (!isCurrentRole()) return;
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
        alert.setHeaderText(header);
        alert.setContentText(text);
        alert.getDialogPane().setPrefWidth(520);
        styleDialog(alert);
        alert.showAndWait();
    }

    protected static String friendlyError(Throwable error) {
        while ((error instanceof java.util.concurrent.CompletionException
                || error instanceof java.util.concurrent.ExecutionException
                || error instanceof java.io.UncheckedIOException) && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof com.dnd.cloud.CloudStore.CloudException ce && ce.isOffline()) {
            return "Can't reach the online campaign directory. Check your internet connection and try again.";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
