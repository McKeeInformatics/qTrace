/*
 * qTrace — QuPath workflow provenance extension
 * Copyright (C) 2026 Romain Tourte
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 */

package io.qtrace.versiongraph;

import io.qtrace.Theme;
import io.qtrace.VersionGraph;

import io.qtrace.StampIntegrity;

import io.qtrace.ReplaySkip;

import io.qtrace.QTraceI18n;

import io.qtrace.QTraceConfig;

import com.google.gson.*;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import qupath.lib.gui.QuPathGUI;

import java.io.File;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Commit-graph window — visualizes a .qtrace as a git-like history (v1: linear "main" branch).
 *
 * Each session is one commit, drawn left→right and chained by {@code parent_session_id}.
 * A commit has exactly one author (the contributor who exported/stamped it): one badge per node.
 * Node title = stamp notes (→ scope → "Session #n"). The side panel answers "who did what":
 * the contributor and the categorized actions of that commit (from the {@code contributions}
 * block, which already excludes pre-tracking steps inherited from a prior contributor).
 *
 * Below the graph, a vertical step timeline (git-graph style, model in {@link VersionTimeline})
 * lists every captured action as a grey dot, each session closing on its stamp milestone —
 * a dot coloured by confidence, or a hollow dashed one when the session was never stamped.
 *
 * It only reads. A module can build a window of its own on it: the {@code protected} members and
 * the hooks below ({@link #contentOf}, {@link #decorateStepRow}, …) are its extension points.
 */
public class QTraceCommitGraph implements VersionGraph.Window {

    // ── Catppuccin Mocha (matches QTraceDashboard / QTracePanel) ───────────────
    protected static final String BG_BASE    = "-qt-bg-base";
    protected static final String BG_SURFACE = "-qt-bg-surface";
    protected static final String BG_CARD    = "-qt-bg-card";
    protected static final String BORDER     = "-qt-border";
    protected static final String TEXT_MAIN  = "-qt-text-main";
    protected static final String TEXT_SUB   = "-qt-text-sub";
    protected static final String TEXT_MUTED = "-qt-text-muted";
    protected static final String BLUE       = "-qt-blue";
    protected static final String GREEN      = "-qt-green";
    protected static final String PEACH      = "-qt-peach";
    protected static final String RED        = "-qt-red";
    protected static final String MAUVE      = "-qt-mauve";   // a workflow's packets: neither stamped nor unstamped

    // ── Layout constants ───────────────────────────────────────────────────────
    private static final double X_GAP   = 190;
    private static final double ORIGIN_X = 90;
    private static final double LANE_Y   = 122;
    // A session is a small picture frame: what its stamp left of the image fills it.
    private static final double NODE_W   = 120, NODE_H = 90, NODE_ARC = 10;

    // ── Node model ─────────────────────────────────────────────────────────────
    protected static final class Node {
        String  id, parentId, branch;
        String  contributor, validator, confidence, fidelity, notes, scope, exportedAt, imageHashShort;
        boolean signed;
        boolean stamped = true;     // false: autosaved session, never validated
        boolean live;               // the open image's capture, not in the .qtrace yet
        boolean covered;            // unstamped, but a later stamp validated it: frozen like a stamped one
        int     stepsCaptured, preTracking;
        JsonObject contributions;   // { contributor, actions:{cat:count} }
        double  cx, cy;             // canvas centre (for hit-testing)
        int     index;
        // A workflow's packet: its notes, the stamp facts of the session it comes from (null for
        // a packet created in the workflow), what it holds.
        boolean packet;
        String  packetNotes;
        JsonObject origin;
        int     steps, sideRecords;
        StampPicture picture;       // what the stamp left of the image; null: nothing

        /** Its place in the record's {@code sessions[]} (a workflow's packets: in the order they play). */
        public int index() { return index; }
        /** A workflow's packet: how many instructions it holds. */
        public int steps() { return steps; }
        /** A workflow's packet: what its author wrote about it. */
        public String packetNotes() { return packetNotes; }
    }

    protected final QuPathGUI qupath;
    protected VersionGraph.Host host;
    protected File loadedFile;
    protected final Stage     stage;
    protected final Canvas    canvas;
    protected final VBox      detailBox;
    private final StampPictures pictures = new StampPictures();
    private Node drawnSelection;      // what redraw() last ringed: a picture read meanwhile is drawn around it
    protected final Label     headerLabel;
    protected final List<Node> nodes = new ArrayList<>();
    // The window's frame, for a window built on this one: the bar at the top (title, buttons,
    // Open last), what sits above the panes, the pane of the list (title, list, footer).
    protected final HBox header;
    private final Button openBtn;
    private final BorderPane root;
    private final SplitPane graphAndSteps;
    protected final VBox top;
    protected final VBox timelinePane;

    // Step timeline (below the graph).
    protected static final String MONO = "Monospaced";
    private static final String ROW_IDLE = "-fx-border-color: transparent; -fx-border-width: 0 0 0 3;";
    private static final String ROW_SELECTED = "-fx-background-color: -qt-peach-soft;"
        + "-fx-border-color: " + PEACH + "; -fx-border-width: 0 0 0 3;";
    // Virtualized: real traces carry ~900 steps; one node tree per row made every click relayout
    // them all (~1 s per click). A ListView only builds the rows on screen.
    protected final ListView<VersionTimeline.Entry> timelineList;
    protected final Label      timelineFooter;
    protected final Map<Integer, Integer> milestoneIndex = new HashMap<>();   // session → list index
    protected List<VersionTimeline.Entry> allEntries = List.of();
    private JsonObject timelineRoot;
    protected Integer shownSession;   // node clicked in the graph: only its steps are listed; null = all

    public QTraceCommitGraph(QuPathGUI qupath) {
        this.qupath = qupath;
        this.stage  = new Stage();
        stage.setTitle(QTraceI18n.t("graph.window.title"));
        // setWidth()/setHeight() weren't honored on first show() no matter when they were
        // called (window opened at JavaFX's 200×200 default) — only setMinWidth/setMinHeight
        // reliably applied, so those carry the real target size instead.
        stage.setMinWidth(1180);
        stage.setMinHeight(760);

        headerLabel = new Label("");
        headerLabel.setFont(Font.font("System", FontWeight.BOLD, 13));
        Theme.text(headerLabel, TEXT_MAIN);

        openBtn = new Button(QTraceI18n.t("graph.open"));
        openBtn.setId("graph-open-button"); // looked up by the screenshot harness — see ScreenshotHarness
        styleButton(openBtn);
        openBtn.setOnAction(e -> chooseFile());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header = new HBox(4, headerLabel, spacer, openBtn);
        header.setId("graph-header"); // looked up by the screenshot harness — see ScreenshotHarness
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(10, 14, 10, 14));
        header.setStyle("-fx-background-color: " + BG_CARD + ";");

        canvas = new Canvas(900, 230);
        Pane canvasPane = new Pane(canvas);
        canvasPane.setStyle("-fx-background-color: " + BG_BASE + ";");
        ScrollPane scroll = new ScrollPane(canvasPane);
        scroll.setId("graph-canvas"); // looked up by the screenshot harness — see ScreenshotHarness
        scroll.setStyle("-fx-background: " + BG_BASE + "; -fx-background-color: " + BG_BASE + ";");
        scroll.setFitToHeight(true);

        detailBox = new VBox(6);
        detailBox.setId("graph-detail-panel"); // looked up by the screenshot harness — see ScreenshotHarness
        detailBox.setPadding(new Insets(12));
        detailBox.setStyle("-fx-background-color: " + BG_SURFACE + ";");
        showEmptyDetail();

        // A node limits the timeline to its session; a click beside the nodes lists everything again.
        canvas.setOnMouseClicked(e -> {
            Node hit = nodeAt(e.getX(), e.getY());
            if (onCanvasClick(hit, e)) return;
            shownSession = hit != null ? Integer.valueOf(hit.index) : null;
            showTimeline();
            if (hit != null) selectCommit(hit);
            else { redraw(null); showEmptyDetail(); }
        });

        Label timelineTitle = new Label(QTraceI18n.t("graph.timeline.title"));
        Theme.text(timelineTitle, BLUE);
        timelineTitle.setFont(Font.font("System", FontWeight.BOLD, 12));
        timelineTitle.setPadding(new Insets(8, 14, 6, 14));

        timelineList = new ListView<>();
        timelineList.setId("graph-timeline"); // looked up by the screenshot harness — see ScreenshotHarness
        timelineList.setStyle("-fx-background-color: " + BG_BASE + "; -fx-control-inner-background: " + BG_BASE + ";"
            + "-fx-background-insets: 0; -fx-padding: 0;");
        timelineList.setCellFactory(lv -> {
            TimelineCell cell = new TimelineCell();
            cellCreated(cell);
            return cell;
        });
        Label placeholder = muted(QTraceI18n.t("graph.timeline.empty"));
        fill(placeholder, Theme.web(TEXT_MUTED));
        timelineList.setPlaceholder(placeholder);
        timelineList.getSelectionModel().selectedItemProperty().addListener((o, was, e) -> {
            if (ownsSelection()) return;
            if (e == null || e.sessionIndex() >= nodes.size()) return;
            Node n = nodes.get(e.sessionIndex());
            if (e.kind() == VersionTimeline.Kind.STEP) showStepDetail(e, n); else showDetail(n);
            redraw(n);
        });
        VBox.setVgrow(timelineList, Priority.ALWAYS);

        timelineFooter = new Label("");
        timelineFooter.setFont(Font.font(MONO, 10));
        Theme.text(timelineFooter, TEXT_MUTED);
        timelineFooter.setMaxWidth(Double.MAX_VALUE);
        timelineFooter.setPadding(new Insets(6, 14, 6, 14));
        timelineFooter.setStyle("-fx-background-color: " + BG_SURFACE + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-width: 1 0 0 0;");

        timelinePane = new VBox(timelineTitle, timelineList, timelineFooter);
        timelinePane.setStyle("-fx-background-color: " + BG_BASE + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-width: 1 0 0 0;");

        SplitPane split = new SplitPane(scroll, timelinePane);
        graphAndSteps = split;
        split.setOrientation(javafx.geometry.Orientation.VERTICAL);
        split.setDividerPositions(0.34);
        split.setStyle("-fx-background-color: " + BG_BASE + "; -fx-box-border: transparent;");

        root = new BorderPane();
        top = new VBox(header);
        root.setTop(top);
        // The detail panel is as wide as the reader wants it: a script needs more room than a commit's few lines. It keeps its width when the window is resized.
        // It scrolls: a stamp's picture, its facts and its notes can be taller than the window.
        ScrollPane detailScroll = new ScrollPane(detailBox);
        detailScroll.setFitToWidth(true);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        detailScroll.setMinWidth(220);
        detailScroll.setPrefWidth(280);
        detailScroll.setStyle("-fx-background: " + BG_SURFACE + "; -fx-background-color: " + BG_SURFACE + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-width: 0 0 0 1; -fx-padding: 0;");
        SplitPane main = new SplitPane(split, detailScroll);
        main.setDividerPositions(1 - 280.0 / 1180);
        SplitPane.setResizableWithParent(detailScroll, false);
        main.setStyle("-fx-background-color: " + BG_BASE + "; -fx-box-border: transparent;");
        root.setCenter(main);
        root.setStyle("-fx-background-color: " + BG_BASE + ";");

        stage.setScene(new Scene(root, 1180, 760));
        stage.setOnCloseRequest(e -> { if (!mayLeave()) e.consume(); });
    }

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * The window's content for another window to show (the Dashboard's Version tab): the
     * window itself is never shown, and the content reads what it is given, without a chooser.
     */
    Parent embedded() {
        header.getChildren().remove(openBtn);
        // Shorter than the window: the graph keeps the height of its drawing (and its scroll bar), the steps get the rest.
        graphAndSteps.heightProperty().addListener((o, was, h) -> {
            if (h.doubleValue() > 0)
                graphAndSteps.setDividerPositions(Math.min(0.6, (canvas.getHeight() + 20) / h.doubleValue()));
        });
        stage.getScene().setRoot(new Pane());
        return root;
    }

    public void setHost(VersionGraph.Host host) { this.host = host; }

    /**
     * Opens the graph for the given .qtrace. Without one, shows the open image's capture in
     * progress when the host has one, else prompts a chooser.
     */
    @Override public void show(File preselected) {
        if (preselected != null && preselected.isFile()) load(preselected);
        else if (host != null && host.liveSession(null) != null) load(null);
        else chooseFile();
        stage.show();
        stage.toFront();
        stage.setIconified(false);
    }

    @Override public boolean isShowing()   { return stage.isShowing(); }
    @Override public boolean isIconified() { return stage.isIconified(); }
    @Override public void    minimize()    { stage.setIconified(true); }
    @Override public void    front()       { stage.show(); stage.toFront(); stage.setIconified(false); }

    /**
     * Selects and highlights the commit at {@code index} (0 = first/oldest), same effect
     * as clicking its node on the canvas — populates the detail panel on the right. No-op
     * if the index is out of range or nothing is loaded yet. Used by the screenshot harness
     * so version-graph.png shows a populated detail panel instead of the empty placeholder.
     */
    public void selectNode(int index) {
        if (index < 0 || index >= nodes.size()) return;
        selectCommit(nodes.get(index));
    }

    /** Commit selected from the graph or its timeline milestone: detail panel + both views in sync. */
    private void selectCommit(Node n) {
        Integer i = milestoneIndex.get(n.index);
        if (i == null) { showDetail(n); redraw(n); return; }
        timelineList.getSelectionModel().select(i);   // listener fills the detail panel
        timelineList.scrollTo(Math.max(0, i - 3));
    }

    // ── Loading ──────────────────────────────────────────────────────────────--

    protected void chooseFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle(QTraceI18n.t("graph.open"));
        try {
            File dir = QTraceConfig.get().readExportDir().orElse(QTraceConfig.get().getExportDir()).toFile();
            if (dir.isDirectory()) fc.setInitialDirectory(dir);
        } catch (Exception ignored) {}
        prepareChooser(fc);
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(".qtrace", "*.qtrace"));
        File f = fc.showOpenDialog(stage);
        if (f == null || !mayLeave()) return;
        left();
        load(f);
    }

    /** {@code file} null: no .qtrace yet — only the host's capture in progress. */
    protected void load(File file) {
        loadedFile = file;
        pictures.record(file);
        nodes.clear();
        JsonObject loaded = null;
        try {
            JsonObject root = contentOf(file);
            loaded = root;
            if (!root.has("sessions") || !root.get("sessions").isJsonArray()) root.add("sessions", new JsonArray());
            JsonArray sessions = root.getAsJsonArray("sessions");
            // The capture in progress belongs to the record, not to a workflow.
            JsonObject live = host != null && !isWorkflow(root) ? host.liveSession(file) : null;
            if (live != null) sessions.add(live);

            String imgName = root.has("image") && root.getAsJsonObject("image").has("name")
                ? root.getAsJsonObject("image").get("name").getAsString()
                : file != null ? file.getName() : live != null ? str(live, "image_name", "") : "";
            headerLabel.setText(isWorkflow(root) ? str(root, "title", imgName) : "⑃  " + imgName);

            for (int i = 0; i < sessions.size(); i++) {
                nodes.add(parseNode(sessions.get(i).getAsJsonObject(), i));
            }
        } catch (Exception e) {
            headerLabel.setText(QTraceI18n.t("graph.load.error") + " — " + e.getMessage());
        }
        boolean stampAfter = false;
        for (int i = nodes.size() - 1; i >= 0; i--) {
            nodes.get(i).covered = !nodes.get(i).stamped && stampAfter;
            stampAfter |= nodes.get(i).stamped;
        }
        layout();
        redraw(null);
        showEmptyDetail();
        buildTimeline(loaded);
        loaded();
    }

    protected static boolean isWorkflow(JsonObject root) {
        return "workflow".equals(str(root, "kind", null));
    }

    protected final javafx.animation.PauseTransition refreshDelay =
        new javafx.animation.PauseTransition(javafx.util.Duration.millis(400));

    /**
     * The open image's capture or its .qtrace changed (a step captured, a session committed):
     * shows it, shortly after — a burst of steps is one refresh. {@code current} is the open
     * image's .qtrace, adopted when the window was opened before that file existed. FX thread.
     */
    @Override public void refresh(File current) {
        if (!stage.isShowing()) return;
        if (keepsItsOwnContent()) {
            captureChanged();
            return;
        }
        if (loadedFile == null && current != null) loadedFile = current;
        refreshDelay.setOnFinished(e -> {
            int size = timelineList.getItems().size();
            int top = firstVisibleRow();
            boolean atLatest = size == 0 || top <= 0;   // reading the latest, at the top: keep following
            reload(timelineList.getSelectionModel().getSelectedIndex(), top, atLatest);
        });
        refreshDelay.playFromStart();
    }

    /**
     * Another image was opened in QuPath: the window switches to its history ({@code current}:
     * its .qtrace, null when it has none yet — then only its capture in progress, if any). FX thread.
     */
    @Override public void showImage(File current) {
        if (!stage.isShowing() || keepsItsOwnContent()) return;
        refreshDelay.stop();
        load(current);
    }

    /** Reads the file and the capture again; the session shown, the selection and the scroll stay. */
    protected void reload(int selected, int top, boolean followLatest) {
        Integer session = shownSession;
        load(loadedFile);
        if (session != null && session < nodes.size()) {
            shownSession = session;
            showTimeline();
        }
        int size = timelineList.getItems().size();
        if (selected >= 0 && selected < size) timelineList.getSelectionModel().select(selected);
        else if (session != null && session < nodes.size()) redraw(nodes.get(session));
        if (followLatest) timelineList.scrollTo(0);
        else if (top >= 0 && top < size) timelineList.scrollTo(top);
    }

    protected int firstVisibleRow() {
        return timelineList.lookup(".virtual-flow") instanceof javafx.scene.control.skin.VirtualFlow<?> flow
            && flow.getFirstVisibleCell() != null ? flow.getFirstVisibleCell().getIndex() : -1;
    }

    /**
     * −/+ on a step row: the choice is saved by the host, then the file is read again. The
     * list keeps its place and its selection — only the rows on screen are rebuilt.
     */
    private void toggleReplaySkip(VersionTimeline.Entry e) {
        if (host == null) return;
        int selected = timelineList.getSelectionModel().getSelectedIndex();
        int top = firstVisibleRow();
        try {
            host.setReplaySkip(loadedFile, e.script(), !e.replaySkip());
        } catch (Exception ex) {
            headerLabel.setText(QTraceI18n.t("graph.step.skip.error") + " — " + ex.getMessage());
            return;
        }
        reload(selected, top, false);
    }

    private Node parseNode(JsonObject s, int index) {
        Node n = new Node();
        n.index         = index;
        n.id            = str(s, "session_id", "");
        n.parentId      = str(s, "parent_session_id", null);
        n.branch        = str(s, "branch", "main");
        n.contributor   = str(s, "user", "unknown");
        n.exportedAt    = str(s, "exported_at", "");
        n.stepsCaptured = s.has("steps_captured") ? s.get("steps_captured").getAsInt() : 0;
        n.stamped       = StampIntegrity.isStamped(s);
        n.live          = s.has("live") && s.get("live").getAsBoolean();
        n.picture       = n.stamped && !n.live ? StampPicture.of(s) : null;
        n.packet        = "workflow".equals(str(s, "validation_state", null));
        if (n.packet) {
            n.notes       = str(s, "title", null);
            n.packetNotes = str(s, "notes", "");
            n.origin      = s.has("origin") && s.get("origin").isJsonObject() ? s.getAsJsonObject("origin") : null;
            n.steps       = s.has("steps") && s.get("steps").isJsonArray() ? s.getAsJsonArray("steps").size() : 0;
            for (String side : new String[] {"class_list", "display_settings"})
                if (s.has(side) && s.get(side).isJsonArray()) n.sideRecords += s.getAsJsonArray(side).size();
        }

        if (s.has("steps") && s.get("steps").isJsonArray()) {
            for (JsonElement el : s.getAsJsonArray("steps")) {
                JsonObject st = el.getAsJsonObject();
                if (st.has("pre_tracking") && st.get("pre_tracking").getAsBoolean()) n.preTracking++;
            }
        }
        if (s.has("contributions") && s.get("contributions").isJsonObject())
            n.contributions = s.getAsJsonObject("contributions");

        if (s.has("validation") && s.get("validation").isJsonObject()) {
            JsonObject v = s.getAsJsonObject("validation");
            n.validator  = str(v, "validator", null);
            n.confidence = str(v, "confidence", null);
            n.fidelity   = str(v, "classifier_fidelity", null);
            n.notes      = str(v, "notes", null);
            n.scope      = str(v, "scope", null);
            n.signed     = v.has("validatorKeyPub") && !v.get("validatorKeyPub").getAsString().isBlank();
            String ih    = str(v, "imageHash", null);
            if (ih != null && ih.length() >= 12) n.imageHashShort = ih.substring(0, 12) + "…";
        }
        return n;
    }

    // ── Layout & drawing ─────────────────────────────────────────────────────--

    private void layout() {
        for (Node n : nodes) {
            // Latest session first, on the left.
            n.cx = ORIGIN_X + (nodes.size() - 1 - n.index) * X_GAP;
            n.cy = LANE_Y;   // v1: single "main" lane
        }
        double width = Math.max(900, ORIGIN_X * 2 + Math.max(0, nodes.size() - 1) * X_GAP);
        canvas.setWidth(width);
    }

    protected void redraw(Node selected) {
        drawnSelection = selected;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Theme.web(BG_BASE));
        g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());

        if (nodes.isEmpty()) {
            g.setFill(Theme.web(TEXT_MUTED));
            g.setFont(Font.font("System", 13));
            g.setTextAlign(TextAlignment.LEFT);
            g.fillText(QTraceI18n.t("graph.empty"), 30, LANE_Y);
            return;
        }

        // Edges: parent → child (linear in v1).
        g.setStroke(Theme.web(BORDER));
        g.setLineWidth(3);
        for (int i = 1; i < nodes.size(); i++) {
            Node a = nodes.get(i - 1), b = nodes.get(i);
            if (a.cx < b.cx) g.strokeLine(a.cx + NODE_W / 2, a.cy, b.cx - NODE_W / 2, b.cy);
            else g.strokeLine(b.cx + NODE_W / 2, b.cy, a.cx - NODE_W / 2, a.cy);   // a record: b, the later one, is on the left
        }

        for (Node n : nodes) drawNode(g, n, n == selected || highlighted(n));
    }

    private void drawNode(GraphicsContext g, Node n, boolean selected) {
        Color nodeColor = nodeColor(n);

        double x = n.cx - NODE_W / 2, y = n.cy - NODE_H / 2;

        if (selected) {
            g.setStroke(Theme.web(BLUE));
            g.setLineWidth(3);
            g.strokeRoundRect(x - 5, y - 5, NODE_W + 10, NODE_H + 10, NODE_ARC + 8, NODE_ARC + 8);
        }
        g.setTextAlign(TextAlignment.CENTER);
        if (n.packet) {
            // A workflow's packet has no picture: its number says when it plays.
            g.setFill(Theme.web(MAUVE));
            g.fillRoundRect(x, y, NODE_W, NODE_H, NODE_ARC, NODE_ARC);
            g.setFill(Theme.web(BG_BASE));
            g.setFont(Font.font("System", FontWeight.BOLD, 15));
            g.fillText("#" + (n.index + 1), n.cx, n.cy + 5);
        } else if (n.stamped) {
            // The stamp's picture, framed in the colour of its confidence.
            g.setFill(Theme.web(BG_SURFACE));
            g.fillRoundRect(x, y, NODE_W, NODE_H, NODE_ARC, NODE_ARC);
            StampPictures.Thumb thumb = pictures.thumb(n.picture, () -> redraw(drawnSelection));
            if (thumb.image() != null) {
                double[] c = StampPicture.cover(thumb.image().getWidth(), thumb.image().getHeight(), NODE_W, NODE_H);
                g.save();
                g.beginPath();
                g.moveTo(x + NODE_ARC / 2, y);
                g.arcTo(x + NODE_W, y, x + NODE_W, y + NODE_H, NODE_ARC / 2);
                g.arcTo(x + NODE_W, y + NODE_H, x, y + NODE_H, NODE_ARC / 2);
                g.arcTo(x, y + NODE_H, x, y, NODE_ARC / 2);
                g.arcTo(x, y, x + NODE_W, y, NODE_ARC / 2);
                g.closePath();
                g.clip();
                g.drawImage(thumb.image(), c[0], c[1], c[2], c[3], x, y, NODE_W, NODE_H);
                g.restore();
            } else if (thumb.read()) {
                g.setFill(Theme.web(TEXT_MUTED));
                g.setFont(Font.font("System", 10));
                g.fillText(StampPictures.text("graph.picture.short", "No image", "Sans image"), n.cx, n.cy + 4);
            }
            g.setStroke(nodeColor);
            g.setLineWidth(3);
            g.strokeRoundRect(x, y, NODE_W, NODE_H, NODE_ARC, NODE_ARC);
        } else {
            // Unstamped (autosaved) session: hollow, dashed — recorded, not validated.
            g.setFill(Theme.web(BG_BASE));
            g.fillRoundRect(x, y, NODE_W, NODE_H, NODE_ARC, NODE_ARC);
            g.setStroke(Theme.web(TEXT_MUTED));
            g.setLineWidth(2);
            g.setLineDashes(4, 4);
            g.strokeRoundRect(x, y, NODE_W, NODE_H, NODE_ARC, NODE_ARC);
            g.setLineDashes();
        }

        // Contributor badge (initials) above the node — one author per commit.
        // The session's number stands beside it, the two centred together (a packet has its own in its frame).
        String number = n.packet ? "" : "#" + (n.index + 1);
        Font numberFont = Font.font("System", FontWeight.BOLD, 13);
        double beside = 0;
        if (!number.isEmpty()) {
            javafx.scene.text.Text measure = new javafx.scene.text.Text(number);
            measure.setFont(numberFont);
            beside = 6 + measure.getLayoutBounds().getWidth();
        }
        double bx = n.cx - beside / 2, by = n.cy - NODE_H / 2 - 20;
        double br = 13;
        g.setFill(contributorColor(n.contributor));
        g.fillOval(bx - br, by - br, br * 2, br * 2);
        g.setFill(Theme.web(BG_BASE));
        g.setFont(Font.font("System", FontWeight.BOLD, 10));
        g.fillText(initials(n.contributor), bx, by + 3);
        if (!number.isEmpty()) {
            g.setFill(Theme.web(n.stamped ? TEXT_MAIN : TEXT_MUTED));
            g.setFont(numberFont);
            g.setTextAlign(TextAlignment.LEFT);
            g.fillText(number, bx + 13 + 6, by + 5);
            g.setTextAlign(TextAlignment.CENTER);
        }

        // Contributor name above the badge.
        g.setFill(Theme.web(TEXT_SUB));
        g.setFont(Font.font("System", 10));
        g.fillText(ellipsis(n.contributor, 18), n.cx, by - br - 4);

        // Title (notes → scope → Session #n) below the node.
        g.setFill(Theme.web(TEXT_MAIN));
        g.setFont(Font.font("System", FontWeight.BOLD, 11));
        g.fillText(ellipsis(title(n), 22), n.cx, n.cy + NODE_H / 2 + 18);

        // A packet says what it holds: it has no stamp, and no date of its own.
        if (n.packet) {
            g.setFill(Theme.web(MAUVE));
            g.setFont(Font.font("System", FontWeight.BOLD, 10));
            g.fillText(QTraceI18n.f("graph.packet.count", n.steps), n.cx, n.cy + NODE_H / 2 + 34);
            return;
        }
        // Validator + signature mark — or the unstamped mark.
        if (!n.stamped) {
            g.setFill(Theme.web(TEXT_MUTED));
            g.setFont(Font.font("System", FontWeight.BOLD, 10));
            g.fillText(QTraceI18n.t(n.live ? "graph.live" : "graph.unstamped"), n.cx, n.cy + NODE_H / 2 + 34);
        } else if (n.validator != null) {
            g.setFill(n.signed ? Theme.web(GREEN) : Theme.web(TEXT_MUTED));
            g.setFont(Font.font("System", 10));
            g.fillText((n.signed ? "✓ " : "") + ellipsis(n.validator, 20), n.cx, n.cy + NODE_H / 2 + 34);
        }
        // Date.
        g.setFill(Theme.web(TEXT_MUTED));
        g.setFont(Font.font("System", 9));
        g.fillText(dateShort(n.exportedAt), n.cx, n.cy + NODE_H / 2 + 48);
    }

    // ── Step timeline ──────────────────────────────────────────────────────────

    private void buildTimeline(JsonObject root) {
        List<VersionTimeline.Entry> entries = new ArrayList<>();
        if (root != null)
            for (VersionTimeline.Entry e : VersionTimeline.build(root, ZoneId.systemDefault()))
                if (e.sessionIndex() < nodes.size()) entries.add(e);
        allEntries   = entries;
        timelineRoot = root;
        shownSession = null;
        showTimeline();
    }

    /** Lists {@link #allEntries} without the inherited steps, limited to {@link #shownSession} if any. */
    protected void showTimeline() {
        JsonObject root = timelineRoot;
        milestoneIndex.clear();
        List<VersionTimeline.Entry> entries = rowsFor(allEntries, shownSession);
        for (int i = 0; i < entries.size(); i++)
            if (entries.get(i).kind() != VersionTimeline.Kind.STEP) milestoneIndex.put(entries.get(i).sessionIndex(), i);
        timelineList.getItems().setAll(entries);
        timelineFooter.setTooltip(null);
        if (writeFooter(entries)) return;
        if (entries.isEmpty()) {
            timelineFooter.setText("");
            return;
        }
        String footer = shownSession != null
            ? QTraceI18n.f("graph.timeline.footer.session", VersionTimeline.stepCount(entries), shownSession + 1)
            : QTraceI18n.f("graph.timeline.footer", VersionTimeline.stepCount(entries), nodes.size());
        // What a replay runs: of the session shown, or by default of everything since the last
        // stamp (the capture in progress is the last session here) — what the next stamp answers for.
        ReplaySkip.Summary replay = ReplaySkip.summary(shownSession != null
            ? ReplaySkip.steps(root.getAsJsonArray("sessions").get(shownSession).getAsJsonObject())
            : ReplaySkip.sinceLastStamp(root, null));
        if (replay.total() > 0)
            footer += "  ·  " + QTraceI18n.f(shownSession != null ? "graph.timeline.replay" : "graph.timeline.replay.since",
                replay.replayed(), replay.total());
        String sha = VersionTimeline.shortHash(root);
        timelineFooter.setText(sha.isEmpty() ? footer : footer + "  ·  sha " + sha);
        timelineList.scrollTo(0); // latest work first in view
    }

    private HBox stepRow(VersionTimeline.Entry e, Node n) {
        Circle dot = new Circle(4, Theme.web(TEXT_MUTED));

        Label cmd = new Label(e.command().isBlank() ? "—" : e.command());
        fill(cmd, Theme.web(TEXT_MAIN));
        cmd.setFont(Font.font("System", 12));

        HBox sub = new HBox(8);
        sub.setAlignment(Pos.CENTER_LEFT);
        if (!e.summary().isEmpty()) {
            Label s = new Label(e.summary());
            fill(s, Theme.web(TEXT_MUTED));
            s.setFont(Font.font(MONO, 10));
            sub.getChildren().add(s);
        }
        String flag = stepFlag(e);
        if (flag != null) {
            Label f = new Label(flag);
            fill(f, Theme.web(PEACH));
            f.setFont(Font.font("System", FontWeight.BOLD, 9));
            sub.getChildren().add(f);
        }
        VBox text = sub.getChildren().isEmpty() ? new VBox(cmd) : new VBox(1, cmd, sub);

        HBox row = timelineRow(dot, e.time(), text);
        if (flag != null) { text.setOpacity(0.55); dot.setOpacity(0.55); }
        decorateStepRow(row, text, e, n);
        return row;
    }

    /** − takes the instruction out of the replay, + puts it back; frozen once the session is stamped. */
    private Region skipButton(VersionTimeline.Entry e, Node n) {
        Button b = new Button(e.replaySkip() ? "+" : "−");
        b.setFocusTraversable(false);
        b.setMinSize(24, 22);
        b.setPrefSize(24, 22);
        b.setStyle("-fx-background-color: " + BG_SURFACE + "; -fx-text-fill: " + (e.replaySkip() ? GREEN : TEXT_SUB) + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-radius: 4; -fx-background-radius: 4;"
            + "-fx-font-weight: bold; -fx-padding: 0; -fx-cursor: hand;");
        StackPane box = new StackPane(b);   // a disabled control shows no tooltip: it goes on the wrapper
        if (n.stamped || n.covered) {
            b.setDisable(true);
            Tooltip.install(box, new Tooltip(QTraceI18n.t(n.stamped ? "graph.step.skip.locked" : "graph.step.skip.covered")));
        } else {
            b.setTooltip(new Tooltip(QTraceI18n.t(e.replaySkip() ? "graph.step.unskip.tip" : "graph.step.skip.tip")));
            b.setOnAction(ev -> toggleReplaySkip(e));
        }
        return box;
    }

    private HBox milestoneRow(VersionTimeline.Entry e, Node n) {
        if (n.packet) return packetRow(e, n);
        boolean stamped = e.kind() == VersionTimeline.Kind.STAMP;
        Circle dot = new Circle(7);
        if (stamped) {
            dot.setFill(nodeColor(n));
        } else {
            Theme.fill(dot, BG_BASE);
            Theme.stroke(dot, TEXT_MUTED);
            dot.setStrokeWidth(2);
            dot.getStrokeDashArray().setAll(3.0, 3.0);
        }

        Label head = new Label(QTraceI18n.t(stamped ? "graph.detail.stamped" : n.live ? "graph.live" : "graph.unstamped")
            + "  ·  #" + (n.index + 1) + " — " + title(n));
        fill(head, stamped ? nodeColor(n) : Theme.web(TEXT_MUTED));
        head.setFont(Font.font("System", FontWeight.BOLD, 12));

        List<String> parts = new ArrayList<>();
        if (stamped && n.validator != null) parts.add((n.signed ? "✓ " : "") + n.validator);
        else parts.add(n.contributor);
        if (stamped && n.confidence != null) parts.add(n.confidence);
        parts.add(dateShort(e.timestampIso()));
        Label sub = new Label(String.join("  ·  ", parts));
        fill(sub, Theme.web(stamped && n.signed ? GREEN : TEXT_SUB));
        sub.setFont(Font.font(MONO, 10));

        HBox row = timelineRow(dot, e.time(), new VBox(1, head, sub));
        row.setPadding(new Insets(8, 14, 8, 11));
        return row;
    }

    /** Rail cell (continuous vertical line + dot) · time · text. */
    protected HBox timelineRow(Circle dot, String time, VBox text) {
        Region line = new Region();
        line.setMinWidth(2);
        line.setMaxWidth(2);
        line.setMaxHeight(Double.MAX_VALUE);
        line.setStyle("-fx-background-color: " + BORDER + ";");
        StackPane rail = new StackPane(line, dot);
        rail.setMinWidth(24);
        rail.setPrefWidth(24);

        Label t = new Label(time);
        fill(t, Theme.web(TEXT_MUTED));
        t.setFont(Font.font(MONO, 11));
        t.setMinWidth(66);

        HBox row = new HBox(10, rail, t, text);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(4, 14, 4, 11));
        row.setFillHeight(true);
        row.setStyle(ROW_IDLE);
        row.setCursor(javafx.scene.Cursor.HAND);
        return row;
    }

    /**
     * Inside the timeline list, modena's label rule wins over setTextFill() (rows came out
     * grey) — an inline -fx-text-fill outranks every stylesheet.
     */
    protected static void fill(Label l, Color c) {
        l.setStyle("-fx-text-fill: " + toHex(c) + ";");
    }

    /**
     * One recycled timeline row. The row is rebuilt per item (only ~20 are ever on screen); the
     * cell itself stays transparent and borderless so the rail reads as one continuous line, and
     * its inline style replaces modena's blue selection with the peach bar.
     */
    public class TimelineCell extends ListCell<VersionTimeline.Entry> {
        private HBox row;

        TimelineCell() {
            setStyle("-fx-padding: 0; -fx-background-color: transparent;");
            selectedProperty().addListener((o, was, sel) -> applySelection());
        }

        /** The row the cell shows, or null when it is empty. */
        public HBox row() {
            return row;
        }
        @Override
        protected void updateItem(VersionTimeline.Entry e, boolean empty) {
            super.updateItem(e, empty);
            setText(null);
            if (empty || e == null || e.sessionIndex() >= nodes.size()) { row = null; setGraphic(null); return; }
            Node n = nodes.get(e.sessionIndex());
            row = e.kind() == VersionTimeline.Kind.STEP ? stepRow(e, n) : milestoneRow(e, n);
            applySelection();
            setGraphic(row);
        }

        /** The row's look as selected or not — after a row was styled for something else. */
        public void applySelection() {
            if (row != null) row.setStyle(isSelected() ? ROW_SELECTED : ROW_IDLE);
        }
    }

    private static String stepFlag(VersionTimeline.Entry e) {
        if (e.deleted())        return QTraceI18n.t("graph.step.deleted");
        if (e.replayExcluded()) return QTraceI18n.t("graph.step.excluded");
        if (e.replaySkip())     return QTraceI18n.t("graph.step.skipped");
        if (e.preTracking())    return QTraceI18n.t("graph.step.inherited");
        return null;
    }

    protected void showStepDetail(VersionTimeline.Entry e, Node n) {
        detailBox.getChildren().clear();
        detailBox.getChildren().add(sectionTitle(e.command().isBlank() ? "—" : e.command()));
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.step.time"),
            dateShort(e.timestampIso()) + (e.time().isEmpty() ? "" : "  (" + e.time() + ")")));
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.step.session"), "#" + (n.index + 1) + " — " + title(n)));
        if (e.source() == VersionTimeline.Source.WORKFLOW) {
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.step.scriptable"),
                QTraceI18n.t(e.scriptable() ? "graph.step.yes" : "graph.step.no")));
        } else {
            detailBox.getChildren().add(muted(QTraceI18n.t("graph.rec.captured")));
            for (var d : e.details().entrySet())
                detailBox.getChildren().add(kv(QTraceI18n.t(d.getKey()), d.getValue()));
        }
        String flag = stepFlag(e);
        if (e.replaySkip() && !e.deleted() && !e.replayExcluded())
            detailBox.getChildren().add(muted(QTraceI18n.f("graph.step.skipped.by",
                e.skip().by().isBlank() ? "?" : e.skip().by(), dateShort(e.skip().at()))));
        else if (flag != null) detailBox.getChildren().add(muted(flag));
        if (e.script() != null && !e.script().isBlank()) {
            detailBox.getChildren().add(sectionTitle(QTraceI18n.t("graph.step.script")));
            Label script = new Label(ellipsis(e.script(), 1200));
            script.setWrapText(true);
            Theme.text(script, TEXT_SUB);
            script.setFont(Font.font(MONO, 10));
            detailBox.getChildren().add(script);
        }
        addStepDetailActions(e, n);
    }

    /** A packet's row: its title and what it holds. */
    private HBox packetRow(VersionTimeline.Entry e, Node n) {
        Circle dot = new Circle(7, Theme.web(MAUVE));
        Label head = new Label("#" + (n.index + 1) + " — " + title(n));
        fill(head, Theme.web(MAUVE));
        head.setFont(Font.font("System", FontWeight.BOLD, 12));
        Label sub = new Label(QTraceI18n.f("graph.packet.count", n.steps)
            + (n.sideRecords > 0 ? "  ·  " + QTraceI18n.f("graph.packet.side", n.sideRecords) : ""));
        fill(sub, Theme.web(TEXT_SUB));
        sub.setFont(Font.font(MONO, 10));
        VBox text = new VBox(1, head, sub);

        HBox row = timelineRow(dot, "", text);
        row.setPadding(new Insets(8, 14, 8, 11));
        decoratePacketRow(row, text, e, n);
        return row;
    }

    /**
     * A packet: what its author wrote, then — set apart — what the stamp of the session it comes
     * from said. The author is the certificate holder.
     */
    private void showPacketDetail(Node n) {
        detailBox.getChildren().clear();
        detailBox.getChildren().add(sectionTitle("#" + (n.index + 1) + " — " + title(n)));
        addBadgeRow(n);
        detailBox.getChildren().add(muted(QTraceI18n.t("graph.packet.author")));
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.packet.holds"), QTraceI18n.f("graph.packet.count", n.steps)));
        if (n.sideRecords > 0)
            detailBox.getChildren().add(muted(QTraceI18n.f("graph.packet.side.hint", n.sideRecords)));

        if (n.packetNotes != null && !n.packetNotes.isBlank()) {
            detailBox.getChildren().add(sectionTitle(QTraceI18n.t("graph.detail.notes")));
            Label notes = new Label(n.packetNotes);
            notes.setWrapText(true);
            Theme.text(notes, TEXT_SUB);
            notes.setFont(Font.font("System", 11));
            detailBox.getChildren().add(notes);
        }

        detailBox.getChildren().add(sectionTitle(QTraceI18n.t("graph.packet.origin")));
        if (n.origin == null) {
            detailBox.getChildren().add(muted(QTraceI18n.t("graph.packet.origin.none")));
        } else {
            JsonObject o = n.origin;
            boolean stamped = o.has("stamped") && o.get("stamped").getAsBoolean();
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.validation"),
                QTraceI18n.t(stamped ? "graph.detail.stamped" : "graph.detail.unstamped")));
            originRow(o, "user", "graph.packet.origin.recorded");
            if (o.has("validator"))
                detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.validator"),
                    (o.has("signed") && o.get("signed").getAsBoolean() ? "✓ " : "") + str(o, "validator", "")));
            originRow(o, "confidence", "graph.detail.confidence");
            originRow(o, "classifier_fidelity", "graph.detail.fidelity");
            originRow(o, "scope", "graph.detail.scope");
            String date = str(o, "date", str(o, "exported_at", null));
            if (date != null) detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.date"), dateShort(date)));
            String hash = str(o, "image_hash", null);
            if (hash != null && hash.length() >= 12)
                detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.imagehash"), hash.substring(0, 12) + "…"));
            detailBox.getChildren().add(muted(QTraceI18n.t("graph.packet.origin.hint")));
        }

        addPacketDetailActions(n);
    }

    private void originRow(JsonObject origin, String field, String labelKey) {
        String v = str(origin, field, null);
        if (v != null && !v.isBlank()) detailBox.getChildren().add(kv(QTraceI18n.t(labelKey), v));
    }

    // ── Extension points ───────────────────────────────────────────────────────
    // What a window built on this one can change. By default: the window reads a record.

    /** The content shown for {@code file} (null: no file — only the open image's capture, if any). */
    protected JsonObject contentOf(File file) throws Exception {
        return file != null ? JsonParser.parseString(Files.readString(file.toPath())).getAsJsonObject() : new JsonObject();
    }

    /** After a file was loaded and shown. */
    protected void loaded() {}

    /** True while the window shows a content of its own, which neither the capture nor another image replaces. */
    protected boolean keepsItsOwnContent() { return false; }

    /** The open image's capture changed while {@link #keepsItsOwnContent()}. */
    protected void captureChanged() {}

    /** A node drawn as selected, besides the one clicked. */
    protected boolean highlighted(Node n) { return false; }

    /** A click on the graph ({@code hit}: the node under it, or null); true when it was handled here. */
    protected boolean onCanvasClick(Node hit, javafx.scene.input.MouseEvent e) { return false; }

    /** True when the detail panel follows something else than the selected row. */
    protected boolean ownsSelection() { return false; }

    /** The rows the list shows, from every row of the content and the session clicked (null: all). */
    protected List<VersionTimeline.Entry> rowsFor(List<VersionTimeline.Entry> all, Integer session) {
        return VersionTimeline.shown(all, session);
    }

    /** Writes the line under the list itself; false leaves it to the window. */
    protected boolean writeFooter(List<VersionTimeline.Entry> rows) { return false; }

    /** A list cell was created. */
    protected void cellCreated(TimelineCell cell) {}

    /** What a step's row carries at its ends; by default the −/+ of the replay, when there is an open image. */
    protected void decorateStepRow(HBox row, VBox text, VersionTimeline.Entry e, Node n) {
        if (host != null && e.replayable()) {
            HBox.setHgrow(text, Priority.ALWAYS);
            row.getChildren().add(skipButton(e, n));
        }
    }

    /** What a packet's row carries at its ends. */
    protected void decoratePacketRow(HBox row, VBox text, VersionTimeline.Entry e, Node n) {}

    /** Under a step's detail. */
    protected void addStepDetailActions(VersionTimeline.Entry e, Node n) {}

    /** Under a packet's detail. */
    protected void addPacketDetailActions(Node n) {}

    /** Before the Open chooser shows (its first filters, its folder). */
    protected void prepareChooser(FileChooser fc) {}

    /** False keeps the window as it is (another file is not opened, the window stays). */
    protected boolean mayLeave() { return true; }

    /** The content shown is about to be replaced by another file. */
    protected void left() {}

    // ── Detail panel ───────────────────────────────────────────────────────────

    protected void showEmptyDetail() {
        detailBox.getChildren().setAll(
            sectionTitle(QTraceI18n.t("graph.detail.title")),
            muted(QTraceI18n.t("graph.detail.hint")));
    }

    protected void showDetail(Node n) {
        if (n.packet) { showPacketDetail(n); return; }
        detailBox.getChildren().clear();
        detailBox.getChildren().add(sectionTitle("#" + (n.index + 1) + " — " + title(n)));
        addPicture(n);

        addBadgeRow(n);
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.validation"),
            QTraceI18n.t(n.stamped ? "graph.detail.stamped" : n.live ? "graph.detail.live"
                : n.covered ? "graph.detail.covered" : "graph.detail.unstamped")));
        if (n.validator != null)
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.validator"),
                (n.signed ? "✓ " : "") + n.validator));
        if (n.confidence != null)
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.confidence"), n.confidence));
        if (n.fidelity != null)
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.fidelity"), n.fidelity));
        if (n.scope != null && !n.scope.isBlank())
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.scope"), n.scope));
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.branch"), n.branch));
        detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.date"), dateShort(n.exportedAt)));
        if (n.imageHashShort != null)
            detailBox.getChildren().add(kv(QTraceI18n.t("graph.detail.imagehash"), n.imageHashShort));

        // "Who did what" — categorized actions of this commit's contributor.
        detailBox.getChildren().add(sectionTitle(QTraceI18n.t("graph.detail.actions")));
        boolean any = false;
        if (n.contributions != null && n.contributions.has("actions")
                && n.contributions.get("actions").isJsonObject()) {
            JsonObject acts = n.contributions.getAsJsonObject("actions");
            for (String k : acts.keySet()) {
                detailBox.getChildren().add(bullet(k + "  ×" + acts.get(k).getAsInt()));
                any = true;
            }
        }
        if (!any) detailBox.getChildren().add(muted(QTraceI18n.t("graph.detail.noactions")));

        if (n.preTracking > 0)
            detailBox.getChildren().add(muted(QTraceI18n.t("graph.detail.inherited")
                + " : " + n.preTracking));

        if (n.notes != null && !n.notes.isBlank()) {
            detailBox.getChildren().add(sectionTitle(QTraceI18n.t("graph.detail.notes")));
            Label notes = new Label(n.notes);
            notes.setWrapText(true);
            Theme.text(notes, TEXT_SUB);
            notes.setFont(Font.font("System", 11));
            detailBox.getChildren().add(notes);
        }
    }

    /** The image as the validator saw it at this stamp. Nothing for a session that was never stamped. */
    private void addPicture(Node n) {
        if (!pictured(n)) return;
        List<StampPictures.Slide> slides = new ArrayList<>();
        int at = 0;
        for (Node s : nodes) {
            if (!pictured(s)) continue;
            if (s == n) at = slides.size();
            String who = s.validator != null ? (s.signed ? "✓ " : "") + s.validator : s.contributor;
            slides.add(new StampPictures.Slide(s.index, title(s), who + "  ·  " + dateShort(s.exportedAt), s.picture));
        }
        detailBox.getChildren().add(pictures.panel(slides, at));
    }

    private static boolean pictured(Node n) { return n.stamped && !n.live && !n.packet; }

    private void addBadgeRow(Node n) {
        Label badge = new Label(initials(n.contributor));
        badge.setMinSize(26, 26);
        badge.setAlignment(Pos.CENTER);
        Color c = contributorColor(n.contributor);
        badge.setStyle("-fx-background-radius: 13; -fx-background-color: " + toHex(c) + ";"
            + "-fx-text-fill: " + BG_BASE + "; -fx-font-weight: bold; -fx-font-size: 10;");
        Label name = new Label(n.contributor);
        Theme.text(name, TEXT_MAIN);
        name.setFont(Font.font("System", FontWeight.BOLD, 12));
        HBox row = new HBox(8, badge, name);
        row.setAlignment(Pos.CENTER_LEFT);
        detailBox.getChildren().add(row);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────--

    private Node nodeAt(double x, double y) {
        for (Node n : nodes) {
            if (Math.abs(x - n.cx) <= NODE_W / 2 && Math.abs(y - n.cy) <= NODE_H / 2) return n;
        }
        return null;
    }

    protected static String title(Node n) {
        // Commit title is the stamp notes, never the scope.
        if (n.notes != null && !n.notes.isBlank()) return n.notes;
        return "Session #" + (n.index + 1);
    }

    private Color nodeColor(Node n) {
        if ("COMPROMISED".equalsIgnoreCase(n.fidelity)) return Theme.web(RED);
        if ("DEGRADED".equalsIgnoreCase(n.fidelity))    return Theme.web(PEACH);
        if (n.confidence == null)                       return Theme.web(TEXT_MUTED);
        return switch (n.confidence.toLowerCase()) {
            case "high"   -> Theme.web(GREEN);
            case "medium" -> Theme.web(PEACH);
            case "low"    -> Theme.web(RED);
            default        -> Theme.web(BLUE);
        };
    }

    private static Color contributorColor(String name) {
        if (name == null || name.isBlank()) return Theme.web("-qt-text-muted");
        double hue = Math.abs(name.hashCode()) % 360;
        return Color.hsb(hue, 0.55, 0.85);
    }

    private static String initials(String name) {
        if (name == null || name.isBlank()) return "?";
        String[] parts = name.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        sb.append(Character.toUpperCase(parts[0].charAt(0)));
        if (parts.length > 1) sb.append(Character.toUpperCase(parts[parts.length - 1].charAt(0)));
        return sb.toString();
    }

    /** "yyyy-MM-dd HH:mm" in local time — same clock as the timeline's HH:mm:ss column. */
    protected static String dateShort(String iso) {
        if (iso == null || iso.length() < 16) return iso == null ? "" : iso;
        try {
            return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .format(java.time.Instant.parse(iso).atZone(ZoneId.systemDefault()));
        } catch (Exception e) {
            return iso.substring(0, 10) + " " + iso.substring(11, 16);
        }
    }

    protected static String ellipsis(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    protected static String str(JsonObject o, String key, String def) {
        return (o.has(key) && !o.get(key).isJsonNull()) ? o.get(key).getAsString() : def;
    }

    private static String toHex(Color c) {
        return String.format("#%02X%02X%02X",
            (int) (c.getRed() * 255), (int) (c.getGreen() * 255), (int) (c.getBlue() * 255));
    }

    protected Label sectionTitle(String t) {
        Label l = new Label(t);
        Theme.text(l, BLUE);
        l.setFont(Font.font("System", FontWeight.BOLD, 12));
        l.setPadding(new Insets(8, 0, 2, 0));
        return l;
    }

    protected Label kv(String k, String v) {
        Label l = new Label(k + " : " + v);
        Theme.text(l, TEXT_SUB);
        l.setFont(Font.font("System", 11));
        l.setWrapText(true);
        return l;
    }

    protected Label bullet(String s) {
        Label l = new Label("• " + s);
        Theme.text(l, TEXT_MAIN);
        l.setFont(Font.font("System", 11));
        return l;
    }

    protected Label muted(String s) {
        Label l = new Label(s);
        Theme.text(l, TEXT_MUTED);
        l.setFont(Font.font("System", 11));
        l.setWrapText(true);
        return l;
    }

    protected void styleButton(Button b) {
        b.setStyle("-fx-background-color: " + BG_SURFACE + "; -fx-text-fill: " + TEXT_MAIN + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-radius: 4; -fx-background-radius: 4;"
            + "-fx-cursor: hand; -fx-padding: 4 10 4 10;");
    }
}
