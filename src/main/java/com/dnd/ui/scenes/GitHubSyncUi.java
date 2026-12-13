package com.dnd.ui.scenes;

import com.dnd.cli.storage.CampaignStorage;
import com.dnd.github.DeviceFlow;
import com.dnd.github.GitHubApi;
import com.dnd.github.GitHubLink;
import com.dnd.sync.CampaignRepo;
import com.dnd.sync.CampaignSyncService;
import com.dnd.ui.WindowOrder;
import com.dnd.ui.i18n.UiTranslator;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.net.URI;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The GitHub parts of the GM's screens: linking an account, connecting a campaign to a private
 * repository, downloading a campaign on another computer, and the small sync status badge.
 * All network and Git work runs in the background ({@link BaseScene#background} or
 * {@link CampaignSyncService}).
 */
final class GitHubSyncUi {
    private static final Logger LOGGER = Logger.getLogger(GitHubSyncUi.class.getName());
    static final String REPO_PREFIX = "almerion-campaign-";
    private static final String TOKEN_PAGE =
        "https://github.com/settings/tokens/new?scopes=repo&description=Almerion";

    private GitHubSyncUi() {
    }

    // ---- account ------------------------------------------------------------------------------

    /** "GitHub: <login> [Unlink]" or "GitHub: not linked [Link GitHub Account...]". */
    static Node accountBar(BaseScene owner, Runnable changed) {
        Label caption = owner.body("GitHub:");
        Label login = UiTranslator.skip(owner.body("..."));
        HBox bar = new HBox(8, caption, login);
        bar.setAlignment(Pos.CENTER_LEFT);
        owner.background(() -> GitHubLink.shared().account(), account -> {
            if (account.isPresent()) {
                login.setText(account.get().login());
                bar.getChildren().add(owner.btn("Unlink", () -> confirmUnlink(owner, changed)));
            } else {
                bar.getChildren().remove(login);
                bar.getChildren().add(owner.body("not linked"));
                bar.getChildren().add(owner.btn("Link GitHub Account...", () -> linkAccount(owner, changed)));
            }
        }, error -> login.setText(BaseScene.friendlyError(error)));
        return bar;
    }

    private static void confirmUnlink(BaseScene owner, Runnable changed) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "Unlink your GitHub account from Almerion on this computer? Campaign files stay on this computer and on"
                + " GitHub, but they won't sync until you link an account again.",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setHeaderText("Unlink GitHub Account");
        owner.styleDialog(confirm);
        confirm.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> owner.background(
            unchecked(() -> { GitHubLink.shared().unlink(); return true; }),
            ok -> changed.run(), error -> owner.showError("Couldn't unlink the account", error)));
    }

    /** Runs {@code then} once an account is linked, asking the GM to link one first if needed. */
    static void requireAccount(BaseScene owner, Runnable then) {
        owner.background(() -> GitHubLink.shared().account(), account -> {
            if (account.isPresent()) {
                then.run();
                return;
            }
            Alert ask = new Alert(Alert.AlertType.CONFIRMATION,
                "Campaigns are synced through a private repository in your own GitHub account."
                    + " Link your GitHub account first.", ButtonType.OK, ButtonType.CANCEL);
            ask.setHeaderText("Link GitHub Account");
            owner.styleDialog(ask);
            ask.showAndWait().filter(b -> b == ButtonType.OK).ifPresent(b -> linkAccount(owner, then));
        }, error -> owner.showError("Couldn't read the linked GitHub account", error));
    }

    /** Device-flow sign-in when the app has an OAuth client ID, otherwise a pasted token. */
    static void linkAccount(BaseScene owner, Runnable linked) {
        GitHubLink link = GitHubLink.shared();
        if (!link.config().deviceFlowAvailable()) {
            pasteToken(owner, linked);
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean();
        Stage stage = window("Link GitHub Account");
        Label code = UiTranslator.skip(owner.title("..."));
        Label status = owner.body("Asking GitHub for a sign-in code...");
        Button open = owner.btn("Copy Code and Open GitHub", () -> { });
        open.setDisable(true);
        Button token = owner.btn("Use a Token Instead...", () -> {
            stage.close();
            pasteToken(owner, linked);
        });
        Button cancel = owner.dangerBtn("Cancel", stage::close);
        stage.setOnHidden(e -> cancelled.set(true));
        VBox box = new VBox(14,
            owner.body("Almerion will save your campaigns to private repositories in your own GitHub account,"
                + " so they stay in step on every computer you use."),
            owner.body("1. Copy this code.  2. Sign in on github.com and enter it.  3. Approve the request."),
            code, status, flow(open, token, cancel));
        box.setPadding(new Insets(20));
        fitTexts(box);
        stage.setScene(owner.themedScene(box, 640, 400));
        stage.show();

        DeviceFlow deviceFlow = new DeviceFlow(link.config().clientId(), link.http());
        owner.background(unchecked(deviceFlow::start), started -> {
            code.setText(started.userCode());
            status.setText("Waiting for you to approve the request on GitHub...");
            open.setDisable(false);
            open.setOnAction(e -> {
                ClipboardContent content = new ClipboardContent();
                content.putString(started.userCode());
                Clipboard.getSystemClipboard().setContent(content);
                browse(started.verificationUri());
            });
            owner.background(unchecked(() -> link.link(deviceFlow.awaitToken(started, cancelled::get))), account -> {
                stage.close();
                owner.showInfo("GitHub account linked", "Linked to GitHub as " + account.login() + ".");
                linked.run();
            }, error -> {
                if (!(error instanceof CancellationException)) status.setText(explain(error));
            });
        }, error -> status.setText(explain(error)));
    }

    private static void pasteToken(BaseScene owner, Runnable linked) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Link GitHub Account");
        dialog.setHeaderText("Paste a GitHub access token");
        PasswordField field = owner.passwordField("ghp_...");
        VBox box = new VBox(10,
            owner.body("Almerion syncs campaigns through GitHub repositories. Create a classic personal access"
                + " token on GitHub:"),
            owner.body("• Scope: repo (the link below selects it for you).\n"
                + "• Use a classic token if you join campaigns that live in someone else's account."
                + " Fine-grained tokens can only write to repositories in your own account, so GitHub"
                + " refuses uploads to a repository you were invited to.\n"
                + "• Pick an expiry date you are comfortable with; link again when it runs out."),
            owner.btn("Open the GitHub Token Page", () -> browse(TOKEN_PAGE)),
            owner.body("The token is stored only on this computer, for your Windows user."),
            field);
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().setPrefWidth(560);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        owner.styleDialog(dialog);
        Platform.runLater(field::requestFocus);
        Optional<ButtonType> choice = dialog.showAndWait();
        String token = field.getText() == null ? "" : field.getText().trim();
        if (choice.orElse(ButtonType.CANCEL) != ButtonType.OK || token.isEmpty()) return;
        owner.background(unchecked(() -> GitHubLink.shared().link(token)), account -> {
            owner.showInfo("GitHub account linked", "Linked to GitHub as " + account.login() + ".");
            linked.run();
        }, error -> owner.showInfo("Couldn't link the GitHub account", explain(error)));
    }

    // ---- per-campaign sync --------------------------------------------------------------------

    /** "Sync with GitHub...": manage an already synced campaign, or connect it to a repository. */
    static void configureCampaign(BaseScene owner, String folderName, Path folder, Runnable changed) {
        requireAccount(owner, () -> owner.background(() -> CampaignRepo.isSynced(folder), synced -> {
            if (synced) {
                manageSynced(owner, folderName, folder, changed);
            } else {
                connectCampaign(owner, folderName, folder, changed);
            }
        }, error -> owner.showError("Couldn't read the campaign's sync settings", error)));
    }

    private static void manageSynced(BaseScene owner, String folderName, Path folder, Runnable changed) {
        String repo = CampaignRepo.displayName(CampaignRepo.remoteUrl(folder).orElse(""));
        List<CampaignRepo.SetAside> copies;
        try {
            copies = CampaignRepo.setAsideCopies(folder);
        } catch (java.io.IOException e) {
            copies = List.of();
        }
        String state = CampaignSyncService.shared().status(folder)
            .map(CampaignSyncService.Status::message).orElse("Synced automatically when you open and leave it.");
        Alert alert = managementDialog(owner, repo, state, copies.size(), CampaignRepo.hasIndexLock(folder));
        ButtonType choice = alert.showAndWait().orElse(ButtonType.CLOSE);
        if (choice == REVIEW) {
            reviewSetAside(owner, folderName, folder, copies, changed);
        } else if (choice == RECOVER) {
            recoverIndexLock(owner, folderName, folder, changed);
        } else if (choice == MANUAL_FILES) {
            ManualFilesUi.review(owner, folder, true, changed);
        } else if (choice == REPAIR_LARGE) {
            repairOversizedHistory(owner, folderName, folder, changed);
        } else if (choice == SYNC_NOW) {
            CampaignSyncService.shared().syncNow(folder).thenAccept(result -> Platform.runLater(() ->
                showResult(owner, folderName, folder, result, changed)));
        } else if (choice == STOP) {
            owner.background(unchecked(() -> { CampaignRepo.setSyncEnabled(folder, false); return true; }),
                ok -> changed.run(), error -> owner.showError("Couldn't stop syncing", error));
        }
    }

    private static final ButtonType SYNC_NOW = new ButtonType("Sync Now");
    private static final ButtonType STOP = new ButtonType("Stop Syncing");
    private static final ButtonType REVIEW = new ButtonType("Put-Aside Versions");
    private static final ButtonType RECOVER = new ButtonType("Review index lock...");
    private static final ButtonType MANUAL_FILES = new ButtonType("Files Not Synced through GitHub...");
    private static final ButtonType REPAIR_LARGE = new ButtonType("Repair oversized history...");

    static Alert managementDialog(BaseScene owner, String repo, String state, int copies, boolean locked) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "", ButtonType.CLOSE);
        alert.setHeaderText("This campaign syncs with GitHub");
        FlowPane actions = flow();
        managementAction(owner, alert, actions, SYNC_NOW, SYNC_NOW.getText());
        if (copies > 0) managementAction(owner, alert, actions, REVIEW, "Put-Aside Versions (" + copies + ")");
        if (locked) managementAction(owner, alert, actions, RECOVER, RECOVER.getText());
        managementAction(owner, alert, actions, MANUAL_FILES, MANUAL_FILES.getText());
        managementAction(owner, alert, actions, REPAIR_LARGE, REPAIR_LARGE.getText());
        managementAction(owner, alert, actions, STOP, STOP.getText());
        Label repoLabel = UiTranslator.skip(owner.sectionLabel(repo));
        repoLabel.setWrapText(true);
        VBox content = new VBox(10, owner.body("Repository:"), repoLabel, owner.body(state), actions);
        content.setPrefWidth(600);
        fitTexts(content);
        alert.getDialogPane().setContent(content);
        alert.getDialogPane().setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        alert.setResizable(true);
        owner.styleDialog(alert);
        return alert;
    }

    private static void managementAction(BaseScene owner, Alert alert, FlowPane actions,
                                         ButtonType result, String caption) {
        Button button = owner.btn(caption, () -> {
            alert.setResult(result);
            alert.close();
        });
        actions.getChildren().add(button);
    }

    private static void repairOversizedHistory(BaseScene owner, String folderName, Path folder, Runnable changed) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "Use this if earlier uploads were rejected because files were too large. Almerion will fetch GitHub's"
                + " latest history, back up your original local commits inside this campaign's .git folder,"
                + " and remove files larger than 100 MiB only from unpublished commits."
                + "\n\nYour campaign files stay on this device. Published history is not rewritten or force-pushed."
                + " Close other programs using this campaign before continuing.",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setHeaderText("Back up and repair unpublished oversized files?");
        owner.styleDialog(confirm);
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            changed.run();
            return;
        }
        CampaignSyncService.shared().repairOversizedHistory(folder).thenAccept(result -> Platform.runLater(() -> {
            if (result.outcome() == CampaignRepo.Outcome.SYNCED) {
                owner.showInfo("Campaign history repair", result.message());
                ManualFilesUi.review(owner, folder, false, changed);
            } else showResult(owner, folderName, folder, result, changed);
        }));
    }

    private static void recoverIndexLock(BaseScene owner, String folderName, Path folder, Runnable changed) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "An index lock can belong to a running Git operation. Close all other Almerion windows and Git"
                + " programs using this campaign before continuing. Only continue if you have confirmed none"
                + " are running.\n\nAlmerion will move index.lock to a backup inside this campaign's .git"
                + " folder and retry syncing. Campaign files and the existing index are not deleted.",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setHeaderText("Back up the leftover index lock and retry?");
        owner.styleDialog(confirm);
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            changed.run();
            return;
        }
        CampaignSyncService.shared().recoverIndexLock(folder).thenAccept(result -> Platform.runLater(() ->
            showResult(owner, folderName, folder, result, changed)));
    }

    private static void connectCampaign(BaseScene owner, String folderName, Path folder, Runnable changed) {
        Stage stage = window("Sync \"" + folderName + "\" with GitHub");
        TextField name = owner.textField("Repository name");
        name.setText(REPO_PREFIX + folderName);
        UiTranslator.skip(name);
        Label status = owner.body("");
        ListView<GitHubApi.Repo> repos = repoList();
        Button create = owner.btn("Create Private Repository and Upload", () -> { });
        Button useExisting = owner.btn("Use Selected Repository", () -> { });
        useExisting.disableProperty().bind(repos.getSelectionModel().selectedItemProperty().isNull());

        Runnable busy = () -> {
            create.setDisable(true);
            useExisting.disableProperty().unbind();
            useExisting.setDisable(true);
        };
        BiConsumer<GitHubApi.Repo, Boolean> connect = (repo, created) -> {
            status.setText(created ? "Uploading the campaign..." : "Syncing the campaign with the repository...");
            CampaignSyncService.shared().connect(folder, repo.cloneUrl()).thenAccept(result -> Platform.runLater(() -> {
                stage.close();
                showResult(owner, folderName, folder, result, changed);
            }));
        };
        create.setOnAction(e -> {
            String repoName = name.getText() == null ? "" : name.getText().trim();
            if (!repoName.matches("[A-Za-z0-9._-]{1,100}")) {
                status.setText("Use only letters, numbers, dots, dashes and underscores in the repository name.");
                return;
            }
            busy.run();
            status.setText("Creating the private repository...");
            owner.background(unchecked(() -> GitHubLink.shared().api()
                    .createPrivateRepo(repoName, "Almerion campaign: " + folderName)),
                repo -> connect.accept(repo, true),
                error -> {
                    status.setText(explain(error));
                    create.setDisable(false);
                });
        });
        useExisting.setOnAction(e -> {
            GitHubApi.Repo repo = repos.getSelectionModel().getSelectedItem();
            if (repo == null) return;
            if (!repo.empty() && !confirmMerge(owner, repo)) return;
            busy.run();
            connect.accept(repo, false);
        });

        VBox box = new VBox(10,
            owner.body("The campaign is uploaded to a private repository in your GitHub account. From then on it"
                + " syncs automatically: changes from your other computers are fetched when you open it, and"
                + " yours are uploaded while you work and when you leave it."),
            owner.sectionLabel("New private repository"),
            name, create,
            owner.sectionLabel("Or an existing repository"),
            repos, useExisting, status);
        box.setPadding(new Insets(20));
        VBox.setVgrow(repos, Priority.ALWAYS);
        fitTexts(box);
        stage.setScene(owner.themedScene(box, 680, 600));
        stage.show();
        loadRepos(owner, repos, status);
    }

    private static boolean confirmMerge(BaseScene owner, GitHubApi.Repo repo) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "This repository already has files. They will be combined with this campaign. Where both have"
                + " changed the same file, you will be asked which version to keep. Continue?",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setHeaderText("Combine with an existing repository");
        owner.styleDialog(confirm);
        return confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    /** "Get Campaign from GitHub...": download a synced campaign onto this computer. */
    static void downloadCampaign(BaseScene owner, CampaignStorage storage, Runnable changed) {
        requireAccount(owner, () -> {
            Stage stage = window("Get a Campaign from GitHub");
            ListView<GitHubApi.Repo> repos = repoList();
            TextField folderName = owner.textField("Campaign folder name");
            UiTranslator.skip(folderName);
            Label status = owner.body("");
            repos.getSelectionModel().selectedItemProperty().addListener((obs, old, repo) -> {
                if (repo != null) folderName.setText(storage.normalizeCampaignName(stripPrefix(repo.name())));
            });
            Button download = owner.btn("Download Campaign", () -> { });
            download.disableProperty().bind(repos.getSelectionModel().selectedItemProperty().isNull());
            download.setOnAction(e -> {
                GitHubApi.Repo repo = repos.getSelectionModel().getSelectedItem();
                String name = storage.normalizeCampaignName(folderName.getText());
                if (repo == null || name.isEmpty()) return;
                if (storage.listCustomCampaigns().contains(name)) {
                    status.setText("A campaign with that folder name is already on this computer. Pick another name.");
                    return;
                }
                download.disableProperty().unbind();
                download.setDisable(true);
                status.setText("Downloading...");
                CampaignSyncService.shared().download(repo.cloneUrl(), storage.resolveCustomCampaignPath(name))
                    .thenAccept(result -> Platform.runLater(() -> {
                        if (result.outcome() == CampaignRepo.Outcome.SYNCED) {
                            stage.close();
                            owner.showInfo("Campaign downloaded", "\"" + name + "\" is now on this computer and"
                                + " syncs with GitHub automatically. If it isn't in your list yet, claim it below"
                                + " or ask its author to add you as a Game Master.");
                            ManualFilesUi.review(owner, storage.resolveCustomCampaignPath(name), false, changed);
                        } else {
                            status.setText(result.message());
                            download.setDisable(false);
                        }
                    }));
            });
            VBox box = new VBox(10,
                owner.body("Pick the repository you synced the campaign to from your other computer."),
                repos, owner.body("Save it on this computer as:"), folderName, download, status);
            box.setPadding(new Insets(20));
            VBox.setVgrow(repos, Priority.ALWAYS);
            fitTexts(box);
            stage.setScene(owner.themedScene(box, 640, 560));
            stage.show();
            loadRepos(owner, repos, status);
        });
    }

    private static String stripPrefix(String repoName) {
        return repoName.startsWith(REPO_PREFIX) ? repoName.substring(REPO_PREFIX.length()) : repoName;
    }

    private static ListView<GitHubApi.Repo> repoList() {
        ListView<GitHubApi.Repo> list = UiTranslator.skip(new ListView<>());
        list.getStyleClass().add("dnd-list-view");
        list.setPrefHeight(220);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(GitHubApi.Repo item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                setText(item.fullName() + (item.isPrivate() ? "  🔒" : "  (public)")
                    + (item.description().isBlank() ? "" : "\n" + item.description()));
            }
        });
        return list;
    }

    /** Fills {@code list} with the GM's repositories, Almerion campaign repositories first. */
    private static void loadRepos(BaseScene owner, ListView<GitHubApi.Repo> list, Label status) {
        status.setText("Loading your repositories...");
        owner.background(unchecked(() -> GitHubLink.shared().api().repositories()), repos -> {
            List<GitHubApi.Repo> sorted = repos.stream()
                .sorted(Comparator.comparing((GitHubApi.Repo r) -> !r.name().startsWith(REPO_PREFIX)))
                .toList();
            list.getItems().setAll(sorted);
            status.setText(sorted.isEmpty() ? "You don't have any repositories on GitHub yet." : "");
        }, error -> status.setText(explain(error)));
    }

    /** Reports a sync, asking the GM to choose versions on a conflict; {@code after} runs once it's all settled. */
    static void showResult(BaseScene owner, String folderName, Path folder, CampaignRepo.Result result, Runnable after) {
        if (!owner.isCurrentRole()) return;
        switch (result.outcome()) {
            case SYNCED -> owner.showInfo("Synced with GitHub", result.conflictCopies().isEmpty()
                ? "\"" + folderName + "\" is up to date on GitHub." : result.message());
            case REMOTE_AHEAD, OFFLINE -> owner.showInfo("Will sync later", result.message());
            case CONFLICT -> {
                resolveConflicts(owner, folderName, folder, result, after);
                return;
            }
            default -> {
                if (result.outcome() == CampaignRepo.Outcome.HISTORY_REPAIR_REQUIRED) {
                    Alert alert = new Alert(Alert.AlertType.WARNING, result.message(), REPAIR_LARGE, ButtonType.CLOSE);
                    alert.setHeaderText("Oversized files in earlier campaign commits");
                    owner.styleDialog(alert);
                    if (alert.showAndWait().orElse(ButtonType.CLOSE) == REPAIR_LARGE) {
                        repairOversizedHistory(owner, folderName, folder, after);
                        return;
                    }
                } else if (result.outcome() == CampaignRepo.Outcome.FAILED && CampaignRepo.hasIndexLock(folder)) {
                    Alert alert = new Alert(Alert.AlertType.WARNING, result.message(), RECOVER, ButtonType.CLOSE);
                    alert.setHeaderText("Sync problem");
                    owner.styleDialog(alert);
                    if (alert.showAndWait().orElse(ButtonType.CLOSE) == RECOVER) {
                        recoverIndexLock(owner, folderName, folder, after);
                        return;
                    }
                } else {
                    owner.showInfo("Sync problem", result.message());
                }
            }
        }
        ManualFilesUi.review(owner, folder, false, after);
    }

    private static final java.time.format.DateTimeFormatter WHEN =
        java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm");

    /**
     * Review competing catalogue fields or whole files with their versions and file timestamps.
     * "Decide Later" keeps everything as it is on this computer (nothing is
     * uploaded until the conflict is settled). {@code after} runs exactly once.
     */
    static void resolveConflicts(BaseScene owner, String folderName, Path folder, CampaignRepo.Result result,
                                 Runnable after) {
        if (!owner.isCurrentRole()) return;
        AtomicBoolean finished = new AtomicBoolean();
        Runnable done = () -> {
            if (finished.compareAndSet(false, true)) after.run();
        };
        Stage stage = window("Choose which version to keep - " + folderName);
        java.util.Map<String, ToggleGroup> groups = new java.util.LinkedHashMap<>();
        VBox rows = new VBox(12);
        for (CampaignRepo.Conflict conflict : result.conflicts()) {
            ToggleGroup group = new ToggleGroup();
            RadioButton mine = choice(owner, "This computer: " + describe(conflict.mine()), CampaignRepo.Choice.MINE, group);
            RadioButton github = choice(owner, "GitHub: " + describe(conflict.github()), CampaignRepo.Choice.GITHUB, group);
            (conflict.newer() == CampaignRepo.Choice.GITHUB ? github : mine).setSelected(true);
            Label newer = owner.body(conflict.field() != null
                ? "Suggestion uses the file's timestamp; review the field values before applying."
                : conflict.newer() == CampaignRepo.Choice.GITHUB
                ? "GitHub's version is newer." : "This computer's version is newer.");
            newer.setStyle("-fx-text-fill: #c9a84c;");
            Label path = UiTranslator.skip(owner.sectionLabel(conflict.path()));
            VBox card = new VBox(6, path);
            if (conflict.field() != null) {
                var field = conflict.field();
                card.getChildren().add(UiTranslator.skip(owner.body(field.entity() + "\n" + field.pointer())));
                TabPane values = new TabPane(
                    new Tab("Common version", conflictValue(field.before())),
                    new Tab("This computer", conflictValue(field.mine())),
                    new Tab("GitHub", conflictValue(field.github())));
                values.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
                card.getChildren().add(values);
            }
            card.getChildren().addAll(newer, mine, github);
            if (conflict.field() == null) {
                card.getChildren().add(choice(owner, "Keep both (GitHub's version is saved next to this computer's)",
                    CampaignRepo.Choice.BOTH, group));
            }
            card.setPadding(new Insets(10));
            card.setStyle("-fx-border-color: #c9a84c66; -fx-border-width: 1px; -fx-background-color: #ffffff08;");
            rows.getChildren().add(card);
            groups.put(conflict.choiceKey(), group);
        }
        ScrollPane scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        Label status = owner.body("");
        Button allMine = owner.btn("Keep All from This Computer", () -> selectAll(groups, CampaignRepo.Choice.MINE));
        Button allGithub = owner.btn("Keep All from GitHub", () -> selectAll(groups, CampaignRepo.Choice.GITHUB));
        Button apply = owner.btn("Apply Choices", () -> { });
        Button later = owner.dangerBtn("Decide Later", stage::close);
        apply.setOnAction(e -> {
            java.util.Map<String, CampaignRepo.Choice> choices = new java.util.LinkedHashMap<>();
            groups.forEach((file, group) -> choices.put(file, (CampaignRepo.Choice) group.getSelectedToggle().getUserData()));
            apply.setDisable(true);
            later.setDisable(true);
            status.setText("Merging and uploading...");
            CampaignSyncService.shared().resolve(folder, choices).thenAccept(r -> Platform.runLater(() -> {
                stage.setOnHidden(null);
                stage.close();
                showResult(owner, folderName, folder, r, done);
            }));
        });
        stage.setOnHidden(e -> done.run());

        Label intro = owner.body(result.message() + " Independent catalogue entries and object fields are merged automatically."
            + " Choose only the competing values below. Ordered lists are reviewed together."
            + " File or entry deletions that compete with edits require a choice."
            + " Until you apply your choices, nothing is overwritten or uploaded; \"Decide Later\" keeps this"
            + " computer's files as they are and asks again next time.");
        VBox box = new VBox(12, intro, scroll, flow(allMine, allGithub), flow(apply, later), status);
        box.setPadding(new Insets(20));
        fitTexts(box);
        stage.setScene(owner.themedScene(box, 760, 620));
        stage.show();
    }

    private static TextArea conflictValue(String value) {
        TextArea text = new TextArea(value == null ? UiTranslator.text("Deleted / not present") : value);
        text.setEditable(false);
        text.setWrapText(true);
        text.setPrefRowCount(5);
        return text;
    }

    /** Shows the put-aside versions for review when the campaign has any, then runs {@code after}. */
    static void reviewSetAsideIfAny(BaseScene owner, String folderName, Path folder, Runnable after) {
        owner.background(unchecked(() -> CampaignRepo.setAsideCopies(folder)), copies -> {
            if (copies.isEmpty()) after.run();
            else reviewSetAside(owner, folderName, folder, copies, after);
        }, error -> after.run());
    }

    private enum SetAsideChoice { RESTORE, DISCARD, LATER }

    /**
     * Versions an earlier sync put aside next to a file ({@code name.remote-<date>}) instead of
     * asking: let the GM put each one back, throw it away, or leave it for later.
     */
    static void reviewSetAside(BaseScene owner, String folderName, Path folder, List<CampaignRepo.SetAside> copies,
                               Runnable after) {
        AtomicBoolean finished = new AtomicBoolean();
        Runnable done = () -> {
            if (finished.compareAndSet(false, true)) after.run();
        };
        Stage stage = window("Put-aside versions - " + folderName);
        java.util.Map<CampaignRepo.SetAside, ToggleGroup> groups = new java.util.LinkedHashMap<>();
        VBox rows = new VBox(12);
        for (CampaignRepo.SetAside copy : copies) {
            ToggleGroup group = new ToggleGroup();
            RadioButton restore = setAsideChoice(owner, "Use the put-aside version (replaces this computer's file)",
                SetAsideChoice.RESTORE, group);
            RadioButton discard = setAsideChoice(owner, "Keep this computer's file and delete the put-aside version",
                SetAsideChoice.DISCARD, group);
            RadioButton later = setAsideChoice(owner, "Decide later", SetAsideChoice.LATER, group);
            later.setSelected(true);
            Label what = owner.body(copy.putAside() == null
                ? "GitHub's version, put aside because this computer had changed the same file."
                : "GitHub's version, put aside on " + WHEN.format(copy.putAside())
                    + " because this computer had changed the same file.");
            Label current = owner.body(lastChanged(folder.resolve(copy.original())));
            Label path = UiTranslator.skip(owner.sectionLabel(copy.original()));
            VBox card = new VBox(6, path, what, current, restore, discard, later);
            card.setPadding(new Insets(10));
            card.setStyle("-fx-border-color: #c9a84c66; -fx-border-width: 1px; -fx-background-color: #ffffff08;");
            rows.getChildren().add(card);
            groups.put(copy, group);
        }
        ScrollPane scroll = new ScrollPane(rows);
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        Label status = owner.body("");
        Button allRestore = owner.btn("Use All Put-Aside Versions", () -> selectAllSetAside(groups, SetAsideChoice.RESTORE));
        Button allDiscard = owner.btn("Keep All of This Computer's Files",
            () -> selectAllSetAside(groups, SetAsideChoice.DISCARD));
        Button apply = owner.btn("Apply Choices", () -> { });
        Button close = owner.dangerBtn("Decide Later", stage::close);
        apply.setOnAction(e -> {
            java.util.Map<CampaignRepo.SetAside, SetAsideChoice> chosen = new java.util.LinkedHashMap<>();
            groups.forEach((copy, group) -> chosen.put(copy, (SetAsideChoice) group.getSelectedToggle().getUserData()));
            apply.setDisable(true);
            close.setDisable(true);
            owner.background(unchecked(() -> {
                int changed = 0;
                for (var entry : chosen.entrySet()) {
                    if (entry.getValue() == SetAsideChoice.RESTORE) CampaignRepo.restoreSetAside(folder, entry.getKey());
                    else if (entry.getValue() == SetAsideChoice.DISCARD) CampaignRepo.discardSetAside(folder, entry.getKey());
                    else continue;
                    changed++;
                }
                return changed;
            }), changed -> {
                if (changed > 0 && CampaignRepo.isSynced(folder)) CampaignSyncService.shared().syncNow(folder);
                stage.close();
            }, error -> {
                apply.setDisable(false);
                close.setDisable(false);
                status.setText(explain(error));
            });
        });
        stage.setOnHidden(e -> done.run());

        Label intro = owner.body("Earlier versions of Almerion did not ask which version to keep when both computers"
            + " had changed the same file: they kept this computer's file and saved GitHub's version next to it."
            + " Choose what to do with each one. Your choices are synced to your other computers.");
        VBox box = new VBox(12, intro, scroll, flow(allRestore, allDiscard), flow(apply, close), status);
        box.setPadding(new Insets(20));
        fitTexts(box);
        stage.setScene(owner.themedScene(box, 760, 620));
        stage.show();
    }

    private static String lastChanged(Path file) {
        try {
            return "This computer's file was last changed on " + WHEN.format(
                java.nio.file.Files.getLastModifiedTime(file).toInstant().atZone(java.time.ZoneId.systemDefault())) + ".";
        } catch (java.io.IOException e) {
            return "This computer no longer has this file.";
        }
    }

    private static RadioButton setAsideChoice(BaseScene owner, String text, SetAsideChoice choice, ToggleGroup group) {
        RadioButton button = new RadioButton(text);
        button.getStyleClass().add("body-label");
        button.setWrapText(true);
        button.setUserData(choice);
        button.setToggleGroup(group);
        return button;
    }

    private static void selectAllSetAside(java.util.Map<CampaignRepo.SetAside, ToggleGroup> groups, SetAsideChoice choice) {
        for (ToggleGroup group : groups.values()) {
            for (Toggle toggle : group.getToggles()) {
                if (toggle.getUserData() == choice) toggle.setSelected(true);
            }
        }
    }

    private static RadioButton choice(BaseScene owner, String text, CampaignRepo.Choice choice, ToggleGroup group) {
        RadioButton button = new RadioButton(text);
        button.getStyleClass().add("body-label");
        button.setWrapText(true);
        button.setUserData(choice);
        button.setToggleGroup(group);
        return button;
    }

    private static void selectAll(java.util.Map<String, ToggleGroup> groups, CampaignRepo.Choice choice) {
        for (ToggleGroup group : groups.values()) {
            for (Toggle toggle : group.getToggles()) {
                if (toggle.getUserData() == choice) toggle.setSelected(true);
            }
        }
    }

    static String describe(CampaignRepo.Version version) {
        String who = version.author() == null || version.author().isBlank() ? "unknown" : version.author();
        if (version.computer() != null && !version.computer().isBlank()) who += " on " + version.computer();
        String when = version.when() == null ? ""
            : ", " + WHEN.format(version.when().atZone(java.time.ZoneId.systemDefault()));
        return (version.deleted() ? "deleted by " : "changed by ") + who + when;
    }

    // ---- status badge -------------------------------------------------------------------------

    /** A small label showing the campaign's sync state; hidden for campaigns that don't sync. */
    static Label statusBadge(BaseScene owner, Path folder) {
        Label badge = new Label();
        badge.setVisible(false);
        badge.setManaged(false);
        Path key = CampaignSyncService.key(folder);
        CampaignSyncService service = CampaignSyncService.shared();
        BiConsumer<Path, CampaignSyncService.Status> listener = (path, status) -> {
            if (path.equals(key)) Platform.runLater(() -> apply(badge, status));
        };
        service.addListener(listener);
        badge.sceneProperty().addListener((obs, old, scene) -> {
            if (old != null && scene == null) service.removeListener(listener);
        });
        badge.setOnMouseClicked(e -> service.status(folder).ifPresent(status -> {
            if (status.state() == CampaignSyncService.State.CONFLICT) {
                // Fetch again so the choices reflect GitHub as it is now.
                service.syncNow(folder).thenAccept(result -> Platform.runLater(() -> showResult(owner,
                    String.valueOf(folder.getFileName()), folder, result, () -> { })));
            } else if (status.state() == CampaignSyncService.State.WAITING) {
                showOpenMaps(owner, folder);
            } else if (status.state() == CampaignSyncService.State.ERROR) {
                manageSynced(owner, String.valueOf(folder.getFileName()), folder, () -> { });
            } else {
                owner.showInfo("GitHub sync", status.message());
            }
        }));
        owner.background(() -> CampaignRepo.isSynced(folder), synced -> {
            if (!synced) return;
            badge.setVisible(true);
            badge.setManaged(true);
            Optional<CampaignSyncService.Status> current = service.status(folder);
            if (current.isPresent()) {
                apply(badge, current.get());
            } else {
                badge.setText("GitHub sync on");
                badge.getStyleClass().setAll("label", "body-label");
            }
        }, error -> { });
        return badge;
    }

    /** Explains which maps hold automatic sync back, and lets the GM drop edits of maps no longer open. */
    private static void showOpenMaps(BaseScene owner, Path folder) {
        if (!com.dnd.data.LiveMapDrafts.hasOpen(folder)) {
            CampaignSyncService.shared().syncNow(folder);
            owner.showInfo("GitHub sync", "The maps are closed now. Syncing with GitHub...");
            return;
        }
        java.util.List<String> maps = com.dnd.data.LiveMapDrafts.describe(folder);
        boolean closed = maps.stream().anyMatch(line -> line.contains("closed with unsaved changes"));
        ButtonType discard = new ButtonType("Discard closed map changes");
        Alert alert = new Alert(Alert.AlertType.INFORMATION, "", closed
            ? new ButtonType[] {discard, ButtonType.CLOSE} : new ButtonType[] {ButtonType.CLOSE});
        alert.setTitle("GitHub sync");
        alert.setHeaderText("Sync waits for these maps");
        alert.setContentText(String.join("\n", maps) + "\n\n" + com.dnd.ui.i18n.UiTranslator.text(closed
            ? "Maps marked \"closed with unsaved changes\" were left without saving. Open them in the Map Editor and save, "
                + "or discard those changes. Sync continues by itself once every map is saved and closed."
            : "Sync continues by itself once every map is saved and closed."));
        owner.styleDialog(alert);
        if (alert.showAndWait().orElse(ButtonType.CLOSE) == discard) {
            com.dnd.data.LiveMapDrafts.discardClosed(folder);
            if (!com.dnd.data.LiveMapDrafts.hasOpen(folder)) CampaignSyncService.shared().syncNow(folder);
        }
    }

    private static void apply(Label badge, CampaignSyncService.Status status) {
        badge.setVisible(true);
        badge.setManaged(true);
        badge.setTooltip(new Tooltip(status.message()));
        switch (status.state()) {
            case SYNCING -> {
                badge.setText("⟳ Syncing...");
                badge.getStyleClass().setAll("label", "body-label");
            }
            case SYNCED -> {
                badge.setText("✓ Synced");
                badge.getStyleClass().setAll("label", "success-badge");
            }
            case OFFLINE -> {
                badge.setText("⚠ Offline - will retry");
                badge.getStyleClass().setAll("label", "error-label");
            }
            case CONFLICT -> {
                badge.setText("⚠ Conflict - choose versions");
                badge.getStyleClass().setAll("label", "error-label");
            }
            case ERROR -> {
                badge.setText("⚠ Sync problem");
                badge.getStyleClass().setAll("label", "error-label");
            }
            case WAITING -> {
                badge.setText(status.message().contains("closed with unsaved changes")
                    ? "⏸ Sync waits: unsaved map changes" : "⏸ Sync waits for open maps");
                badge.getStyleClass().setAll("label", "body-label");
            }
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Stage window(String title) {
        Stage stage = new Stage();
        stage.setTitle(title);
        stage.initOwner(WindowOrder.current());
        stage.initModality(Modality.WINDOW_MODAL);
        return stage;
    }

    /**
     * Long texts wrap and buttons keep their full width, so no label or button caption is cut
     * off with "..." (translated captions are often much longer than the English ones).
     */
    static void fitTexts(javafx.scene.Parent root) {
        for (Node node : root.getChildrenUnmodifiable()) {
            if (node instanceof Labeled labeled && !(node instanceof ButtonBase)) {
                labeled.setWrapText(true);
                labeled.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
            }
            if (node instanceof ButtonBase button) {
                button.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            }
            if (node instanceof javafx.scene.Parent parent && !(node instanceof Control)) fitTexts(parent);
        }
    }

    private static FlowPane flow(Node... nodes) {
        FlowPane pane = new FlowPane(10, 10, nodes);
        pane.setAlignment(Pos.CENTER_LEFT);
        pane.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        return pane;
    }

    static void browse(String url) {
        Thread thread = new Thread(() -> {
            try {
                java.awt.Desktop.getDesktop().browse(URI.create(url));
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Could not open " + url, e);
            }
        }, "open-github");
        thread.setDaemon(true);
        thread.start();
    }

    private static Throwable rootCause(Throwable error) {
        Throwable t = error;
        while (t instanceof WrappedException && t.getCause() != null) t = t.getCause();
        return t;
    }

    /** A message the GM can act on; raw network exceptions become "can't reach GitHub". */
    private static String explain(Throwable error) {
        Throwable cause = rootCause(error);
        if (cause instanceof java.io.IOException) {
            return "Can't reach GitHub. Check your internet connection and try again.";
        }
        return BaseScene.friendlyError(cause);
    }

    /** Lets checked-exception work run through {@link BaseScene#background}. */
    private static <T> java.util.function.Supplier<T> unchecked(Callable<T> work) {
        return () -> {
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new WrappedException(e);
            }
        };
    }

    private static final class WrappedException extends RuntimeException {
        WrappedException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }
}
