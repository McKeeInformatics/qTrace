package io.qtrace;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The classifier names a script refers to, the dependencies a Run records: Groovy quotes them either way. */
class ClassifierNamesInScriptTest {

    @Test
    void doubleQuotedNamesAreFound() {
        assertEquals(List.of("spots"), ActionLogger.quotedNames("addPixelClassifierMeasurements(\"spots\", \"spots\")"));
    }

    @Test
    void singleQuotedNamesAreFoundToo() {
        assertEquals(List.of("spots", "Tumor v2"), ActionLogger.quotedNames("addPixelClassifierMeasurements('spots', 'spots')\nload('Tumor v2')"));
    }

    @Test
    void whatCannotBeAFileNameIsLeftOut() {
        assertEquals(List.of(), ActionLogger.quotedNames("load('a/b')\nload(\"${x}\")\nload('a:b')"));
    }
}
