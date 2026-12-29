package org.pbh.bigly;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.pbh.bigly.Interop.check;

/** Deliberately read-only. A successful test requires an actual remote peek response. */
public final class LiveSmoke {
    public static void main(String[] args) throws Exception {
        check(args.length == 1, "Expected an isolated profile directory");
        String token = UUID.randomUUID().toString();
        try (var bridge = Bridge.biglybt(0, token, Path.of(args[0]), false)) {
            var sdk = new BiglyClient(bridge.port(), token, 60_000);
            var status = sdk.status();
            System.out.println(Instant.now() + " status " + BiglyClient.JSON.toJson(status));
            check(status.mode().equals("biglybt") && status.ready() && !status.writable(), "Not ready or writable");
            var result = sdk.chatPeek("BiglyBT: General: Help");
            System.out.println(Instant.now() + " chat.peek " + BiglyClient.JSON.toJson(result));
            check(result.available(), "No remote reply to the channel peek");
        }
        System.out.println("BiglyBT read-only smoke passed and service closed");
    }
}
