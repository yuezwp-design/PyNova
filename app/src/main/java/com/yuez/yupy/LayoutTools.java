package com.yuez.yupy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Client-edition stub: no layout MCP implementation ships in
 * the client APK (dev flavor has the real LayoutTools).
 */
public final class LayoutTools {
    public static final String[][] CATALOG = new String[0][];

    private LayoutTools() {}

    public static String friendlyName(String name) {
        return null;
    }

    public static boolean isExtra(String name) {
        return false;
    }

    public static String categoryOf(String name) {
        return AiStore.CAT_READ;
    }

    public static void addSchemas(JSONArray tools) throws Exception {
    }

    public static String handle(Context ctx,
                                BuiltinTools.ActionConfirmer confirmer,
                                String name, JSONObject args) throws Exception {
        return "{\"ok\":false,\"error\":\"unknown_tool\","
                + "\"message\":\"客户端版不含布局工具\"}";
    }
}
