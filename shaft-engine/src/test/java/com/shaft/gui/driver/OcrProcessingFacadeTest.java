package com.shaft.gui.driver;

import com.shaft.gui.ocr.OcrOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class OcrProcessingFacadeTest {

    @Test
    void recognizeRejectsEmptyBytes() {
        assertThrows(IllegalArgumentException.class,
                () -> OcrProcessingFacade.recognize(new byte[0], OcrOptions.defaults()));
    }
}
