package com.winlator.wc3;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class JassSetupEditorTest {
    private static final String SCRIPT = "function config takes nothing returns nothing\n"
        + "    call InitCustomPlayerSlots()\n    call InitGenericPlayerSlots()\nendfunction\n"
        + "function main takes nothing returns nothing\n    local integer n = 0\n"
        + "    call InitBlizzard()\n    call MeleeInitialization()\nendfunction\n";
    private MapMetadata metadata() throws Exception {
        File file = File.createTempFile("jass-setup", ".w3m");
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("icecrown.w3m")) {
            Files.copy(in, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (MpqArchive mpq = new MpqArchive(file)) {
                return W3iParser.parse(mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
            }
        } finally { file.delete(); }
    }
    private MapGameSettings settings(MapMetadata m) {
        MapGameSettings s = MapGameSettings.defaults(m);
        s.enabled = true;
        for (MapGameSettings.Slot p : s.slots) {
            p.controller = p.id == 0 ? "human" : p.id < 3 ? "computer" : "closed";
            p.team = p.id < 2 ? 0 : 1;
            p.race = p.id % 4 + 1;
        }
        s.visibility = "visible";
        return s;
    }
    private String patch(String text, MapMetadata m, MapGameSettings s) throws Exception {
        return new String(JassSetupEditor.apply(text.getBytes(StandardCharsets.ISO_8859_1), s, m), StandardCharsets.ISO_8859_1);
    }
    @Test public void hooksOverrideConfigAndBracketMainAfterLocals() throws Exception {
        MapMetadata m = metadata();
        String out = patch(SCRIPT, m, settings(m));
        assertTrue(out.indexOf("function WlSetup_Config") < out.indexOf("function config"));
        assertTrue(out.contains("call InitGenericPlayerSlots()\n\n    call WlSetup_Config()\nendfunction"));
        assertTrue(out.contains("local integer n = 0\n    call WlSetup_Runtime()\n    call InitBlizzard()"));
        assertTrue(out.contains("call MeleeInitialization()\n\n    call WlSetup_Runtime()\nendfunction"));
    }
    @Test public void writesActivePlayersClosedSlotsRacesAndSymmetricAlliances() throws Exception {
        MapMetadata m = metadata(); String out = patch(SCRIPT, m, settings(m));
        for (String expected : new String[]{"SetPlayers(3)", "SetTeams(2)",
            "SetPlayerController(Player(0), MAP_CONTROL_USER)",
            "SetPlayerController(Player(1), MAP_CONTROL_COMPUTER)",
            "SetPlayerController(Player(2), MAP_CONTROL_COMPUTER)",
            "SetPlayerController(Player(3), MAP_CONTROL_NONE)",
            "SetPlayerSlotAvailable(Player(3), MAP_CONTROL_NONE)",
            "SetPlayerRacePreference(Player(2), RACE_PREF_UNDEAD)",
            "SetPlayerAlliance(Player(0), Player(1), ALLIANCE_PASSIVE, true)",
            "SetPlayerAlliance(Player(1), Player(0), ALLIANCE_PASSIVE, true)",
            "SetPlayerAlliance(Player(0), Player(2), ALLIANCE_PASSIVE, false)",
            "SetPlayerAlliance(Player(2), Player(3), ALLIANCE_PASSIVE, false)",
            "SetPlayerAlliance(Player(0), Player(1), ALLIANCE_SHARED_CONTROL, false)"}) assertTrue(expected, out.contains(expected));
    }
    @Test public void visibilityModesApplyBothFogSwitches() throws Exception {
        MapMetadata m = metadata(); MapGameSettings s = settings(m);
        for (String mode : new String[]{"visible", "explored", "default", "hidden"}) {
            s.visibility = mode; String out = patch(SCRIPT, m, s);
            assertTrue(mode, out.contains("FogEnable(" + !mode.equals("visible") + ")"));
            assertTrue(mode, out.contains("FogMaskEnable(" + !(mode.equals("visible") || mode.equals("explored")) + ")"));
        }
    }
    @Test public void appliesSharedControlHandicapColorAndRandomRaces() throws Exception {
        MapMetadata m = metadata(); MapGameSettings s = settings(m);
        s.sharedControl = true; s.randomRaces = true;
        s.slots.get(0).color = 1; s.slots.get(1).color = 0; s.slots.get(1).handicap = 70;
        String out = patch(SCRIPT, m, s);
        assertTrue(out.contains("SetPlayerAlliance(Player(0), Player(1), ALLIANCE_SHARED_CONTROL, true)"));
        assertTrue(out.contains("SetPlayerAlliance(Player(0), Player(2), ALLIANCE_SHARED_CONTROL, false)"));
        assertTrue(out.contains("SetPlayerHandicap(Player(1), 0.70)"));
        assertTrue(out.contains("SetPlayerColor(Player(0), ConvertPlayerColor(1))"));
        assertTrue(out.contains("SetPlayerRacePreference(Player(1), RACE_PREF_RANDOM)"));
    }
    @Test public void openSlotsDoNotEnterSinglePlayerGame() throws Exception {
        MapMetadata m = metadata(); MapGameSettings s = settings(m); s.slots.get(2).controller = "open";
        String out = patch(SCRIPT, m, s);
        assertTrue(out.contains("SetPlayers(2)"));
        assertTrue(out.contains("SetPlayerController(Player(2), MAP_CONTROL_NONE)"));
    }
    @Test public void ignoresCommentAndStringTokensAndPreservesLegacyBytes() throws Exception {
        MapMetadata m = metadata();
        String prefix = "// function main takes nothing returns nothing\r\n"
            + "function text takes nothing returns nothing\n"
            + "call BJDebugMsg(\"function config takes nothing returns nothing WlSetup_ \\n é\")\nendfunction\n";
        String out = patch(prefix + SCRIPT, m, settings(m));
        assertTrue(out.startsWith(prefix));
    }
    @Test public void supportsMainBeforeConfig() throws Exception {
        MapMetadata m = metadata(); int at = SCRIPT.indexOf("function main");
        String out = patch(SCRIPT.substring(at) + SCRIPT.substring(0,at), m, settings(m));
        assertTrue(out.indexOf("function WlSetup_Config") < out.indexOf("function main"));
    }
    @Test public void rejectsUnsafeEntrypointsAndAlreadyPatchedScripts() throws Exception {
        MapMetadata m = metadata(); MapGameSettings s = settings(m);
        for (String bad : new String[]{SCRIPT.replace("function config", "function other"),
            SCRIPT + "function config takes nothing returns nothing\nendfunction\n",
            SCRIPT.replace("call InitBlizzard()", "return"),
            SCRIPT.replace("call InitGenericPlayerSlots()", "return"),
            SCRIPT.replace("call InitBlizzard()", "function nested takes nothing returns nothing"),
            SCRIPT + "function WlSetup_Config takes nothing returns nothing\nendfunction\n",
            SCRIPT + "call BJDebugMsg(\"unterminated"}) {
            try { patch(bad, m, s); fail("unsafe script accepted"); } catch (IOException expected) { }
        }
    }
    @Test public void rejectsNullOversizedOrNonMeleeInput() throws Exception {
        MapMetadata m = metadata(); MapGameSettings s = settings(m);
        for (byte[] bad : new byte[][]{null, new byte[JassSetupEditor.MAX_SCRIPT_BYTES + 1]}) {
            try { JassSetupEditor.apply(bad, s, m); fail(); } catch(IOException expected) { }
        }
        MapMetadata custom = W3iParser.parse(MapFormatFixtures.w3i(18, "custom", 4, 2));
        try { patch(SCRIPT, custom, MapGameSettings.defaults(custom)); fail(); } catch(IOException expected) { }
    }
}
