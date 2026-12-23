// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * A plug, a switch or a lamp in the local network, and how it is asked and told.  Only kinds whose
 * makers let anybody in the house do that, without a server on the internet: Shelly, Tasmota, WLED.
 */
final class Device {
    static final String SHELLY1 = "shelly1", SHELLY2 = "shelly2", TASMOTA = "tasmota", WLED = "wled";

    /** One thing of a device that is on or off. */
    static final class Part {
        final String key;       // as the device calls it
        final boolean on;
        final int brightness;   // 0 to 100, or -1 if it has none

        Part(String key, boolean on, int brightness) {
            this.key = key;
            this.on = on;
            this.brightness = brightness;
        }
    }

    String kind, id, name, address;
    boolean locked;             // it wants a password, which only its own page asks for
    volatile List<Part> parts;  // null: it does not answer now

    JSONObject write() throws JSONException {
        return new JSONObject().put("kind", kind).put("id", id).put("name", name).put("address", address);
    }

    static Device read(JSONObject from) {
        Device d = new Device();
        d.kind = from.optString("kind");
        d.id = from.optString("id");
        d.name = from.optString("name");
        d.address = from.optString("address");
        return d;
    }

    /** What stands at this address, or null. */
    static Device find(String address) {
        Device d = new Device();
        d.address = address;
        try {
            JSONObject about = get(address, "/shelly", null);
            if (about.has("mac")) {
                d.kind = about.optInt("gen", 1) >= 2 ? SHELLY2 : SHELLY1;
                d.id = about.getString("mac");
                String own = about.isNull("name") ? "" : about.optString("name");
                d.name = own.isEmpty() ? "Shelly " + about.optString("app", about.optString("type")) : own;
                d.locked = about.optBoolean("auth") || about.optBoolean("auth_en");
                return d;
            }
        } catch (IOException | JSONException e) {
            // another kind
        }
        try {
            JSONObject about = get(address, "/json/info", null);
            if ("WLED".equals(about.optString("brand", "WLED")) && about.has("leds")) {
                d.kind = WLED;
                d.id = about.optString("mac", address);
                d.name = about.optString("name", "WLED");
                return d;
            }
        } catch (IOException | JSONException e) {
            // another kind
        }
        try {
            JSONObject about = get(address, "/cm?cmnd=Status%200", null);
            if (about.has("Status")) {
                JSONObject status = about.getJSONObject("Status");
                d.kind = TASMOTA;
                d.name = status.optString("DeviceName", "Tasmota");
                JSONObject net = about.optJSONObject("StatusNET");
                d.id = net == null ? address : net.optString("Mac", address).replace(":", "");
                return d;
            }
            if (about.has("WARNING")) {
                d.kind = TASMOTA;
                d.name = "Tasmota";
                d.id = address;
                d.locked = true;
                return d;
            }
        } catch (IOException | JSONException e) {
            // nothing that is known here
        }
        return null;
    }

    /** Asks the device how it is. */
    void ask() {
        try {
            parts = locked ? new ArrayList<>() : read();
        } catch (IOException | JSONException e) {
            parts = null;
        }
    }

    private List<Part> read() throws IOException, JSONException {
        List<Part> all = new ArrayList<>();
        switch (kind) {
            case SHELLY1: {
                JSONObject now = get(address, "/status", null);
                boolean lamp = now.optJSONArray("lights") != null;
                JSONArray list = lamp ? now.getJSONArray("lights") : now.optJSONArray("relays");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject one = list.getJSONObject(i);
                    int bright = one.optInt("brightness", one.optInt("gain", -1));
                    all.add(new Part((lamp ? "light/" : "relay/") + i, one.optBoolean("ison"), lamp ? bright : -1));
                }
                break;
            }
            case SHELLY2: {
                JSONObject now = get(address, "/rpc/Shelly.GetStatus", null);
                for (Iterator<String> keys = now.keys(); keys.hasNext();) {
                    String key = keys.next();
                    if (!key.startsWith("switch:") && !key.startsWith("light:")) continue;
                    JSONObject one = now.getJSONObject(key);
                    all.add(new Part(key, one.optBoolean("output"), one.has("brightness") ? (int) one.getDouble("brightness") : -1));
                }
                all.sort((a, b) -> a.key.compareTo(b.key));
                break;
            }
            case WLED: {
                JSONObject now = get(address, "/json/state", null);
                all.add(new Part("", now.optBoolean("on"), Math.round(now.optInt("bri") / 2.55f)));
                break;
            }
            default: {
                JSONObject now = get(address, "/cm?cmnd=State", null);
                if (now.has("POWER")) all.add(new Part("", now.getString("POWER").equals("ON"), now.optInt("Dimmer", -1)));
                for (int i = 1; now.has("POWER" + i); i++) {
                    all.add(new Part("" + i, now.getString("POWER" + i).equals("ON"), i == 1 ? now.optInt("Dimmer", -1) : -1));
                }
                break;
            }
        }
        return all;
    }

    void turn(Part part, boolean on) throws IOException {
        switch (kind) {
            case SHELLY1: send("/" + part.key + "?turn=" + (on ? "on" : "off"), null); break;
            case SHELLY2: send(call(part) + "&on=" + on, null); break;
            case WLED: send("/json/state", "{\"on\":" + on + "}"); break;
            default: send("/cm?cmnd=Power" + part.key + "%20" + (on ? "On" : "Off"), null); break;
        }
    }

    void dim(Part part, int to) throws IOException {
        switch (kind) {
            case SHELLY1: send("/" + part.key + "?turn=on&brightness=" + to, null); break;
            case SHELLY2: send(call(part) + "&on=true&brightness=" + to, null); break;
            case WLED: send("/json/state", "{\"on\":true,\"bri\":" + Math.max(1, Math.round(to * 2.55f)) + "}"); break;
            default: send("/cm?cmnd=Dimmer%20" + to, null); break;
        }
    }

    private static String call(Part part) {
        String[] key = part.key.split(":");
        return "/rpc/" + (key[0].equals("light") ? "Light" : "Switch") + ".Set?id=" + key[1];
    }

    private void send(String path, String body) throws IOException {
        try {
            get(address, path, body);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static JSONObject get(String address, String path, String body) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + address + path).openConnection();
        try {
            c.setConnectTimeout(2000);
            c.setReadTimeout(4000);
            c.setInstanceFollowRedirects(false);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() != 200) throw new IOException(String.format(Locale.ROOT, "HTTP %d", c.getResponseCode()));
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] part = new byte[8192];
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(part)) > 0 && all.size() < 1 << 20;) all.write(part, 0, n);
            }
            return new JSONObject(all.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
