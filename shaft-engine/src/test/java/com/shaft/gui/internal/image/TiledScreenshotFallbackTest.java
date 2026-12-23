package com.shaft.gui.internal.image;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

public class TiledScreenshotFallbackTest {
    @Test
    public void tilesTallDocumentsUnder8192PxAndPreservesExceptionStacks() {
        List<TiledScreenshotFallback.ClipTile> tiles = TiledScreenshotFallback.planTiles(1280, 20_000);
        Assert.assertEquals(tiles.size(), 3);
        Assert.assertEquals(tiles.get(0), new TiledScreenshotFallback.ClipTile(0, 0, 1280, 8192));
        Assert.assertEquals(tiles.get(1), new TiledScreenshotFallback.ClipTile(0, 8192, 1280, 8192));
        Assert.assertEquals(tiles.get(2), new TiledScreenshotFallback.ClipTile(0, 16384, 1280, 3616));
        Assert.assertTrue(tiles.stream().allMatch(t -> t.height() <= TiledScreenshotFallback.MAX_TILE_HEIGHT_PX));

        String formatted = TiledScreenshotFallback.formatExceptionDetails(
                "Uncaught", "TypeError: Cannot read properties of null\n    at render (app.js:42:7)");
        Assert.assertTrue(formatted.startsWith("TypeError:"));
        Assert.assertFalse(formatted.equals("Uncaught"));
    }
}
