package com.winlator.wc3;
import java.io.File;
import org.junit.Test;
import static org.junit.Assert.*;
public class MapLaunchPathTest {
    @Test public void originalMapUsesGameRootRelativePath() {
        MapScanner.GameMap map = new MapScanner.GameMap(new File("map.w3m"),
            "map.w3m", "map", ".w3m", "", MapScanner.Source.MAPS);
        assertEquals("Maps\\map.w3m", map.toLoadFileArg());
        assertEquals("-loadfile \"Maps\\map.w3m\"", map.toExecArgs());
        assertEquals("map.w3m", map.relativePath);
    }
    @Test public void nestedAndGeneratedMapsKeepTheirFullPathAndQuotes() {
        assertEquals("-loadfile \"Maps\\Download\\My Map.w3x\"",
            MapScanner.mapExecArgs("Download\\My Map.w3x"));
        String path = MapSetupPatcher.relativePath(new File("(10)DustwallowKeys (方案).w3m"));
        assertEquals("-loadfile \"Maps\\WinlatorSetup\\(10)DustwallowKeys (方案).w3m\"",
            MapScanner.mapExecArgs(path));
        assertTrue(MapSetupPatcher.isPatchPath(path));
    }
}
