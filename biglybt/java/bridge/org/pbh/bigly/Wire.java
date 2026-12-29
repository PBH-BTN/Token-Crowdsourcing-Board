package org.pbh.bigly;

import com.biglybt.core.util.BDecoder;
import com.biglybt.core.util.BEncoder;
import org.pbh.bigly.BiglyClient.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.pbh.bigly.Problem.require;

/** azrating, RelatedContentManager and BuddyPluginBeta payloads. */
final class Wire {
    private Wire() {}
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    static byte[] ratingKey(String hash) {
        var key = new ByteArrayOutputStream();
        key.writeBytes(HEX.parseHex(hash));
        key.writeBytes(".rating".getBytes(UTF_8));
        return key.toByteArray();
    }

    static byte[] rating(int score, String nick, String comment) throws IOException {
        return ddbPayload(Map.of("s", (long) score, "n", comment.isEmpty() ? "" : nick, "c", comment));
    }

    static Ratings ratings(Values batch) {
        var list = new ArrayList<Rating>();
        for (var value : batch.values()) {
            var map = decode(value.value());
            if (map.get("s") instanceof Number score && score.longValue() >= 1 && score.longValue() <= 5
                    && map.get("n") instanceof byte[] nick && map.get("c") instanceof byte[] comment) {
                list.add(new Rating(score.intValue(), new String(nick, UTF_8), new String(comment, UTF_8)));
            }
        }
        double average = list.stream().mapToInt(Rating::score).average().orElse(0);
        return new Ratings(list, average, batch.timedOut());
    }

    static byte[] tagsKey(String hash) {
        return ("az:rcm:assoc:" + hash.toUpperCase(Locale.ROOT)).getBytes(UTF_8);
    }

    static byte[] association(List<String> tags, String hash, String title, List<String> relatedTags) throws IOException {
        require(title.length() <= 80 && !tags.isEmpty(), "Expected a title of up to 80 characters and source tags");
        var random = ThreadLocalRandom.current();
        Map<String, Object> map = new HashMap<>();
        map.put("m", packTags(tags));
        map.put("b", (long) random.nextInt(100));
        map.put("h", HEX.parseHex(hash));
        map.put("d", title);
        map.put("r", (long) random.nextInt(1000));
        if (!relatedTags.isEmpty()) map.put("g", packTags(relatedTags));
        return ddbPayload(map);
    }

    static Tags tags(Values batch) {
        var tags = new LinkedHashSet<String>();
        var related = new LinkedHashSet<Related>();
        for (var value : batch.values()) {
            var map = decode(value.value());
            tags.addAll(unpackTags(map.get("m")));
            if (map.get("h") instanceof byte[] hash && hash.length == 20 && map.get("d") instanceof byte[] title) {
                related.add(new Related(HEX.formatHex(hash), new String(title, UTF_8), unpackTags(map.get("g"))));
            }
        }
        return new Tags(List.copyOf(tags), List.copyOf(related), batch.timedOut());
    }

    private static byte[] packTags(List<String> tags) {
        var bytes = new ByteArrayOutputStream();
        for (String tag : tags) {
            byte[] data = tag.toLowerCase(Locale.US).getBytes(UTF_8);
            require(!tag.isBlank() && data.length <= 20, "Each tag must fit in 1–20 UTF-8 bytes");
            bytes.write(data.length);
            bytes.writeBytes(data);
            require(bytes.size() <= 64, "Tag field exceeds 64 bytes");
        }
        return bytes.toByteArray();
    }

    private static List<String> unpackTags(Object field) {
        if (!(field instanceof byte[] bytes) || bytes.length > 64) return List.of();
        var tags = new ArrayList<String>();
        for (int pos = 0; pos < bytes.length;) {
            int length = bytes[pos++] & 255;
            if (length == 0 || length > 20 || length > bytes.length - pos) break;
            tags.add(new String(bytes, pos, length, UTF_8));
            pos += length;
        }
        return tags;
    }

    static byte[] message(String nick, String text, byte[] previousId, long seq) throws IOException {
        Map<String, Object> map = new HashMap<>();
        map.put("nick", nick.getBytes(UTF_8));
        map.put("msg", text.getBytes(UTF_8));
        if (previousId != null) {
            map.put("pre", previousId);
            map.put("seq", seq);
        }
        byte[] encoded = BEncoder.encode(map);
        require(encoded.length <= 600, "Message exceeds 600 bytes after encoding");
        return encoded;
    }

    private static byte[] ddbPayload(Map<String, Object> map) throws IOException {
        byte[] bytes = BEncoder.encode(map);
        require(bytes.length <= 509, "Encoded value exceeds 509 bytes");
        return bytes;
    }

    static Map<String, Object> decode(byte[] bytes) {
        // Public keys can contain unrelated, legacy or malformed values. Skip those independently.
        if (bytes.length == 0 || bytes[0] != 'd') return Map.of();
        try {
            // No shared interning table. Its asynchronous cleanup starts BiglyBT timers
            // and initializes the desktop configuration even for an in-memory codec test.
            return new BDecoder().decodeByteArray(bytes, 0, bytes.length, false);
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }
}
