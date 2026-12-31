package io.qtrace;

import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Several layers (mini-panel + mini-player) share one wrapper around the viewers. */
class ViewerOverlayTest {

    @Test
    void twoLayersShareOneWrapperAndTheLastUndockRestoresTheViewers() {
        Region viewers = new Region();
        Pane host = new Pane(viewers);
        Pane first = new Pane(), second = new Pane();

        ViewerOverlay a = ViewerOverlay.dockOn(viewers, first);
        ViewerOverlay b = ViewerOverlay.dockOn(viewers, second);

        assertNotNull(a);
        assertNotNull(b, "a second layer must dock while the first one is there");
        assertEquals(1, host.getChildren().size());
        StackPane wrapper = assertInstanceOf(StackPane.class, host.getChildren().get(0));
        assertEquals(java.util.List.of(viewers, first, second), wrapper.getChildren());

        a.undock();
        assertSame(wrapper, host.getChildren().get(0), "still wrapped while a layer remains");
        assertEquals(java.util.List.of(viewers, second), wrapper.getChildren());

        b.undock();
        assertEquals(java.util.List.of(viewers), host.getChildren());

        a.undock(); // idempotent
        b.undock();
        assertEquals(java.util.List.of(viewers), host.getChildren());
    }

    @Test
    void docksAgainAfterEverythingWasUndocked() {
        Region viewers = new Region();
        Pane host = new Pane(viewers);

        ViewerOverlay.dockOn(viewers, new Pane()).undock();
        Pane layer = new Pane();
        ViewerOverlay again = ViewerOverlay.dockOn(viewers, layer);

        assertNotNull(again);
        StackPane wrapper = assertInstanceOf(StackPane.class, host.getChildren().get(0));
        assertEquals(java.util.List.of(viewers, layer), wrapper.getChildren());
        again.undock();
        assertEquals(java.util.List.of(viewers), host.getChildren());
    }

    /** Another extension (qPlume, PathCore) laying its own wrapper the same way, by replacing the node in its parent. */
    private static StackPane otherExtensionDocks(Region viewers, Pane layer) {
        Pane parent = (Pane) viewers.getParent();
        int i = parent.getChildren().indexOf(viewers);
        StackPane w = new StackPane();
        parent.getChildren().set(i, w);
        w.getChildren().addAll(viewers, layer);
        return w;
    }

    @Test
    void undockingLeavesTheWrapperOfAnExtensionDockedInsideIt() {
        Region viewers = new Region();
        Pane host = new Pane(viewers);
        Pane mine = new Pane(), theirs = new Pane();

        ViewerOverlay a = ViewerOverlay.dockOn(viewers, mine);
        StackPane other = otherExtensionDocks(viewers, theirs);   // laid later: inside qTrace's wrapper
        a.undock();

        assertEquals(java.util.List.of(other), host.getChildren(), "the other extension's wrapper takes qTrace's place");
        assertEquals(java.util.List.of(viewers, theirs), other.getChildren(), "with the viewers and its panel still in it");
    }

    @Test
    void undockingInsideAnotherExtensionsWrapperLeavesIt() {
        Region viewers = new Region();
        Pane host = new Pane(viewers);
        Pane theirs = new Pane(), mine = new Pane();

        StackPane other = otherExtensionDocks(viewers, theirs);   // laid first
        ViewerOverlay a = ViewerOverlay.dockOn(viewers, mine);    // qTrace's wrapper inside it
        a.undock();

        assertEquals(java.util.List.of(other), host.getChildren());
        assertEquals(java.util.List.of(viewers, theirs), other.getChildren(), "the viewers back in the other wrapper, its panel up");
    }

    @Test
    void docksAgainWhenAnotherExtensionTookTheViewersOut() {
        Region viewers = new Region();
        Pane host = new Pane(viewers);
        ViewerOverlay a = ViewerOverlay.dockOn(viewers, new Pane());
        host.getChildren().set(0, viewers);   // an extension putting the viewers back where it found them

        Pane layer = new Pane();
        ViewerOverlay b = ViewerOverlay.dockOn(viewers, layer);
        StackPane wrapper = assertInstanceOf(StackPane.class, host.getChildren().get(0));
        assertEquals(java.util.List.of(viewers, layer), wrapper.getChildren());
        a.undock();   // the stale handle changes nothing
        assertEquals(java.util.List.of(viewers, layer), wrapper.getChildren());
        b.undock();
        assertEquals(java.util.List.of(viewers), host.getChildren());
    }

    @Test
    void unknownLayoutGivesNull() {
        assertNull(ViewerOverlay.dockOn(new Region(), new Pane())); // viewers with no parent
    }
}
