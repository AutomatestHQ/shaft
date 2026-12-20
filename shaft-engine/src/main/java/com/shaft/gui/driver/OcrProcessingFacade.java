package com.shaft.gui.driver;

import com.shaft.gui.internal.ocr.OcrProcessingActions;
import com.shaft.gui.ocr.OcrOptions;
import com.shaft.gui.ocr.OcrResult;

/**
 * Public facade over {@link OcrProcessingActions} for downstream modules such as {@code shaft-mcp}
 * so they never import {@code com.shaft.gui.internal.ocr..}.
 */
public final class OcrProcessingFacade {
    private OcrProcessingFacade() {
        throw new IllegalStateException("Utility class");
    }

    /** Runs the registered in-process {@code OcrProcessingProvider} over image bytes. */
    public static OcrResult recognize(byte[] image, OcrOptions options) {
        return OcrProcessingActions.recognize(image, options);
    }
}
