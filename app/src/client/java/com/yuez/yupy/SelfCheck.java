package com.yuez.yupy;

import android.content.Context;

/**
 * Client-edition stub: no self-check prompt, assistant or tool
 * implementation ships in the client APK. The id/name constants
 * remain only so AiStore can purge legacy dev data on upgrade.
 */
public final class SelfCheck {
    public static volatile boolean activeTurn;
    public static final String ASSISTANT_ID = "selfcheck";
    public static final String ASSISTANT_NAME = "自检助手";
    public static final String PROMPT_SHORT = "";
    public static final String PROMPT_FULL = "";

    private SelfCheck() {}

    public static String collect(Context ctx) {
        return "{\"ok\":false,\"error\":\"unknown_tool\","
                + "\"message\":\"客户端版不含自检工具\"}";
    }
}
