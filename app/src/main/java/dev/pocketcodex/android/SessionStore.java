package dev.pocketcodex.android;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static dev.pocketcodex.android.HostConnection.json;

final class SessionStore {
    static final String DEMO_SCOPE = "demo";
    private final SharedPreferences preferences;
    private final List<Session> sessions = new ArrayList<>();

    static final class Session {
        final String id;
        final String scope;
        final List<Message> messages = new ArrayList<>();
        String threadId = "";
        String workspace = "";

        Session(String id, String scope) {
            this.id = id;
            this.scope = scope;
        }

        String title() {
            for (Message message : messages) {
                if (message.role.equals("you")) {
                    return shortText(message.body.toString().trim().replaceAll("\\s+", " "), 90);
                }
            }
            return "New session";
        }

        boolean demo() {
            return DEMO_SCOPE.equals(scope);
        }
    }

    static final class Message {
        final String role;
        final StringBuilder body = new StringBuilder();

        Message(String role, String text) {
            this.role = role;
            append(text);
        }

        void append(String text) {
            int count = Math.min(100000 - body.length(), text.length());
            if (count > 0) body.append(text, 0, count);
        }
    }

    SessionStore(SharedPreferences preferences) {
        this.preferences = preferences;
        try {
            JSONArray saved = new JSONArray(preferences.getString("sessions", "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject row = saved.getJSONObject(i);
                Session session = new Session(row.getString("id"), row.getString("scope"));
                session.threadId = row.optString("threadId");
                session.workspace = row.optString("workspace");
                JSONArray messages = row.getJSONArray("messages");
                for (int j = 0; j < messages.length(); j++) {
                    JSONObject message = messages.getJSONObject(j);
                    session.messages.add(new Message(message.getString("role"), message.getString("body")));
                }
                sessions.add(session);
            }
        } catch (org.json.JSONException ignored) {
            // Keep any earlier entries that loaded successfully.
        }
    }

    Session fresh(String scope) {
        return new Session(UUID.randomUUID().toString(), scope);
    }

    Session last(String scope) {
        String id = preferences.getString("current", "");
        for (Session session : sessions) {
            if (session.id.equals(id) && session.scope.equals(scope)) return session;
        }
        return fresh(scope);
    }

    List<Session> forScope(String scope) {
        List<Session> matching = new ArrayList<>();
        for (Session session : sessions) {
            if (session.scope.equals(scope)) matching.add(session);
        }
        return matching;
    }

    void save(Session active) {
        if (!active.messages.isEmpty() && !sessions.contains(active)) sessions.add(0, active);
        if (active.messages.size() > 100) active.messages.subList(0, active.messages.size() - 100).clear();
        if (sessions.size() > 24) sessions.subList(24, sessions.size()).clear();
        JSONArray saved = new JSONArray();
        for (Session session : sessions) {
            JSONArray messages = new JSONArray();
            List<Message> recent = new ArrayList<>();
            int length = 0;
            for (int i = session.messages.size() - 1; i >= 0 && length < 160000; i--) {
                Message message = session.messages.get(i);
                length += message.body.length();
                recent.add(message);
            }
            Collections.reverse(recent);
            for (Message message : recent) {
                messages.put(json("role", message.role, "body", message.body.toString()));
            }
            saved.put(json("id", session.id, "scope", session.scope, "threadId", session.threadId,
                    "workspace", session.workspace, "messages", messages));
        }
        preferences.edit().putString("sessions", saved.toString()).putString("current", active.id).apply();
    }

    static String shortText(String value, int limit) {
        return value.length() > limit ? value.substring(0, limit - 1).trim() + "…" : value;
    }
}
