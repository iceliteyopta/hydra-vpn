package io.nekohasekai.sfa.compose.screen.settings;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class HydraReleasesTest {
    private static final String DOWNLOAD = "https://github.com/iceliteyopta/hydra-vpn/releases/download/";

    private static JSONObject release(int code) throws Exception {
        String tag = "android-" + code;
        JSONObject asset = new JSONObject().put("state", "uploaded").put("size", 1024)
                .put("browser_download_url", DOWNLOAD + tag + "/Hydra-Mobile.apk");
        return new JSONObject().put("tag_name", tag).put("assets", new JSONArray().put(asset));
    }

    public static void main(String[] args) throws Exception {
        JSONArray first = new JSONArray().put(release(2503))
                .put(release(9999).put("prerelease", true)).put(release(9998).put("draft", true))
                .put(new JSONObject().put("tag_name", "v9.9.9"));
        JSONObject empty = release(9997), incomplete = release(9996), wrongUrl = release(9995);
        empty.getJSONArray("assets").getJSONObject(0).put("size", 0);
        incomplete.getJSONArray("assets").getJSONObject(0).put("state", "starter");
        wrongUrl.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.org/APK");
        JSONArray second = new JSONArray().put(release(2505)).put(empty).put(incomplete).put(wrongUrl).put(release(2504));
        AtomicBoolean failSecond = new AtomicBoolean(false);
        AtomicInteger tagStatus = new AtomicInteger(404);
        AtomicInteger tagRequests = new AtomicInteger();
        AtomicReference<JSONObject> tagRelease = new AtomicReference<>(release(2506));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases", exchange -> {
            String page = exchange.getRequestURI().getQuery();
            byte[] data;
            int status = 200;
            if ("per_page=100&page=1".equals(page)) {
                exchange.getResponseHeaders().set("Link", "</releases?per_page=100&page=2>; rel=\"next\"");
                data = first.toString().getBytes(StandardCharsets.UTF_8);
            } else if ("per_page=100&page=2".equals(page) && !failSecond.get()) {
                data = second.toString().getBytes(StandardCharsets.UTF_8);
            } else {
                status = 503;
                data = new byte[0];
            }
            exchange.sendResponseHeaders(status, data.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) { out.write(data); }
        });
        server.createContext("/releases/tags/android-2506", exchange -> {
            tagRequests.incrementAndGet();
            byte[] data = tagRelease.get().toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(tagStatus.get(), data.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) { out.write(data); }
        });
        server.start();
        try {
            String api = "http://127.0.0.1:" + server.getAddress().getPort() + "/releases";
            String expected = DOWNLOAD + "android-2505/Hydra-Mobile.apk";
            if (!expected.equals(HydraReleases.newestApk(api, 2502))) throw new AssertionError("wrong APK");
            if (!HydraReleases.newestApk(api, 2505).isEmpty()) throw new AssertionError("offered same or older APK");
            if (tagRequests.get() != 1) throw new AssertionError("missing next tag check");
            tagStatus.set(200);
            if (!(DOWNLOAD + "android-2506/Hydra-Mobile.apk").equals(HydraReleases.newestApk(api, 2505))) {
                throw new AssertionError("missed published release omitted from list");
            }
            JSONObject badUrl = release(2506);
            badUrl.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.org/APK");
            JSONObject[] unsuitable = {release(2507), release(2506).put("prerelease", true),
                    release(2506).put("draft", true), release(2506).put("assets", new JSONArray()), badUrl};
            for (JSONObject entry : unsuitable) {
                tagRelease.set(entry);
                if (!HydraReleases.newestApk(api, 2505).isEmpty()) throw new AssertionError("invalid tag fallback");
            }
            tagStatus.set(503);
            try {
                HydraReleases.newestApk(api, 2505);
                throw new AssertionError("treated unavailable tag endpoint as up to date");
            } catch (IOException expectedFailure) {
                // A failed tag request must remain a check error in the UI.
            }
            failSecond.set(true);
            try {
                HydraReleases.newestApk(api, 2502);
                throw new AssertionError("accepted an incomplete release feed");
            } catch (IOException expectedFailure) {
                // A failed page must remain a check error in the UI.
            }
        } finally {
            server.stop(0);
        }
    }
}
