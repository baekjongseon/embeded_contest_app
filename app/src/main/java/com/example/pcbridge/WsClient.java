package com.example.pcbridge;

import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

public class WsClient extends WebSocketListener {
    private final OkHttpClient client;
    private WebSocket socket;
    private final String url; // "ws://<서버IP>:8000/ws?deviceId=galaxytab"
    private final Handler main = new Handler(Looper.getMainLooper());
    private int retry = 0;

    public interface Listener {
        void onState(String value); // "red"|"green"|"yellow"|"none"
        void onConnected();
        void onDisconnected();
    }
    private final Listener listener;

    public WsClient(String url, Listener listener) {
        this.url = url;
        this.listener = listener;
        this.client = new OkHttpClient.Builder()
                .pingInterval(20, TimeUnit.SECONDS)   // ★ Jetty idle timeout 방지
                .retryOnConnectionFailure(true)
                .build();
    }

    public void connect() {
        Request req = new Request.Builder().url(url).build();
        socket = client.newWebSocket(req, this);
    }

    public void close() {
        if (socket != null) socket.close(1000, "bye");
    }

    // ===== WebSocketListener =====
    @Override public void onOpen(WebSocket webSocket, Response response) {
        retry = 0;
        if (listener != null) main.post(listener::onConnected);
    }

    @Override public void onMessage(WebSocket webSocket, String text) {
        try {
            JSONObject o = new JSONObject(text);
            String type = o.optString("type", "");
            if ("state".equals(type)) {
                String value = o.optString("value", "none")
                        .toLowerCase(Locale.ROOT);
                if (listener != null) main.post(() -> listener.onState(value));
            }
        } catch (Exception ignored) {}
    }

    @Override public void onClosed(WebSocket webSocket, int code, String reason) {
        if (listener != null) main.post(listener::onDisconnected);
    }

    @Override public void onFailure(WebSocket webSocket, Throwable t, Response r) {
        if (listener != null) main.post(listener::onDisconnected);
        // 지수 백오프 재연결
        int delay = Math.min(30, (int) Math.pow(2, Math.min(5, retry++))); // 1,2,4,8,16,30
        main.postDelayed(this::connect, delay * 1000L);
    }
}
