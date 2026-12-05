package com.winlator.wc3;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Parses the metadata portion (through forces) of classic RoC/TFT W3I files. */
public final class W3iParser {
    public static final int MAX_W3I_BYTES = 4 * 1024 * 1024;
    public static final int MAX_WTS_BYTES = 2 * 1024 * 1024;
    private static final int MAX_STRING_BYTES = 65536;
    private static final int MAX_PLAYERS = 32;
    private static final int MAX_WTS_ENTRIES = 8192;

    private W3iParser() {}

    public static MapMetadata parse(byte[] w3i) throws IOException {
        return parse(w3i, null);
    }

    /** Missing WTS references remain visible as TRIGSTR_n, rather than disappearing. */
    public static MapMetadata parse(byte[] w3i, byte[] wts) throws IOException {
        if (w3i == null || w3i.length > MAX_W3I_BYTES) throw new IOException("W3I exceeds input limit or is missing");
        Map<Integer, String> strings = parseWts(wts);
        Reader in = new Reader(w3i);
        int version = in.integer();
        if (version != 18 && version != 25) throw new IOException("Unsupported W3I version: " + version);
        in.skip(8); // editor save count and editor version
        String name = display(in.string(), strings);
        String author = display(in.string(), strings);
        String description = display(in.string(), strings);
        String suggestedPlayers = display(in.string(), strings);
        in.skip(8 * 4 + 4 * 4); // camera bounds and their complements
        int width = in.integer();
        int height = in.integer();
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
            throw new IOException("Invalid W3I map dimensions");
        }
        int flags = in.integer();
        char tileset = (char) in.unsignedByte();
        in.integer(); // loading screen background
        if (version == 25) in.string(); // custom loading screen model
        in.string(); // loading screen text
        in.string(); // loading screen title
        in.string(); // loading screen subtitle
        in.integer(); // game data set
        if (version == 25) in.string(); // prologue screen model
        in.string(); // prologue text
        in.string(); // prologue title
        in.string(); // prologue subtitle
        if (version == 25) {
            in.skip(4 + 3 * 4 + 4); // terrain fog style, start/end/density, RGBA
            in.integer(); // global weather ID
            in.string(); // sound environment
            in.skip(1 + 4); // light environment and water tint RGBA
        }

        int playerCount = in.count(MAX_PLAYERS, "players");
        List<MapMetadata.Player> players = new ArrayList<>(playerCount);
        long usedIds = 0;
        for (int i = 0; i < playerCount; i++) {
            int id = in.integer();
            int controller = in.integer();
            int race = in.integer();
            int rawFlags = in.integer();
            if (id < 0 || id >= MAX_PLAYERS || (usedIds & (1L << id)) != 0) {
                throw new IOException("Invalid or duplicate W3I player slot");
            }
            usedIds |= 1L << id;
            // Preserve race/controller values; neither is evidence of custom-map AI support.
            String playerName = display(in.string(), strings);
            in.skip(16); // start x/y and ally low/high priority masks
            players.add(new MapMetadata.Player(id, controller, race, playerName, rawFlags));
        }
        int forceCount = in.count(MAX_PLAYERS, "forces");
        List<MapMetadata.Force> forces = new ArrayList<>(forceCount);
        for (int i = 0; i < forceCount; i++) {
            int forceFlags = in.integer();
            int playerMask = in.integer();
            forces.add(new MapMetadata.Force(forceFlags, playerMask, display(in.string(), strings)));
        }
        // Upgrade/technology/random-table sections are not needed for display and are not interpreted.
        return new MapMetadata(name, author, description, suggestedPlayers, version,
                width, height, flags, tileset, players, forces);
    }

    /** Strict, bounded WTS grammar; supports UTF-8 BOM, comments, multiline and inline entries. */
    public static Map<Integer, String> parseWts(byte[] data) throws IOException {
        if (data == null || data.length == 0) return Collections.emptyMap();
        if (data.length > MAX_WTS_BYTES) throw new IOException("WTS exceeds input limit");
        String text = utf8(data, 0, data.length);
        WtsReader in = new WtsReader(text);
        Map<Integer, String> entries = new HashMap<>();
        while (in.skipTrivia()) {
            if (entries.size() >= MAX_WTS_ENTRIES) throw new IOException("Too many WTS entries");
            if (!text.startsWith("STRING", in.position)) throw new IOException("Expected WTS STRING entry");
            in.position += 6;
            if (in.position == text.length() || !Character.isWhitespace(text.charAt(in.position))) {
                throw new IOException("Invalid WTS STRING token");
            }
            in.skipTrivia();
            int start = in.position;
            long id = 0;
            while (in.position < text.length() && isDigit(text.charAt(in.position))) {
                id = id * 10 + text.charAt(in.position++) - '0';
                if (id > Integer.MAX_VALUE) throw new IOException("WTS ID exceeds integer limit");
            }
            if (start == in.position) throw new IOException("Missing WTS entry ID");
            in.skipTrivia();
            if (in.position == text.length() || text.charAt(in.position++) != '{') {
                throw new IOException("Missing WTS opening brace");
            }
            String value = in.value();
            if (entries.put((int) id, value) != null) throw new IOException("Duplicate WTS entry ID");
        }
        return Collections.unmodifiableMap(entries);
    }

    /** Strips actual Warcraft color controls, not arbitrary text following a vertical bar. */
    public static String stripColorCodes(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '|' && i + 1 < text.length()) {
                char control = text.charAt(i + 1);
                if (control == '|') { out.append('|'); i++; continue; }
                if (control == 'r' || control == 'R') { i++; continue; }
                if (control == 'n' || control == 'N') { out.append('\n'); i++; continue; }
                if ((control == 'c' || control == 'C') && i + 10 <= text.length()) {
                    boolean hex = true;
                    for (int j = i + 2; j < i + 10; j++) {
                        if (Character.digit(text.charAt(j), 16) < 0) { hex = false; break; }
                    }
                    if (hex) { i += 9; continue; }
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String display(String value, Map<Integer, String> strings) {
        for (int depth = 0; depth < 8; depth++) {
            String token = value.trim();
            if (token.length() <= 8 || !token.regionMatches(true, 0, "TRIGSTR_", 0, 8)) break;
            long id = 0;
            boolean valid = true;
            for (int i = 8; i < token.length(); i++) {
                char c = token.charAt(i);
                if (!isDigit(c)) { valid = false; break; }
                id = id * 10 + c - '0';
                if (id > Integer.MAX_VALUE) { valid = false; break; }
            }
            String resolved = valid ? strings.get((int) id) : null;
            if (resolved == null || resolved.equals(value)) break;
            value = resolved;
        }
        return stripColorCodes(value);
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }

    private static String utf8(byte[] bytes, int start, int count) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, count)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("Invalid UTF-8 in map strings", e);
        }
    }

    private static final class Reader {
        final byte[] bytes;
        int position;

        Reader(byte[] bytes) { this.bytes = bytes; }

        void skip(int count) throws IOException {
            if (count < 0 || count > bytes.length - position) throw new IOException("Truncated W3I data");
            position += count;
        }

        int unsignedByte() throws IOException {
            skip(1);
            return bytes[position - 1] & 255;
        }

        int integer() throws IOException {
            skip(4);
            int at = position - 4;
            return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8)
                    | ((bytes[at + 2] & 255) << 16) | ((bytes[at + 3] & 255) << 24);
        }

        int count(int maximum, String label) throws IOException {
            int count = integer();
            if (count < 0 || count > maximum) throw new IOException("Invalid W3I " + label + " count");
            return count;
        }

        String string() throws IOException {
            int start = position;
            while (position < bytes.length && bytes[position] != 0) {
                if (position - start >= MAX_STRING_BYTES) throw new IOException("W3I string exceeds length limit");
                position++;
            }
            if (position == bytes.length) throw new IOException("Unterminated W3I string");
            String value = utf8(bytes, start, position - start);
            position++;
            return value;
        }
    }

    private static final class WtsReader {
        final String text;
        int position;

        WtsReader(String text) {
            this.text = text;
            if (!text.isEmpty() && text.charAt(0) == '\ufeff') position = 1;
        }

        boolean skipTrivia() {
            while (position < text.length()) {
                char c = text.charAt(position);
                if (Character.isWhitespace(c)) { position++; continue; }
                if (text.startsWith("//", position)) {
                    while (position < text.length() && text.charAt(position) != '\n'
                            && text.charAt(position) != '\r') position++;
                    continue;
                }
                return true;
            }
            return false;
        }

        String value() throws IOException {
            int start = position;
            // The newline immediately after '{' and before '}' is WTS syntax, not text.
            int lineStart = position;
            while (lineStart < text.length() && (text.charAt(lineStart) == ' ' || text.charAt(lineStart) == '\t')) lineStart++;
            boolean multiline = lineStart < text.length()
                    && (text.charAt(lineStart) == '\r' || text.charAt(lineStart) == '\n');
            if (multiline) {
                position = lineStart;
                if (text.charAt(position++) == '\r' && position < text.length() && text.charAt(position) == '\n') position++;
                start = position;
            }
            boolean onlyIndent = multiline;
            int currentLine = position;
            for (; position < text.length(); position++) {
                if (position - start > MAX_STRING_BYTES) throw new IOException("WTS string exceeds length limit");
                char c = text.charAt(position);
                if (c == '}' && (!multiline || onlyIndent)) {
                    int end = multiline ? currentLine : position;
                    if (multiline && end > start && text.charAt(end - 1) == '\n') end--;
                    if (multiline && end > start && text.charAt(end - 1) == '\r') end--;
                    position++;
                    return text.substring(start, end).replace("\r\n", "\n").replace('\r', '\n');
                }
                if (c == '\n' || c == '\r') {
                    onlyIndent = true;
                    currentLine = position + 1;
                } else if (c != ' ' && c != '\t') {
                    onlyIndent = false;
                }
            }
            throw new IOException("Unterminated WTS entry");
        }
    }
}
