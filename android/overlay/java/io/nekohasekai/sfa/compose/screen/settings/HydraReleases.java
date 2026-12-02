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
            URL url = new URL(releasesApi + "?per_page=100&page=" + page);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            try {
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "Hydra-Android");
                newest = newestOnPage(readPage(connection), newest);
                String links = connection.getHeaderField("Link");
                if (links == null || !links.contains("rel=\"next\"")) break;
            } finally {
                connection.disconnect();
            }
        }
        return newest > installed ? downloadUrl(newest) : "";
    }

    private static JSONArray readPage(HttpURLConnection connection) throws IOException, JSONException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder body = new StringBuilder();
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) != -1) body.append(buffer, 0, count);
            return new JSONArray(body.toString());
        }
    }

    private static int newestOnPage(JSONArray rows, int newest) throws JSONException {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject release = rows.getJSONObject(i);
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue;
            String tag = release.optString("tag_name");
            if (!tag.startsWith("android-")) continue;
            int code;
            try {
                code = Integer.parseInt(tag.substring("android-".length()));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (code <= newest || !tag.equals("android-" + code)) continue;
            JSONArray assets = release.getJSONArray("assets");
            for (int j = 0; j < assets.length(); j++) {
                JSONObject asset = assets.getJSONObject(j);
                if (downloadUrl(code).equals(asset.optString("browser_download_url"))
                        && "uploaded".equals(asset.optString("state")) && asset.optLong("size") > 0) {
                    newest = code;
                    break;
                }
            }
        }
        return newest;
    }

    private static String downloadUrl(int code) {
        return "https://github.com/" + REPO + "/releases/download/android-" + code + "/Hydra-Mobile.apk";
    }
}
