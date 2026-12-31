package com.dnd.ui.scenes;

import com.dnd.ui.SceneType;
import com.dnd.ui.Tutorial;
import com.dnd.ui.scenes.GuideContent.Topic;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/** The GM's guide: topics on the left, explanations on the right. It stays open beside the app. */
final class GuideWindow {
    private static Stage open;

    private GuideWindow() {}

    static void open(BaseScene owner) {
        if (open != null && open.isShowing()) {
            open.setIconified(false);
            open.toFront();
            return;
        }
        Stage stage = new Stage();
        open = stage;
        stage.setTitle("Guide");
        stage.initOwner(com.dnd.ui.WindowOrder.current());

        FilteredList<Topic> shown = new FilteredList<>(FXCollections.observableArrayList(GuideContent.TOPICS));
        ListView<Topic> topics = new ListView<>(shown);
        topics.setId("guide-topics");
        topics.getStyleClass().add("dnd-list-view");
        topics.setPlaceholder(owner.body("Nothing found."));
        topics.setCellFactory(v -> new ListCell<>() {
            {
                setWrapText(true);
                setPrefWidth(0);
            }

            @Override
            protected void updateItem(Topic item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.title());
            }
        });
        TextField search = owner.textField("Search the guide...");
        search.setId("guide-search");
        search.textProperty().addListener((o, old, query) -> {
            shown.setPredicate(topic -> query.isBlank() || topic.matches(query));
            if (topics.getSelectionModel().getSelectedItem() == null) topics.getSelectionModel().selectFirst();
        });

        Button retake = owner.btn("Take the tutorial again", () -> {
            stage.close();
            Tutorial.restart(owner.uiSession.getCurrentUser().getUsername());
            owner.uiSession.getRouter().showInMainWindow(SceneType.DM_MENU);
        });
        retake.setId("guide-retake");
        retake.setMaxWidth(Double.MAX_VALUE);
        retake.setDisable(!owner.uiSession.isLoggedIn());
        Label retakeNote = owner.body("It starts on the GM page. The other screens show their tips the next time you open them.");
        VBox left = new VBox(10, search, topics, retake, retakeNote);
        left.setPrefWidth(280);
        VBox.setVgrow(topics, Priority.ALWAYS);

        VBox page = new VBox(12);
        page.setPadding(new Insets(4, 20, 20, 20));
        ScrollPane scroll = new ScrollPane(page);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background: #1a1a2e; -fx-background-color: #1a1a2e;");
        topics.getSelectionModel().selectedItemProperty().addListener((o, old, topic) -> {
            if (topic == null) return;
            Label heading = owner.title(topic.title());
            heading.setWrapText(true);
            page.getChildren().setAll(heading);
            for (String paragraph : topic.paragraphs()) {
                Label text = owner.body(paragraph);
                text.setStyle("-fx-font-size: 14px;");
                text.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
                page.getChildren().add(text);
            }
            scroll.setVvalue(0);
        });
        topics.getSelectionModel().selectFirst();

        BorderPane root = new BorderPane(scroll);
        root.setLeft(left);
        root.setPadding(new Insets(16));
        root.getStyleClass().add("root");
        stage.setScene(owner.themedScene(root, 940, 660));
        stage.show();
        search.requestFocus();
    }
}