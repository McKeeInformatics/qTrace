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

import io.qtrace.QTraceI18n;
import io.qtrace.Theme;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The pictures of a record's stamps on screen: the one of the selected stamp in the detail panel,
 * and the enlarged view that goes from one stamp to the next - the annotations, version by version.
 * Files are read and checked ({@link StampPicture}) off the FX thread; every method is called on it.
 */
final class StampPictures {

    /** A stamp as the enlarged view shows it. {@code picture} null: the stamp left none. */
    record Slide(int index, String title, String subtitle, StampPicture picture) {}

    private static final int KEPT = 24;
    private static final ExecutorService READER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "qtrace-stamp-pictures");
        t.setDaemon(true);
        return t;
    });

    /** Pictures already read and checked: the panel is rebuilt at every captured step, it must not blink. */
    private final Map<String, Image> known = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Image> e) { return size() > KEPT; }
    };

    /** A stamp's picture in the graph. {@code read} false: not known yet; read with no image: the stamp has none to show. */
    record Thumb(Image image, boolean read) {}

    private static final Thumb UNREAD = new Thumb(null, false), NONE = new Thumb(null, true);
    private static final double THUMB_PX = 240;   // twice the frame, for a dense screen

    /** Every stamp's small picture, kept while the record is shown: the graph draws them all at each redraw. */
    private final Map<StampPicture, Thumb> thumbs = new HashMap<>();

    private File record;
    private Viewer viewer;

    /** The record whose stamps are shown. Another one: the enlarged view of the previous one closes. */
    void record(File qtraceFile) {
        if (java.util.Objects.equals(record, qtraceFile)) return;
        record = qtraceFile;
        known.clear();
        thumbs.clear();
        if (viewer != null) viewer.stage.close();
    }

    /** The picture of {@code slides.get(at)}, as wide as the panel; a click enlarges it. */
    Region panel(List<Slide> slides, int at) {
        StackPane box = new StackPane();
        box.setId("graph-stamp-picture");
        box.setPadding(new Insets(2, 0, 6, 0));
        box.setMinWidth(0);
        ImageView view = new ImageView();
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setManaged(false);
        Label none = none();
        StackPane.setAlignment(none, Pos.CENTER_LEFT);
        load(slides.get(at).picture(), image -> {
            if (image == null) {
                box.getChildren().setAll(none);
                return;
            }
            // Its own size at most: a 480 px picture stretched further shows nothing more.
            view.setManaged(true);
            view.setImage(image);
            view.fitWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                () -> Math.max(1, Math.min(image.getWidth(), box.getWidth())), box.widthProperty()));
            view.setCursor(Cursor.HAND);
            Tooltip.install(view, new Tooltip(text("graph.picture.enlarge", "Click to enlarge and compare the stamps",
                "Cliquez pour agrandir et comparer les stamps")));
            view.setOnMouseClicked(e -> enlarge(slides, at, box.getScene() != null ? box.getScene().getWindow() : null));
            box.getChildren().setAll(view);
        });
        return box;
    }

    /** The small picture of a stamp, as far as it is known now; {@code whenRead} runs once if it had to be read. */
    Thumb thumb(StampPicture p, Runnable whenRead) {
        File from = record;
        if (p == null || from == null) return NONE;
        Thumb had = thumbs.putIfAbsent(p, UNREAD);
        if (had != null) return had;   // known, or on its way
        READER.execute(() -> {
            byte[] bytes = p.read(from);
            Image image = bytes == null ? null : new Image(new ByteArrayInputStream(bytes), THUMB_PX, 0, true, true);
            Thumb read = image == null || image.isError() ? NONE : new Thumb(image, true);
            Platform.runLater(() -> {
                if (!from.equals(record)) return;   // another record is shown meanwhile
                thumbs.put(p, read);
                whenRead.run();
            });
        });
        return UNREAD;
    }

    void enlarge(List<Slide> slides, int at, Window owner) {
        if (viewer == null) viewer = new Viewer(owner);
        viewer.show(slides, at);
    }

    /** {@code then} gets the checked picture, or null; at once when it is known, else once it is read. */
    private void load(StampPicture p, Consumer<Image> then) {
        File from = record;
        if (p == null || from == null) { then.accept(null); return; }
        String key = p.fileName() + "|" + p.sha256();
        Image had = known.get(key);
        if (had != null) { then.accept(had); return; }
        READER.execute(() -> {
            byte[] bytes = p.read(from);
            Image image = bytes == null ? null : new Image(new ByteArrayInputStream(bytes));
            boolean ok = image != null && !image.isError();
            Platform.runLater(() -> {
                if (ok && from.equals(record)) known.put(key, image);
                then.accept(ok ? image : null);
            });
        });
    }

    private static Label none() {
        Label l = new Label(text("graph.picture.none", "No image kept for this stamp", "Aucune image conservée pour ce stamp"));
        l.setId("graph-stamp-picture-none");
        Theme.text(l, QTraceCommitGraph.TEXT_MUTED);
        l.setFont(Font.font("System", 11));
        l.setWrapText(true);
        return l;
    }

    /** Core's text for {@code key}; the words given here on a Core published before it had them. */
    static String text(String key, String english, String french) {
        String t = QTraceI18n.t(key);
        if (!key.equals(t)) return t;
        return "fr".equals(Locale.getDefault().getLanguage()) ? french : english;
    }

    /** The enlarged view: one stamp at a time, the arrows of the keyboard or its two buttons to go to the next. */
    private final class Viewer {
        final Stage stage = new Stage();
        private final StackPane centre = new StackPane();
        private final ImageView view = new ImageView();
        private final Label title = new Label(), subtitle = new Label(), place = new Label();
        private final Button previous = button("←  " + text("graph.picture.previous", "Previous stamp", "Stamp précédent"), -1);
        private final Button next = button(text("graph.picture.next", "Next stamp", "Stamp suivant") + "  →", 1);
        private List<Slide> slides = List.of();
        private int at;

        Viewer(Window owner) {
            if (owner != null) stage.initOwner(owner);
            stage.setTitle(text("graph.picture.window", "Stamp images", "Images des stamps"));
            title.setId("stamp-picture-title");
            title.setFont(Font.font("System", FontWeight.BOLD, 14));
            Theme.text(title, QTraceCommitGraph.TEXT_MAIN);
            subtitle.setId("stamp-picture-subtitle");
            subtitle.setFont(Font.font("System", 12));
            Theme.text(subtitle, QTraceCommitGraph.TEXT_SUB);
            place.setFont(Font.font("System", 12));
            Theme.text(place, QTraceCommitGraph.TEXT_MUTED);

            VBox top = new VBox(2, title, subtitle);
            top.setPadding(new Insets(12, 16, 10, 16));
            top.setStyle("-fx-background-color: " + QTraceCommitGraph.BG_CARD + ";");

            view.setPreserveRatio(true);
            view.setSmooth(true);
            view.fitWidthProperty().bind(centre.widthProperty().subtract(32));
            view.fitHeightProperty().bind(centre.heightProperty().subtract(32));
            centre.setMinSize(0, 0);
            centre.setId("stamp-picture-centre");

            Region left = new Region(), right = new Region();
            HBox.setHgrow(left, Priority.ALWAYS);
            HBox.setHgrow(right, Priority.ALWAYS);
            previous.setId("stamp-picture-previous");
            next.setId("stamp-picture-next");
            previous.setMinWidth(150);
            next.setMinWidth(150);
            HBox bar = new HBox(8, previous, left, place, right, next);
            bar.setAlignment(Pos.CENTER);
            bar.setPadding(new Insets(10, 16, 12, 16));
            bar.setStyle("-fx-background-color: " + QTraceCommitGraph.BG_SURFACE + ";");

            BorderPane root = new BorderPane(centre, top, null, bar, null);
            root.setStyle("-fx-background-color: " + QTraceCommitGraph.BG_BASE + ";");
            Scene scene = new Scene(root, 720, 820);
            // Before the buttons see them: an arrow would only move the focus between the two.
            scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                if (e.getCode() == KeyCode.LEFT) go(-1);
                else if (e.getCode() == KeyCode.RIGHT) go(1);
                else if (e.getCode() == KeyCode.ESCAPE) stage.close();
                else return;
                e.consume();
            });
            stage.setScene(scene);
            stage.setMinWidth(460);
            stage.setMinHeight(480);
        }

        private Button button(String text, int step) {
            Button b = new Button(text);
            b.setStyle("-fx-background-color: " + QTraceCommitGraph.BG_CARD + "; -fx-text-fill: " + QTraceCommitGraph.TEXT_MAIN + ";"
                + "-fx-border-color: " + QTraceCommitGraph.BORDER + "; -fx-border-radius: 4; -fx-background-radius: 4;"
                + "-fx-cursor: hand; -fx-padding: 5 12 5 12;");
            b.setOnAction(e -> go(step));
            return b;
        }

        void show(List<Slide> slides, int at) {
            this.slides = List.copyOf(slides);
            this.at = at;
            render();
            stage.show();
            stage.toFront();
        }

        private void go(int step) {
            int to = at + step;
            if (to < 0 || to >= slides.size()) return;
            at = to;
            render();
        }

        private void render() {
            Slide s = slides.get(at);
            title.setText("#" + (s.index() + 1) + " — " + s.title());
            subtitle.setText(s.subtitle());
            place.setText((at + 1) + " / " + slides.size());
            previous.setDisable(at == 0);
            next.setDisable(at == slides.size() - 1);
            load(s.picture(), image -> {
                if (slides.get(at) != s) return;   // gone to another stamp meanwhile
                view.setImage(image);
                centre.getChildren().setAll(image != null ? view : none());
            });
        }
    }
}
