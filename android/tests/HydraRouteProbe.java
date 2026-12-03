package io.github.iceliteyopta.hydra.test;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Process;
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

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        nonce = arguments.getString("nonce");
        host = arguments.getString("host", "hydra-fixture.invalid");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        result.putInt("uid", Process.myUid());
        try (Socket socket = new Socket()) {
            ConnectivityManager cm = getTargetContext().getSystemService(ConnectivityManager.class);
            NetworkCapabilities network = cm.getNetworkCapabilities(cm.getActiveNetwork());
            String transport = "unknown";
            if (network != null) {
                if (network.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) transport = "vpn";
                else if (network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transport = "wifi";
                else if (network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transport = "cellular";
            }
            result.putString("transport", transport);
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
            finish(Activity.RESULT_OK, result);
        } catch (IOException e) {
            result.putString("failure", e.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
