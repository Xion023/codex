package dev.pocketcodex.android;

import android.content.SharedPreferences;
import android.os.Handler;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class HostConnection {
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build();

    interface Listener {
        void ready();
        void notification(String method, JSONObject params);
        void closed(String reason);
    }

    interface Reply {
        void received(JSONObject result, String error);
    }

    record Pairing(String address, String token) {
        private static final String KEY_ALIAS = "pocket-codex-pairing";

        static Pairing validate(String address, String token) {
            address = address.trim();
            token = token.trim();
            URI uri;
            try {
                uri = URI.create(address);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Enter a valid WebSocket address.");
            }
            boolean loopback = "127.0.0.1".equals(uri.getHost())
                    || "localhost".equalsIgnoreCase(uri.getHost());
            boolean secure = "wss".equalsIgnoreCase(uri.getScheme());
            boolean local = "ws".equalsIgnoreCase(uri.getScheme()) && loopback;
            if ((!secure && !local) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) {
                throw new IllegalArgumentException("Use ws://127.0.0.1:8765 over USB or a wss:// address.");
            }
            if (token.length() < 16 || token.length() > 4096 || !token.matches("[!-~]+")) {
                throw new IllegalArgumentException("Paste the pairing token from your computer.");
            }
            return new Pairing(address, token);
        }

        String scope() {
            try {
                byte[] bytes = (address + "\n" + token).getBytes(StandardCharsets.UTF_8);
                return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes), Base64.NO_WRAP);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        }

        void save(SharedPreferences preferences) throws Exception {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey());
            cipher.updateAAD(address.getBytes(StandardCharsets.UTF_8));
            String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
            String encrypted = Base64.encodeToString(
                    cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            preferences.edit().putString("address", address).putString("pairing", iv + "." + encrypted).apply();
        }

        static Pairing load(SharedPreferences preferences) throws Exception {
            String address = preferences.getString("address", "");
            String encrypted = preferences.getString("pairing", "");
            if (address.isEmpty() || encrypted.isEmpty()) return null;
            String[] parts = encrypted.split("\\.", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey(),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            cipher.updateAAD(address.getBytes(StandardCharsets.UTF_8));
            String token = new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
            return validate(address, token);
        }

        private static SecretKey secretKey() throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            return generator.generateKey();
        }
    }

    private final Handler ui;
    private final Listener listener;
    private final Map<Long, Reply> pending = new HashMap<>();
    private WebSocket socket;
    private long nextId;
    private boolean closed;

    HostConnection(Handler ui, Listener listener) {
        this.ui = ui;
        this.listener = listener;
    }

    void open(Pairing pairing) {
        Request request = new Request.Builder().url(pairing.address())
                .header("Authorization", "Bearer " + pairing.token()).build();
        socket = HTTP.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket webSocket, Response response) {
                ui.post(() -> {
                    if (closed) return;
                    request("initialize", json("clientInfo",
                            json("name", "codex_pocket", "title", "Codex Pocket", "version", "0.1.0")),
                            (result, error) -> {
                                if (error != null) {
                                    fail(error);
                                } else if (socket.send(json("method", "initialized").toString())) {
                                    listener.ready();
                                } else {
                                    fail("Could not finish the Codex handshake.");
                                }
                            });
                });
            }

            @Override public void onMessage(WebSocket webSocket, String message) {
                ui.post(() -> receive(message));
            }

            @Override public void onClosing(WebSocket webSocket, int code, String reason) {
                webSocket.close(code, null);
                ui.post(() -> fail("The computer closed the connection."));
            }

            @Override public void onFailure(WebSocket webSocket, Throwable failure, Response response) {
                String message = "Could not reach Codex. Check the address and USB forwarding.";
                if (response != null) {
                    message = response.code() == 401 || response.code() == 403
                            ? "The computer rejected the pairing token."
                            : "WebSocket connection rejected (HTTP " + response.code() + ").";
                } else if (failure instanceof javax.net.ssl.SSLException) {
                    message = "The computer’s TLS certificate could not be verified.";
                }
                String error = message;
                ui.post(() -> fail(error));
            }
        });
    }

    void request(String method, JSONObject params, Reply reply) {
        long id = ++nextId;
        if (closed || socket == null || !socket.send(json("id", id, "method", method, "params", params).toString())) {
            reply.received(null, "Codex is disconnected.");
            return;
        }
        pending.put(id, reply);
        ui.postDelayed(() -> {
            Reply expired = pending.remove(id);
            if (expired != null) expired.received(null, "Codex took too long to answer " + method + ".");
        }, 30000);
    }

    private void receive(String raw) {
        if (closed) return;
        JSONObject message;
        try {
            message = new JSONObject(raw);
        } catch (org.json.JSONException ignored) {
            return;
        }
        String method = message.optString("method");
        if (!method.isEmpty()) {
            if (message.has("id")) {
                answerServerRequest(method, message.opt("id"));
            } else {
                listener.notification(method, message.optJSONObject("params"));
            }
            return;
        }
        Reply reply = pending.remove(message.optLong("id", -1));
        if (reply != null) {
            JSONObject error = message.optJSONObject("error");
            reply.received(message.optJSONObject("result"),
                    error == null ? null : error.optString("message", "Codex returned an error."));
        }
    }

    private void answerServerRequest(String method, Object id) {
        JSONObject response = switch (method) {
            case "item/commandExecution/requestApproval", "item/fileChange/requestApproval" ->
                    json("id", id, "result", json("decision", "decline"));
            default -> json("id", id, "error", json("code", -32601,
                    "message", "Codex Pocket does not handle this request."));
        };
        socket.send(response.toString());
    }

    void shutdown() {
        closed = true;
        pending.clear();
        if (socket != null) socket.cancel();
    }

    private void fail(String reason) {
        if (closed) return;
        shutdown();
        listener.closed(reason);
    }

    static JSONObject json(Object... entries) {
        JSONObject object = new JSONObject();
        try {
            for (int i = 0; i < entries.length; i += 2) {
                object.put((String) entries[i], entries[i + 1]);
            }
            return object;
        } catch (org.json.JSONException error) {
            throw new IllegalArgumentException(error);
        }
    }
}
