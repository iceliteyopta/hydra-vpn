package io.github.iceliteyopta.hydra.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** Makes the same HTTP request from the UID of each independently installed test app. */
public final class HydraRouteProbe extends Instrumentation {
    private String nonce;
    private String host;
    private boolean observeNetwork;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        nonce = arguments.getString("nonce");
        host = arguments.getString("host", "hydra-fixture.invalid");
        observeNetwork = "true".equals(arguments.getString("observeNetwork"));
        start();
    }

    private String awaitTransport() throws IOException {
        ConnectivityManager cm = getTargetContext().getSystemService(ConnectivityManager.class);
        long deadline = SystemClock.elapsedRealtime() + 10000;
        String state;
        do {
            Network active = cm.getActiveNetwork();
            NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "vpn";
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "cellular";
            }
            state = "activeNetwork=" + active + ", capabilities=" + caps;
            SystemClock.sleep(200);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new IOException("No Wi-Fi, cellular or VPN transport for " + getTargetContext().getPackageName() + ": " + state);
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        result.putInt("uid", Process.myUid());
        Activity foreground = observeNetwork ? startActivitySync(new Intent(getTargetContext(), Activity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) : null;
        int code = Activity.RESULT_CANCELED;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("10.0.2.2", 28080), 6000);
            socket.setSoTimeout(6000);
            String request = "GET /" + nonce + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String status = reader.readLine();
            if (status == null || !status.contains(" 200 ")) throw new IOException("Unexpected HTTP status: " + status);
            String line;
            do { line = reader.readLine(); } while (line != null && !line.isEmpty());
            result.putString("route", reader.readLine());
            if (observeNetwork) result.putString("transport", awaitTransport());
            code = Activity.RESULT_OK;
        } catch (IOException e) {
            result.putString("failure", e.toString());
        } finally {
            if (foreground != null) runOnMainSync(foreground::finish);
        }
        finish(code, result);
    }
}
