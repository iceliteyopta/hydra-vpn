package io.nekohasekai.sfa.compose.screen.settings;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class HydraReleases {
    private static final String REPO = "iceliteyopta/hydra-vpn";
    static final String RELEASES_API = "https://api.github.com/repos/" + REPO + "/releases";

    private HydraReleases() {}

    static String newestApk(String releasesApi, int installed) throws IOException, JSONException {
        int newest = installed;
        for (int page = 1; ; page++) {
            HttpURLConnection connection = open(releasesApi + "?per_page=100&page=" + page);
            try {
                JSONArray rows = new JSONArray(readBody(connection));
                for (int i = 0; i < rows.length(); i++) {
                    newest = Math.max(newest, newerApkVersion(rows.getJSONObject(i), newest));
                }
                String links = connection.getHeaderField("Link");
                if (links == null || !links.contains("rel=\"next\"")) break;
            } finally {
                connection.disconnect();
            }
        }
        if (newest > installed) return downloadUrl(newest);
        if (installed == Integer.MAX_VALUE) return "";
        // GitHub can serve an older releases list after the new tag endpoint is available.
        int next = installed + 1;
        HttpURLConnection connection = open(releasesApi + "/tags/android-" + next);
        try {
            if (connection.getResponseCode() == HttpURLConnection.HTTP_NOT_FOUND) return "";
            JSONObject release = new JSONObject(readBody(connection));
            return newerApkVersion(release, installed) == next ? downloadUrl(next) : "";
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "Hydra-Android");
        return connection;
    }

    private static String readBody(HttpURLConnection connection) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder body = new StringBuilder();
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) != -1) body.append(buffer, 0, count);
            return body.toString();
        }
    }

    private static int newerApkVersion(JSONObject release, int current) throws JSONException {
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return 0;
        String tag = release.optString("tag_name");
        if (!tag.startsWith("android-")) return 0;
        int code;
        try {
            code = Integer.parseInt(tag.substring("android-".length()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
        if (code <= current || !tag.equals("android-" + code)) return 0;
        JSONArray assets = release.getJSONArray("assets");
        for (int j = 0; j < assets.length(); j++) {
            JSONObject asset = assets.getJSONObject(j);
            if (downloadUrl(code).equals(asset.optString("browser_download_url"))
                    && "uploaded".equals(asset.optString("state")) && asset.optLong("size") > 0) {
                return code;
            }
        }
        return 0;
    }

    private static String downloadUrl(int code) {
        return "https://github.com/" + REPO + "/releases/download/android-" + code + "/Hydra-Mobile.apk";
    }
}
