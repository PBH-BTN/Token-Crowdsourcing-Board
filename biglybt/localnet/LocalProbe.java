import com.biglybt.core.torrent.TOTorrentFactory;
import com.biglybt.plugin.net.buddy.BuddyPluginUtils;
import org.pbh.bigly.BiglyClient;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

public final class LocalProbe {
    private static BiglyClient client(String suffix) {
        return new BiglyClient(Integer.parseInt(System.getenv("BIGLYBT_PORT" + suffix)),
            System.getenv("BIGLYBT_TOKEN" + suffix), 20_000);
    }

    private static void check(boolean ok, String feature) {
        if (!ok) throw new AssertionError(feature);
        System.out.println("PASS " + feature);
    }

    public static void main(String[] args) throws Exception {
        // Only create and parse local metadata. No download manager or tracker client is started.
        var profile = LocalNode.createProfile(args[0]);
        byte[] sample = new byte[256];
        for (int i = 0; i < sample.length; i++) sample[i] = (byte) i;
        var file = Files.write(profile.resolve("PBH-样本.bin"), sample);
        var metadata = profile.resolve("sample.torrent").toFile();
        var creator = TOTorrentFactory.createFromFileOrDirWithFixedPieceLength(file.toFile(),
            new URL("http://127.0.0.1:1/announce"), 16_384);
        var generated = creator.create();
        generated.setPrivate(false);
        generated.serialiseToBEncodedFile(metadata);
        var torrent = TOTorrentFactory.deserialiseFromBEncodedFile(metadata);
        String hash = HexFormat.of().withUpperCase().formatHex(torrent.getHash());
        String name = torrent.getUTF8Name();
        if (name == null) name = new String(torrent.getName(), StandardCharsets.UTF_8);
        check(!torrent.getPrivate() && BiglyClient.commentRoom(hash, name).equals(
            BuddyPluginUtils.getChatKey(torrent)), "generated torrent / BiglyBT room " + hash);

        var a = client("");
        var b = client("_B");
        String related = "AB".repeat(20);
        byte[] key = {(byte) 0xff, 0, 1};
        byte[] value = {0, 1, (byte) 0xff};
        a.ddbPut(key, List.of(value, new byte[]{42}), false);
        var got = b.ddbGet(key);
        check(!got.timedOut() && got.values().size() == 2
            && Arrays.equals(value, got.values().get(0).value())
            && Arrays.equals(new byte[]{42}, got.values().get(1).value()), "DDB A -> B");
        b.ratingPut(hash, 4, "B", "附评");
        var scores = a.ratingGet(hash);
        check(!scores.timedOut() && scores.ratings().equals(List.of(
            new BiglyClient.Rating(4, "B", "附评"))), "rating B -> A");
        a.tagsPut(hash, List.of("linux"), related, "demo", List.of("iso"));
        var tags = b.tagsGet(hash);
        check(!tags.timedOut() && tags.tags().equals(List.of("linux"))
            && tags.related().equals(List.of(new BiglyClient.Related(related, "demo", List.of("iso")))),
            "tags A -> B");

        String room = "isolated SDK room";
        a.chatJoin(room);
        b.chatJoin(room);
        b.commentsJoin(hash, name);
        a.commentsJoin(hash, name);
        a.chatSend(room, "A", "你好");
        b.commentsSend(hash, name, "B", "评论");
        var chat = b.chatHistory(room, 0, 10, 15_000);
        check(chat.messages().stream().anyMatch(m -> !m.mine() && "A".equals(m.nick())
            && "你好".equals(m.text())), "MsgSync A -> B");
        var comments = a.commentsHistory(hash, name, 0, 10, 15_000);
        check(comments.messages().stream().anyMatch(m -> !m.mine() && "B".equals(m.nick())
            && "评论".equals(m.text())), "torrent chat B -> A");
        for (var peer : List.of(a, b)) {
            peer.chatLeave(room);
            peer.commentsLeave(hash, name);
        }
    }
}
