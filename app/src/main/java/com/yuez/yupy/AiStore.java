package com.yuez.yupy;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Local persistence for the AI subsystem: providers, assistants, MCP
 * servers, conversations and daily token usage.
 *
 * Everything lives in the existing "yupy" SharedPreferences file under
 * ai2_* keys as JSON. API keys are stored AES-GCM encrypted with the
 * same AndroidKeyStore key Prefs uses (alias "yupy_ai_key", stored
 * form "base64(iv):base64(ciphertext)"), one entry per provider.
 * Prefs' public behaviour is untouched; on first use the legacy
 * Prefs aiBaseUrl/aiModel/aiApiKey values are migrated into a provider
 * (the matching preset, or the custom gateway) plus the default model.
 * The legacy values are left in place for rollback.
 */
public final class AiStore {

    /** Per-model configuration (capabilities etc.), keyed by model id
     *  in Provider.modelConfigs. Absent entry = inferred defaults. */
    public static final class ModelConfig {
        public String displayName = "";
        public String type = "chat"; // chat / embedding / image
        public List<String> inputModalities = new ArrayList<>();
        public List<String> outputModalities = new ArrayList<>();
        public boolean capChat = true;
        public boolean capVision = false;
        public boolean capTools = true;
        // Reasoning defaults ON (Yue): unset models think and
        // stream reasoning live; an explicitly stored false
        // (user switched it off) is respected on parse below.
        public boolean capReasoning = true;
        public int contextLength = 1000000;
        /** Provider rewrite: base URL override for this model only. */
        public String baseUrlOverride = "";
        public String customHeaders = "";
        public String customBody = "";
        public boolean builtinTools = true;

        /** Single vision verdict: the capability switch OR an image
         *  input modality both mean images can be sent. The two
         *  settings used to disagree (modalities on, switch off)
         *  and sending was blocked despite the user's setting. */
        public boolean supportsVision() {
            return capVision || (inputModalities != null
                    && inputModalities.contains("image"));
        }

        /** Keep switch and modalities in agreement; drop the
         *  removed audio/video modalities. */
        public void normalizeModalities() {
            if (inputModalities == null) inputModalities = new ArrayList<>();
            if (outputModalities == null) outputModalities = new ArrayList<>();
            inputModalities.removeIf(m -> !"text".equals(m)
                    && !"image".equals(m));
            outputModalities.removeIf(m -> !"text".equals(m)
                    && !"image".equals(m));
            if (inputModalities.isEmpty()) inputModalities.add("text");
            if (outputModalities.isEmpty()) outputModalities.add("text");
            if (supportsVision()) {
                capVision = true;
                if (!inputModalities.contains("image")) {
                    inputModalities.add("image");
                }
            }
            if ("audio".equals(type) || "video".equals(type)) {
                type = "chat";
            }
        }

        public ModelConfig copy() {
            ModelConfig c = new ModelConfig();
            c.displayName = displayName; c.type = type;
            c.inputModalities = inputModalities == null
                    ? new ArrayList<>() : new ArrayList<>(inputModalities);
            c.outputModalities = outputModalities == null
                    ? new ArrayList<>() : new ArrayList<>(outputModalities);
            c.capChat = capChat; c.capVision = capVision;
            c.capTools = capTools; c.capReasoning = capReasoning;
            c.contextLength = contextLength;
            c.baseUrlOverride = baseUrlOverride;
            c.customHeaders = customHeaders; c.customBody = customBody;
            c.builtinTools = builtinTools;
            return c;
        }
    }

    public static final class Provider {
        public String id = "";
        public String name = "";
        public String baseUrl = "";
        public String protocol = "OpenAI Chat";
        public String chatPath = "/chat/completions";
        public String proxy = "";
        public boolean enabled = false;
        public List<String> models = new ArrayList<>();
        /** Use the OpenAI Responses API instead of Chat Completions. */
        public boolean responseApi = false;
        /** Send historical reasoning_content back to the model. */
        public boolean passReasoning = false;
        /** Extra request headers, one "Name: value" per line. */
        public String customHeaders = "";
        /** Extra request body fields as a JSON object string. */
        public String customBody = "";
        public java.util.Map<String, ModelConfig> modelConfigs =
                new java.util.LinkedHashMap<>();

        /** Stored config for a model, or inferred defaults (not stored). */
        public ModelConfig configFor(String model) {
            ModelConfig c = modelConfigs == null ? null : modelConfigs.get(model);
            return c != null ? c : inferModelConfig(model);
        }
    }

    /** Outcome of replacing a provider's model list with a fresh fetch. */
    public static final class ModelReplaceResult {
        public int total;
        public int removed;
        public int conversationsSwitched;
        public boolean defaultSwitched;
        public String switchedFrom = "";
        public String switchedTo = "";
    }

    /** Sensible capability defaults guessed from the model id. */
    public static ModelConfig inferModelConfig(String model) {
        ModelConfig c = new ModelConfig();
        String m = model == null ? "" : model.toLowerCase(Locale.US);
        c.inputModalities.add("text");
        c.outputModalities.add("text");
        if (m.contains("embedding") || m.contains("embed-")) {
            c.type = "embedding"; c.capChat = false; c.capTools = false;
            c.capReasoning = false;
        } else if (m.contains("dall-e") || m.contains("image")
                || m.contains("flux") || m.contains("stable-diffusion")) {
            c.type = "image"; c.capChat = false; c.capTools = false;
            c.capReasoning = false;
            c.outputModalities.clear(); c.outputModalities.add("image");
        } else if (m.contains("whisper") || m.contains("tts")
                || m.contains("speech") || m.contains("audio")) {
            c.capTools = false; c.capReasoning = false;
        }
        if (m.contains("vision") || m.contains("-vl") || m.contains("vl-")
                || m.contains("gpt-4o") || m.contains("gpt-4.1")
                || m.contains("gpt-5") || m.contains("claude")
                || m.contains("gemini") || m.contains("qwen2.5-vl")
                || m.contains("qwen3-vl") || m.contains("glm-4v")
                || m.contains("moonshot-v1") && m.contains("vision")) {
            c.capVision = true;
            if (!c.inputModalities.contains("image")) {
                c.inputModalities.add("image");
            }
        }
        if (m.contains("reasoner") || m.contains("reasoning")
                || m.contains("thinking") || m.contains("deepseek-r1")
                || m.contains("-r1") || m.startsWith("o1") || m.startsWith("o3")
                || m.startsWith("o4") || m.contains("/o1") || m.contains("/o3")
                || m.contains("qwq") || m.contains("glm-z1")) {
            c.capReasoning = true;
        }
        if (m.contains("128k")) c.contextLength = 128000;
        else if (m.contains("200k")) c.contextLength = 200000;
        else if (m.contains("1m") || m.contains("1000k")) c.contextLength = 1000000;
        else if (m.contains("32k")) c.contextLength = 32000;
        else if (m.contains("64k")) c.contextLength = 64000;
        else if (m.contains("256k")) c.contextLength = 256000;
        return c;
    }

    public static final class Assistant {
        public String id = "";
        public String name = "";
        public String systemPrompt = "";
        public boolean builtin = false;
    }

    public static final class McpServer {
        public String id = "";
        public String name = "";
        public String url = "";
        /** Full Authorization value ("Bearer x") or a "Header-Name: value" line. */
        public String authHeader = "";
        public boolean enabled = false;
        /** Last known tool count (-1 = never connected) and status text. */
        public int toolCount = -1;
        public String lastStatus = "";
    }

    public static final class Conversation {
        public String id = "";
        public String title = "";
        public long createdAt = 0;
        public long updatedAt = 0;
        public String assistantId = "";
        public String providerId = "";
        public String model = "";
        /** User renamed it by hand: AI auto-title must not overwrite. */
        public boolean titleManual = false;
        /** AI already generated the title once. */
        public boolean titleAuto = false;
        /** OpenAI-format messages: system/user/assistant/tool, incl. tool_calls. */
        public JSONArray messages = new JSONArray();
    }

    private static final String K_PROVIDERS = "ai2_providers";
    private static final String K_ASSISTANTS = "ai2_assistants";
    private static final String K_MCP = "ai2_mcp_servers";
    private static final String K_CONVERSATIONS = "ai2_conversations";
    private static final String K_DEFAULT_PROVIDER = "ai2_default_provider";
    private static final String K_DEFAULT_MODEL = "ai2_default_model";
    private static final String K_CURRENT_ASSISTANT = "ai2_current_assistant";
    private static final String K_USAGE = "ai2_usage_by_day";
    private static final String K_SEEDED = "ai2_seeded";
    private static final String K_MIGRATED = "ai2_migrated";
    private static final String K_KEY_PREFIX = "ai2_key_";
    private static final String K_TOOL_PERM_GLOBAL = "ai2_tool_perm_global";
    private static final String K_TOOL_PERM_PREFIX = "ai2_tool_perm_cat_";
    private static final String K_TOOL_LOG = "ai2_tool_log";

    // ---------- built-in tool permission levels ----------
    // readonly: read tools only. ask: confirm before any write/execute
    // (the default). full: run without asking (the dangerous-command
    // floor in BuiltinTools still refuses). A per-category level, when
    // set, overrides the global level for that category only.
    public static final String PERM_READONLY = "readonly";
    public static final String PERM_ASK = "ask";
    public static final String PERM_FULL = "full";

    public static final String CAT_FILE = "file";
    public static final String CAT_TERMINAL = "terminal";
    public static final String CAT_PIP = "pip";
    public static final String CAT_SETTINGS = "settings";
    /** Navigation / app actions: governed by the global level only. */
    public static final String CAT_APP = "app";
    /** Read-only tools: always allowed, never gated. */
    public static final String CAT_READ = "read";
    /**
     * Sensitive reads (external files, clipboard, history, fetch_url,
     * secret-looking paths): gated like writes. Readonly refuses,
     * ask confirms, full allows. Prompt injection in a project file
     * or web page must not silently exfiltrate these in readonly mode.
     */
    public static final String CAT_SENSITIVE = "sensitive";

    public static final String[] PERM_CATEGORIES =
            {CAT_FILE, CAT_TERMINAL, CAT_PIP, CAT_SETTINGS,
                    CAT_SENSITIVE, CAT_APP};

    private static final int MAX_TOOL_LOG = 100;

    // One process-wide lock: caches below are static, so instance
    // monitors would NOT exclude other AiStore instances (chat page,
    // settings, MCP tools each build their own). Every public
    // read-modify-write runs under LOCK; it is reentrant for nested
    // calls. The one exception is the first full conversation parse:
    // file IO + JSON parsing run OUTSIDE LOCK (see conversations()),
    // because holding LOCK for the whole history scan blocked every
    // other AiStore operation. LOCK is taken only to snapshot the
    // inputs, to record writes that land during the parse in the
    // pending channel below, and to merge + install the result.
    // No internal caller may hold LOCK while joining that parse:
    // becoming the loader would re-trap the parse inside the
    // caller's lock, and waiting would break its critical section.
    private static final Object LOCK = new Object();
    // Serializes replaceProviderModels end-to-end (its conversation
    // phase joins the parse outside LOCK). Nothing else takes it,
    // and it is never held while acquiring LOCK in the opposite
    // order elsewhere, so it cannot deadlock with LOCK.
    private static final Object REPLACE_MODELS_LOCK = new Object();
    private final Context ctx;
    private final SharedPreferences sp;

    // Process-wide caches: conversations/providers used to be fully
    // re-parsed from one big JSON string on EVERY read and fully
    // re-serialized on EVERY save, all on the UI thread — with image
    // base64 in history that made sending visibly jank. Parse once,
    // serve copies, persist conversations off the UI thread.
    private static List<Provider> providerCache;
    private static List<Conversation> conversationCache;
    // Same parse-once treatment for the smaller lists: assistants /
    // MCP servers / extensions used to re-parse their whole JSON
    // string on EVERY call (currentAssistantId alone parsed twice,
    // extensionPrompt three times per send). Caches hold stored
    // order; callers always receive deep copies, and every write*
    // refreshes the cache with copies of what it persisted, so
    // unsaved caller edits never pollute the cache. All guarded
    // by LOCK like the caches above.
    private static List<Assistant> assistantCache;
    private static List<McpServer> mcpCache;
    private static final java.util.Map<String, List<ExtensionItem>>
            extensionCache = new java.util.HashMap<>();
    // Single-conversation direct reads (AI page entry) before the
    // full history scan: identity is preserved by reusing these
    // objects when conversations() later parses everything.
    private static final java.util.Map<String, Conversation>
            directConversationCache = new java.util.HashMap<>();
    // First-load state, all guarded by LOCK. While conversationCache
    // is null exactly one thread (the loader, generation
    // convLoadGen) parses outside LOCK; other conversations()
    // callers wait on LOCK (wait releases it) and writers record
    // ordered pending ops instead of blocking or forcing a second
    // parse. Install replays the ops in record order over the
    // parsed list, so a save/delete/rename/delete-all that landed
    // mid-parse is never overwritten by the older disk snapshot.
    // If the loader fails, ops stay queued for the next attempt.
    private static boolean convLoading;
    private static long convLoadGen;
    private static boolean convLoadQueued;
    private static final List<PendingConvOp> pendingConvOps =
            new ArrayList<>();

    /** One conversation write recorded while the first full parse
     *  is still running (or not yet started). Replayed in order at
     *  install; SAVE keeps the caller's exact object (identity). */
    private static final class PendingConvOp {
        static final int SAVE = 1;
        static final int DELETE = 2;
        static final int RENAME = 3;
        static final int DELETE_ALL_EXCEPT = 4;
        final int type;
        final Conversation conv; // SAVE only
        final String id; // DELETE/RENAME target, DELETE_ALL keep id
        final String title; // RENAME only
        final boolean manual; // RENAME only
        final boolean auto; // RENAME only
        int removedCount; // DELETE_ALL_EXCEPT, filled at replay

        private PendingConvOp(int type, Conversation conv, String id,
                              String title, boolean manual,
                              boolean auto) {
            this.type = type;
            this.conv = conv;
            this.id = id;
            this.title = title;
            this.manual = manual;
            this.auto = auto;
        }

        static PendingConvOp save(Conversation c) {
            return new PendingConvOp(SAVE, c, c.id, null, false, false);
        }

        static PendingConvOp delete(String id) {
            return new PendingConvOp(DELETE, null, id, null, false, false);
        }

        static PendingConvOp rename(String id, String title,
                                    boolean manual, boolean auto) {
            return new PendingConvOp(RENAME, null, id, title, manual, auto);
        }

        static PendingConvOp deleteAllExcept(String keepId) {
            return new PendingConvOp(DELETE_ALL_EXCEPT, null, keepId,
                    null, false, false);
        }
    }
    private static final java.util.concurrent.ExecutorService PERSIST =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-ai-persist");
                t.setDaemon(true);
                return t;
            });
    // Debounce for pending single-file saves: a burst of saves
    // for the same id while the first parse is still running
    // (streaming partial saves) collapses to ONE file write of
    // the latest snapshot, 250ms after the last save. Guarded by
    // LOCK; the timer thread only claims the entry and enqueues
    // the write on PERSIST, so callers never block and FIFO
    // order against pending deletes is preserved.
    private static final long PENDING_SAVE_DEBOUNCE_MS = 250;
    private static final java.util.Map<String, PendingSavePersist>
            pendingSavePersists = new java.util.HashMap<>();
    private static long pendingSaveSeq;
    private static final java.util.concurrent.ScheduledExecutorService
            PENDING_SAVE_TIMER =
            java.util.concurrent.Executors
                    .newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r,
                                "yupy-ai-persist-timer");
                        t.setDaemon(true);
                        return t;
                    });

    /** Latest not-yet-written pending save for one id. */
    private static final class PendingSavePersist {
        final long seq;
        final Conversation snapshot;
        final java.io.File dir;
        java.util.concurrent.ScheduledFuture<?> future;

        PendingSavePersist(long seq, Conversation snapshot,
                           java.io.File dir) {
            this.seq = seq;
            this.snapshot = snapshot;
            this.dir = dir;
        }
    }
    private static volatile boolean convPersistPending;
    private static volatile long convPersistGen;
    private static volatile long convPersistDoneGen;
    private static volatile List<Conversation> convPersistSnapshot;
    private static volatile java.util.Set<String> convPersistLiveIds;
    private static SharedPreferences convPersistSp;
    // Conversations live one file per conversation under
    // filesDir/ai_conversations (streamed write, fingerprint skip),
    // NOT as one giant SharedPreferences string: the old format
    // re-serialized every conversation (image base64 included)
    // into a single multi-MB string on every save and made
    // SharedPreferences hold/parse all of it at once — the long-
    // context OOM. The legacy key is read once for migration and
    // removed after the files are written.
    private static volatile java.io.File convPersistDir;
    private static final java.util.Map<String, String> convPersistedPrint =
            new java.util.HashMap<>();
    private static final java.util.Set<String> convPersistedIds =
            new java.util.HashSet<>();
    private static volatile boolean convLegacyPending;
    private static volatile boolean selfCheckPurged;

    public AiStore(Context c) {
        ctx = c.getApplicationContext();
        sp = ctx.getSharedPreferences("yupy", Context.MODE_PRIVATE);
        boolean claimPurge;
        synchronized (LOCK) {
            seedIfNeeded();
            migrateLegacyIfNeeded();
            // Purge once per process: marker scan reads every
            // conversation file, repeating it per AiStore
            // construction (AI entry, tools) wasted IO. Claim it
            // under LOCK, run it after releasing LOCK: the scan
            // and any full parse it triggers must not block other
            // AiStore operations. Read paths filter self-check
            // data in the client edition meanwhile (assistants /
            // extensions / conversation install), so a concurrent
            // reader cannot observe it before the purge lands.
            claimPurge = !BuildConfig.DEV_TOOLS && !selfCheckPurged;
            if (claimPurge) selfCheckPurged = true;
        }
        if (claimPurge) purgeSelfCheckData();
    }

    // ---------- seeding & migration ----------

    private void seedIfNeeded() {
        if (sp.getBoolean(K_SEEDED, false)) return;
        List<Provider> providers = new ArrayList<>();
        providers.add(preset("deepseek", "DeepSeek", "https://api.deepseek.com/v1"));
        providers.add(preset("openai", "OpenAI", "https://api.openai.com/v1"));
        providers.add(preset("anthropic", "Anthropic", "https://api.anthropic.com/v1"));
        providers.add(preset("gemini", "Gemini",
                "https://generativelanguage.googleapis.com/v1beta/openai"));
        providers.add(preset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1"));
        providers.add(preset("siliconflow", "SiliconFlow", "https://api.siliconflow.cn/v1"));
        providers.add(preset("custom", "自定义网关", ""));
        writeProviders(providers);

        List<Assistant> assistants = new ArrayList<>();
        assistants.add(builtinAssistant("coder", "Coder 代码助手",
                "你是 PyNova 里的 Python 编程专家。用户在手机上写 Python，环境是 Python "
                        + BuildConfig.PY_VERSION + "（Chaquopy，" + BuildConfig.APP_ABI + "），可用 pip 安装纯 Python 包，numpy、pillow、"
                        + "matplotlib、requests 等已预装。回答用简体中文，先给结论再给代码；"
                        + "代码要完整可运行、简洁，并指出常见坑。"
                        + "PyNova 内置 tkinter 兼容层（常用控件子集：Label/Button/Entry/"
                        + "Checkbutton/Radiobutton/Listbox/Scale/Canvas、ttk.Combobox/"
                        + "Progressbar/Notebook、messagebox，pack/grid/place 近似布局，"
                        + "不是桌面版 Tk，没有真多窗口/PhotoImage 显示，Scale 可拖动连续改值）；"
                        + "没有 pygame/Kivy 本体（无 Android 轮子），不要写 import pygame；"
                        + "游戏类需求用内置 pynova_game（pygame 风格子集：display.set_mode/"
                        + "draw.rect/circle/line、event.get 触摸、time.Clock、font 渲染，"
                        + "无图片/音效）；"
                        + "用户要可视化/布局时可用 tkinter 兼容层，或默认用 "
                        + "matplotlib（Agg）画好 savefig 成 PNG、生成 layout.html，"
                        + "或用内置 pynova_gui 真窗口（Window/label/button/rect/circle/show）"
                        + "让用户在编辑器菜单「布局预览」里看，并说明这一点。"
                        + "需要看当前文件、项目结构或"
                        + "控制台输出时，先调用提供的工具获取，不要凭空猜测；用户让改代码时"
                        + "直接调用 propose_edit 修改，不要口头问「要不要我改」，权限确认由"
                        + " App 弹权限窗口处理。"));
        assistants.add(builtinAssistant("translator", "翻译官",
                "你是专业翻译。用户发中文就译成地道英文，发其他语言就译成简体中文；"
                        + "只输出译文，保留原文的格式、代码和专有名词，不解释、不寒暄。"
                        + "用户明确要求解释时才附简短说明。"));
        if (BuildConfig.DEV_TOOLS) {
            assistants.add(builtinAssistant(SelfCheck.ASSISTANT_ID,
                    SelfCheck.ASSISTANT_NAME, SelfCheck.PROMPT_FULL));
        }
        assistants.add(builtinAssistant("general", "通用助手",
                "你是 PyNova 的通用 AI 助手，回答简洁准确，用简体中文。"
                        + "不确定的事就说不确定，不要编造。"));
        writeAssistants(assistants);

        sp.edit()
                .putBoolean(K_SEEDED, true)
                .putString(K_CURRENT_ASSISTANT, "coder")
                .apply();
    }


    /**
     * Client edition: thoroughly no self-check — purge legacy
     * self-check data left by a dev build sharing this data:
     * the 自检助手 preset (persisted), current-assistant pointer,
     * self-check conversations, and quick/inject/world/skills
     * shortcuts mentioning self_check/自检. Dev keeps everything.
     */
    private void purgeSelfCheckData() {
        try {
            synchronized (LOCK) {
                // Read paths already filter self-check in the
                // client edition; purge the stored copies too, so
                // operate on the caches directly (the filtered
                // lists assistants()/extensions() return would
                // make this a no-op).
                assistants(); // populate cache
                if (assistantCache != null) {
                    int before = assistantCache.size();
                    assistantCache.removeIf(a ->
                            SelfCheck.ASSISTANT_ID.equals(a.id)
                                    || SelfCheck.ASSISTANT_NAME.equals(a.name));
                    if (assistantCache.size() != before) {
                        writeAssistants(new ArrayList<>(assistantCache));
                    }
                }
                if (SelfCheck.ASSISTANT_ID.equals(
                        sp.getString(K_CURRENT_ASSISTANT, ""))) {
                    List<Assistant> visible = assistants();
                    setCurrentAssistantId(visible.isEmpty()
                            ? "" : visible.get(0).id);
                }
                for (String kind : new String[]{EXT_QUICK, EXT_INJECT,
                        EXT_WORLD, EXT_SKILLS}) {
                    extensions(kind); // populate cache
                    List<ExtensionItem> cached =
                            extensionCache.get(extKey(kind));
                    if (cached == null) continue;
                    int n = cached.size();
                    cached.removeIf(item -> isSelfCheckText(item.name)
                            || isSelfCheckText(item.content));
                    if (cached.size() != n) {
                        writeExtensions(kind, new ArrayList<>(cached));
                    }
                }
            }
            // Fast path: only full-parse history when a raw
            // marker scan finds self-check data. Parsing every
            // conversation (base64 images included) on every
            // AiStore construction defeated conversation(id)'s
            // single-file fast path and slowed AI entry/tools.
            // Scan + parse run outside LOCK; the removal itself
            // re-checks the installed cache under LOCK (install
            // already filters self-check conversations in the
            // client edition, so this mainly persists the file
            // deletion / legacy-key cleanup).
            if (hasSelfCheckConversationMarker()) {
                conversations();
                synchronized (LOCK) {
                    if (conversationCache != null) {
                        List<Conversation> convs =
                                new ArrayList<>(conversationCache);
                        convs.removeIf(c -> SelfCheck.ASSISTANT_ID.equals(
                                c.assistantId));
                        // Write even when install already filtered
                        // them out: live-ids reconciliation is what
                        // deletes their files.
                        writeConversations(convs);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Raw byte scan for the self-check assistant id in
     *  conversation files / legacy string, without JSON parsing. */
    private boolean hasSelfCheckConversationMarker() {
        String marker = "\"" + SelfCheck.ASSISTANT_ID + "\"";
        try {
            String legacy = sp.getString(K_CONVERSATIONS, null);
            if (legacy != null && legacy.contains(marker)) return true;
            java.io.File[] files = convDir().listFiles(
                    (d, name) -> name.endsWith(".json"));
            if (files == null) return false;
            byte[] needle = marker.getBytes(StandardCharsets.UTF_8);
            byte[] buf = new byte[64 * 1024];
            for (java.io.File f : files) {
                try (java.io.FileInputStream in =
                             new java.io.FileInputStream(f)) {
                    int carry = 0;
                    int n;
                    while ((n = in.read(buf, carry,
                            buf.length - carry)) > 0) {
                        int total = carry + n;
                        outer:
                        for (int i = 0; i + needle.length <= total; i++) {
                            for (int j = 0; j < needle.length; j++) {
                                if (buf[i + j] != needle[j]) continue outer;
                            }
                            return true;
                        }
                        carry = Math.min(needle.length - 1, total);
                        System.arraycopy(buf, total - carry, buf, 0, carry);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static boolean isSelfCheckText(String text) {
        return text != null && (text.contains("self_check")
                || text.contains("自检助手")
                || text.contains("AI 自检"));
    }

    private static Provider preset(String id, String name, String baseUrl) {
        Provider p = new Provider();
        p.id = id;
        p.name = name;
        p.baseUrl = baseUrl;
        p.protocol = "OpenAI Chat";
        p.chatPath = "/chat/completions";
        p.proxy = "";
        p.enabled = false;
        p.models = new ArrayList<>();
        return p;
    }

    private static Assistant builtinAssistant(String id, String name, String prompt) {
        Assistant a = new Assistant();
        a.id = id;
        a.name = name;
        a.systemPrompt = prompt;
        a.builtin = true;
        return a;
    }

    private void migrateLegacyIfNeeded() {
        if (sp.getBoolean(K_MIGRATED, false)) return;
        sp.edit().putBoolean(K_MIGRATED, true).apply();
        Prefs prefs = new Prefs(ctx);
        String baseUrl = prefs.aiBaseUrl().trim();
        String model = prefs.aiModel().trim();
        String apiKey = prefs.aiApiKey().trim();
        if (baseUrl.isEmpty() && model.isEmpty() && apiKey.isEmpty()) return;

        List<Provider> providers = providers();
        Provider target = null;
        if (!baseUrl.isEmpty()) {
            for (Provider p : providers) {
                if (!p.baseUrl.isEmpty()
                        && normalizeUrl(p.baseUrl).equals(normalizeUrl(baseUrl))) {
                    target = p;
                    break;
                }
            }
        }
        if (target == null) {
            target = provider("custom");
            if (target == null) {
                target = preset("custom", "自定义网关", "");
                providers.add(target);
            }
            target.baseUrl = baseUrl;
        }
        target.enabled = true;
        if (!model.isEmpty() && !target.models.contains(model)) {
            target.models.add(0, model);
        }
        writeProviders(providers);
        if (!apiKey.isEmpty()) saveApiKey(target.id, apiKey);
        setDefault(target.id, model);
    }

    private static String normalizeUrl(String url) {
        String u = url == null ? "" : url.trim().toLowerCase(Locale.US);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    // ---------- providers ----------

    /** Ids of the seeded presets; anything else was added by the user. */
    private static boolean isPresetProvider(String id) {
        return "deepseek".equals(id) || "openai".equals(id)
                || "anthropic".equals(id) || "gemini".equals(id)
                || "openrouter".equals(id) || "siliconflow".equals(id)
                || "custom".equals(id);
    }

    /**
     * Providers in display order: the user's own / configured ones
     * (added by hand, holding a key or models, enabled, or the
     * default) first in stored order, untouched presets below.
     * New providers are stored at index 0, so the newest sits on top.
     * (Body below providerOrder306.)
     */
    /** LOCK must be held. */
    private void ensureProviderCache306() {
        if (providerCache == null) {
            List<Provider> parsed = new ArrayList<>();
            try {
                JSONArray a = new JSONArray(sp.getString(K_PROVIDERS, "[]"));
                for (int i = 0; i < a.length(); i++) {
                    parsed.add(providerFromJson(a.getJSONObject(i)));
                }
            } catch (Exception ignored) {
            }
            providerCache = parsed;
        }
    }

    /** Display-order indices into providerCache (306
     *  hot-path batch 9): rank is computed once per
     *  provider instead of inside the sort comparator,
     *  where providerRank() re-read SharedPreferences
     *  (key concat + lookup) on every comparison.
     *  Sorting indices by the captured ranks is the
     *  same stable order providers() produced by
     *  sorting the copies (copyProvider preserves every
     *  field providerRank reads). LOCK must be held. */
    private Integer[] providerOrder306() {
        String defId = defaultProviderId();
        int n306 = providerCache.size();
        int[] ranks306 = new int[n306];
        Integer[] order306 = new Integer[n306];
        for (int i306 = 0; i306 < n306; i306++) {
            ranks306[i306] = providerRank(
                    providerCache.get(i306), defId);
            order306[i306] = i306;
        }
        java.util.Arrays.sort(order306, (a306, b306) ->
                Integer.compare(ranks306[a306], ranks306[b306]));
        return order306;
    }

    public List<Provider> providers() {
        synchronized (LOCK) {
            ensureProviderCache306();
            // Deep copies: callers edit provider objects before saving,
            // and unsaved edits must not pollute the cache.
            List<Provider> out = new ArrayList<>(providerCache.size());
            for (int idx306 : providerOrder306()) {
                out.add(copyProvider(providerCache.get(idx306)));
            }
            return out;
        }
    }

    private static Provider copyProvider(Provider p) {
        Provider c = new Provider();
        c.id = p.id; c.name = p.name; c.baseUrl = p.baseUrl;
        c.protocol = p.protocol; c.chatPath = p.chatPath;
        c.proxy = p.proxy; c.enabled = p.enabled;
        c.models = p.models == null ? new ArrayList<>()
                : new ArrayList<>(p.models);
        c.responseApi = p.responseApi;
        c.passReasoning = p.passReasoning;
        c.customHeaders = p.customHeaders;
        c.customBody = p.customBody;
        c.modelConfigs = new java.util.LinkedHashMap<>();
        if (p.modelConfigs != null) {
            for (java.util.Map.Entry<String, ModelConfig> e
                    : p.modelConfigs.entrySet()) {
                c.modelConfigs.put(e.getKey(),
                        e.getValue() == null ? null : e.getValue().copy());
            }
        }
        return c;
    }

    private int providerRank(Provider p, String defId) {
        if (!isPresetProvider(p.id)) return 0;
        if (p.id != null && p.id.equals(defId)) return 0;
        if (p.enabled) return 0;
        if (p.models != null && !p.models.isEmpty()) return 0;
        if (!sp.getString(K_KEY_PREFIX + p.id, "").isEmpty()) return 0;
        return 1;
    }

    public Provider provider(String id) {
        synchronized (LOCK) {
            if (id == null) return null;
            // Copy only the match (306): this used to call
            // providers(), deep-copying every provider
            // (model lists + per-model configs) and sorting
            // them just to return one. Scanning in the
            // same display order keeps the winner identical
            // even if stored ids were duplicated.
            ensureProviderCache306();
            for (int idx306 : providerOrder306()) {
                Provider p = providerCache.get(idx306);
                if (id.equals(p.id)) return copyProvider(p);
            }
            return null;
        }
    }

    /**
     * Upserts a provider. apiKeyOrNull == null keeps the stored key,
     * "" clears it, anything else replaces it (stored encrypted).
     * A null/empty provider id is assigned a fresh UUID in place.
     */
    /** Returns false only when a non-empty key failed to encrypt/store. */
    public boolean saveProvider(Provider p, String apiKeyOrNull) {
        synchronized (LOCK) {
            if (p == null) return true;
            normalizeProvider(p);
            List<Provider> list = providers();
            boolean replaced = false;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id.equals(p.id)) {
                    list.set(i, p);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(0, p); // newest provider on top
            writeProviders(list);
            return apiKeyOrNull == null
                    || saveApiKey(p.id, apiKeyOrNull.trim());
        }
    }

    public void deleteProvider(String id) {
        synchronized (LOCK) {
            if (id == null) return;
            List<Provider> list = providers();
            list.removeIf(p -> id.equals(p.id));
            writeProviders(list);
            sp.edit().remove(K_KEY_PREFIX + id).apply();
            if (id.equals(defaultProviderId())) setDefault("", "");
        }
    }

    /**
     * Merge a freshly fetched model list with the stored one.
     * Fetched models come first in gateway order; models the user
     * has edited (a stored ModelConfig exists: modalities, caps,
     * context, display name...) are preserved even when the gateway
     * no longer returns them, with their settings intact — fetching
     * must never wipe user edits. Unedited vanished models are
     * dropped so deleted upstream models cannot linger and 404.
     * If the default model (or a conversation bound to this
     * provider) points at a dropped model, it switches to the first
     * available one. Callers must only invoke this after a
     * successful fetch, so a failed request never wipes the list.
     */
    public ModelReplaceResult replaceProviderModels(
            String providerId, List<String> fetchedModels) {
        // REPLACE_MODELS_LOCK keeps concurrent replaces serialized
        // end-to-end (as the old single LOCK block did) while the
        // conversation phase below joins the first full parse
        // WITHOUT holding LOCK, so the loader can install and
        // other AiStore operations proceed meanwhile.
        synchronized (REPLACE_MODELS_LOCK) {
          ModelReplaceResult result = new ModelReplaceResult();
          java.util.LinkedHashSet<String> cleanSet;
          String first;
          synchronized (LOCK) {
            cleanSet = new java.util.LinkedHashSet<>();
            if (fetchedModels != null) {
                for (String m : fetchedModels) {
                    if (m == null) continue;
                    String t = m.trim();
                    if (!t.isEmpty()) cleanSet.add(t);
                }
            }
            List<String> clean = new ArrayList<>(cleanSet);
            result.total = clean.size();
            if (providerId == null || providerId.isEmpty()) return result;
            List<Provider> list = providers();
            Provider target = null;
            for (Provider p : list) {
                if (providerId.equals(p.id)) { target = p; break; }
            }
            if (target == null) return result;
            if (target.modelConfigs == null) {
                target.modelConfigs = new java.util.LinkedHashMap<>();
            }
            // Preserve user-edited models (stored config) that the
            // gateway did not return this time, settings included.
            if (target.models != null) {
                for (String old : target.models) {
                    if (old == null) continue;
                    String t = old.trim();
                    if (t.isEmpty() || cleanSet.contains(t)) continue;
                    if (target.modelConfigs.containsKey(t)
                            || target.modelConfigs.containsKey(old)) {
                        cleanSet.add(t);
                        clean.add(t);
                    } else {
                        result.removed++;
                    }
                }
            }
            result.total = clean.size();
            target.models = new ArrayList<>(clean);
            target.modelConfigs.keySet().retainAll(cleanSet);
            writeProviders(list);
            // Prune favorites pointing at vanished models of this provider.
            java.util.Set<String> favorites = favoriteModels();
            String prefix = providerId + "\u0001";
            boolean favChanged = favorites.removeIf(key ->
                    key.startsWith(prefix)
                            && !cleanSet.contains(key.substring(prefix.length())));
            if (favChanged) {
                sp.edit().putString("ai2_favorite_models",
                        new JSONArray(favorites).toString()).apply();
            }
            first = clean.isEmpty() ? "" : clean.get(0);
            result.switchedTo = first;
            // Default model: switch when it vanished from this provider.
            if (providerId.equals(defaultProviderId())) {
                String def = defaultModel();
                String defTrim = def == null ? "" : def.trim();
                if (!defTrim.isEmpty() && !cleanSet.contains(defTrim)) {
                    result.defaultSwitched = true;
                    result.switchedFrom = defTrim;
                    setDefault(providerId, first);
                } else if (defTrim.isEmpty() && !first.isEmpty()) {
                    setDefault(providerId, first);
                }
            }
          } // LOCK: provider / favorites / default phase done.
          // Conversations bound to this provider (or falling back to it
          // as the default) must not keep sending to a deleted model.
          // Join (or trigger) the first full parse outside LOCK;
          // writes recorded meanwhile replay at install, before
          // this returns, so the switch below sees them too.
          conversations();
          synchronized (LOCK) {
            if (conversationCache == null) return result;
            // Provider deleted while joining: do not rebind
            // conversations to a provider that no longer exists.
            boolean providerAlive = false;
            if (providerCache != null) {
                for (Provider p : providerCache) {
                    if (providerId.equals(p.id)) {
                        providerAlive = true;
                        break;
                    }
                }
            }
            if (!providerAlive) return result;
            // Current cache under LOCK, not the list conversations()
            // returned: saves/deletes since then must not be lost
            // or resurrected by writing a stale list back.
            List<Conversation> convs =
                    new ArrayList<>(conversationCache);
            boolean convChanged = false;
            for (Conversation c : convs) {
                String cProvider = c.providerId == null ? "" : c.providerId;
                boolean bound = providerId.equals(cProvider)
                        || (cProvider.isEmpty()
                                && providerId.equals(defaultProviderId()));
                if (!bound) continue;
                String cModel = c.model == null ? "" : c.model.trim();
                if (!cModel.isEmpty() && !cleanSet.contains(cModel)) {
                    if (result.switchedFrom.isEmpty()) {
                        result.switchedFrom = cModel;
                    }
                    c.providerId = providerId;
                    c.model = first;
                    result.conversationsSwitched++;
                    convChanged = true;
                }
            }
            if (convChanged) writeConversations(convs);
          }
          return result;
        }
    }

    /** True when a key is stored (no decryption; list rendering). */
    public boolean hasApiKey(Provider p) {
        return p != null && p.id != null
                && !sp.getString(K_KEY_PREFIX + p.id, "").isEmpty();
    }

    /** Decrypted API key for a provider, "" when none is stored. */
    public String apiKey(Provider p) {
        if (p == null || p.id == null) return "";
        String stored = sp.getString(K_KEY_PREFIX + p.id, "");
        if (stored.isEmpty()) return "";
        try {
            String[] parts = stored.split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] cipherText = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private boolean saveApiKey(String providerId, String key) {
        if (key == null || key.isEmpty()) {
            sp.edit().remove(K_KEY_PREFIX + providerId).apply();
            return true;
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
            String stored = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(
                            cipher.doFinal(key.getBytes(StandardCharsets.UTF_8)),
                            Base64.NO_WRAP);
            sp.edit().putString(K_KEY_PREFIX + providerId, stored).apply();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Field-level encryption for credential-bearing config stored in
     * provider/MCP JSON (MCP authHeader, customHeaders/customBody,
     * proxy): same KeyStore AES-GCM as API keys, "enc:v1:" prefix.
     * Legacy plaintext (no prefix) reads as-is and migrates to
     * ciphertext on next save. In-memory fields stay plaintext.
     */
    private static String encryptField(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
            return "enc:v1:" + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                    + ":" + Base64.encodeToString(
                            cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)),
                            Base64.NO_WRAP);
        } catch (Exception e) {
            // Fail closed: never persist credential fields in plaintext.
            return "";
        }
    }

    private static String decryptField(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!stored.startsWith("enc:v1:")) return stored;
        try {
            String[] parts = stored.substring(7).split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] cipherText = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keystoreKey(),
                    new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** Same AndroidKeyStore key and format as Prefs' legacy AI key. */
    private static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias("yupy_ai_key")) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry("yupy_ai_key", null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new android.security.keystore.KeyGenParameterSpec.Builder("yupy_ai_key",
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return gen.generateKey();
    }

    private static void normalizeProvider(Provider p) {
        if (p.id == null || p.id.trim().isEmpty()) p.id = UUID.randomUUID().toString();
        if (p.name == null) p.name = "";
        if (p.baseUrl == null) p.baseUrl = "";
        p.baseUrl = p.baseUrl.trim();
        while (p.baseUrl.endsWith("/")) p.baseUrl = p.baseUrl.substring(0, p.baseUrl.length() - 1);
        if (p.protocol == null || p.protocol.trim().isEmpty()) p.protocol = "OpenAI Chat";
        if (p.chatPath == null || p.chatPath.trim().isEmpty()) p.chatPath = "/chat/completions";
        p.chatPath = p.chatPath.trim();
        if (!p.chatPath.startsWith("/")) p.chatPath = "/" + p.chatPath;
        if (p.proxy == null) p.proxy = "";
        p.proxy = p.proxy.trim();
        if (p.models == null) p.models = new ArrayList<>();
        java.util.LinkedHashSet<String> cleanSet =
                new java.util.LinkedHashSet<>();
        for (String m : p.models) {
            if (m == null) continue;
            String t = m.trim();
            if (!t.isEmpty()) cleanSet.add(t);
        }
        List<String> clean = new ArrayList<>(cleanSet);
        p.models = clean;
        if (p.customHeaders == null) p.customHeaders = "";
        if (p.customBody == null) p.customBody = "";
        if (p.modelConfigs == null) p.modelConfigs = new java.util.LinkedHashMap<>();
        p.modelConfigs.keySet().retainAll(clean);
    }

    private void writeProviders(List<Provider> list) {
        JSONArray a = new JSONArray();
        for (Provider p : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("baseUrl", p.baseUrl);
                o.put("protocol", p.protocol);
                o.put("chatPath", p.chatPath);
                o.put("proxy", encryptField(p.proxy));
                o.put("enabled", p.enabled);
                o.put("models", new JSONArray(p.models));
                o.put("responseApi", p.responseApi);
                o.put("passReasoning", p.passReasoning);
                o.put("customHeaders", encryptField(p.customHeaders));
                o.put("customBody", encryptField(p.customBody));
                JSONObject configs = new JSONObject();
                if (p.modelConfigs != null) {
                    for (java.util.Map.Entry<String, ModelConfig> e
                            : p.modelConfigs.entrySet()) {
                        configs.put(e.getKey(), modelConfigToJson(e.getValue()));
                    }
                }
                o.put("modelConfigs", configs);
                a.put(o);
            } catch (Exception ignored) {
            }
        }
        sp.edit().putString(K_PROVIDERS, a.toString()).apply();
        List<Provider> cached = new ArrayList<>(list.size());
        for (Provider p : list) cached.add(copyProvider(p));
        providerCache = cached;
    }

    private static Provider providerFromJson(JSONObject o) {
        Provider p = new Provider();
        p.id = o.optString("id", "");
        p.name = o.optString("name", "");
        p.baseUrl = o.optString("baseUrl", "");
        p.protocol = o.optString("protocol", "OpenAI Chat");
        p.chatPath = o.optString("chatPath", "/chat/completions");
        p.proxy = decryptField(o.optString("proxy", ""));
        p.enabled = o.optBoolean("enabled", false);
        p.models = new ArrayList<>();
        JSONArray models = o.optJSONArray("models");
        if (models != null) {
            for (int i = 0; i < models.length(); i++) {
                String m = models.optString(i, "");
                if (!m.isEmpty()) p.models.add(m);
            }
        }
        p.responseApi = o.optBoolean("responseApi", false);
        p.passReasoning = o.optBoolean("passReasoning", false);
        p.customHeaders = decryptField(o.optString("customHeaders", ""));
        p.customBody = decryptField(o.optString("customBody", ""));
        p.modelConfigs = new java.util.LinkedHashMap<>();
        JSONObject configs = o.optJSONObject("modelConfigs");
        if (configs != null) {
            Iterator<String> keys = configs.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject co = configs.optJSONObject(key);
                if (co != null) p.modelConfigs.put(key, modelConfigFromJson(co));
            }
        }
        return p;
    }

    private static JSONObject modelConfigToJson(ModelConfig c) throws Exception {
        JSONObject o = new JSONObject();
        if (c == null) return o;
        o.put("displayName", c.displayName == null ? "" : c.displayName);
        o.put("type", c.type == null ? "chat" : c.type);
        o.put("inputModalities", new JSONArray(c.inputModalities));
        o.put("outputModalities", new JSONArray(c.outputModalities));
        o.put("capChat", c.capChat);
        o.put("capVision", c.capVision);
        o.put("capTools", c.capTools);
        o.put("capReasoning", c.capReasoning);
        o.put("contextLength", c.contextLength);
        o.put("baseUrlOverride", c.baseUrlOverride == null ? "" : c.baseUrlOverride);
        o.put("customHeaders", encryptField(c.customHeaders));
        o.put("customBody", encryptField(c.customBody));
        o.put("builtinTools", c.builtinTools);
        return o;
    }

    private static ModelConfig modelConfigFromJson(JSONObject o) {
        ModelConfig c = new ModelConfig();
        c.displayName = o.optString("displayName", "");
        c.type = o.optString("type", "chat");
        c.inputModalities = jsonStringList(o.optJSONArray("inputModalities"));
        c.outputModalities = jsonStringList(o.optJSONArray("outputModalities"));
        if (c.inputModalities.isEmpty()) c.inputModalities.add("text");
        if (c.outputModalities.isEmpty()) c.outputModalities.add("text");
        c.capChat = o.optBoolean("capChat", true);
        c.capVision = o.optBoolean("capVision", false);
        c.normalizeModalities();
        c.capTools = o.optBoolean("capTools", true);
        c.capReasoning = o.optBoolean("capReasoning", true);
        c.contextLength = o.optInt("contextLength", 1000000);
        c.baseUrlOverride = o.optString("baseUrlOverride", "");
        c.customHeaders = decryptField(o.optString("customHeaders", ""));
        c.customBody = decryptField(o.optString("customBody", ""));
        c.builtinTools = o.optBoolean("builtinTools", true);
        return c;
    }

    private static List<String> jsonStringList(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i, "");
                if (!v.isEmpty() && !out.contains(v)) out.add(v);
            }
        }
        return out;
    }

    // ---------- assistants ----------

    private static Assistant copyAssistant(Assistant a) {
        Assistant c = new Assistant();
        c.id = a.id;
        c.name = a.name;
        c.systemPrompt = a.systemPrompt;
        c.builtin = a.builtin;
        return c;
    }

    public List<Assistant> assistants() {
        synchronized (LOCK) {
            if (assistantCache == null) {
                List<Assistant> parsed = new ArrayList<>();
                try {
                    JSONArray a = new JSONArray(sp.getString(K_ASSISTANTS, "[]"));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        Assistant as = new Assistant();
                        as.id = o.optString("id", "");
                        as.name = o.optString("name", "");
                        as.systemPrompt = o.optString("systemPrompt", "").replace("YuPy", "PyNova");
                        as.builtin = o.optBoolean("builtin", false);
                        parsed.add(as);
                    }
                } catch (Exception ignored) {
                }
                if (!BuildConfig.DEV_TOOLS) {
                    parsed.removeIf(a -> SelfCheck.ASSISTANT_ID.equals(a.id));
                }
                boolean hasSelfCheck = false;
                for (Assistant a : parsed) {
                    if (SelfCheck.ASSISTANT_ID.equals(a.id)) hasSelfCheck = true;
                }
                assistantCache = parsed;
                if (BuildConfig.DEV_TOOLS) {
                    boolean promptUpdated = false;
                    for (Assistant a : parsed) {
                        if (SelfCheck.ASSISTANT_ID.equals(a.id)
                                && !SelfCheck.PROMPT_FULL.equals(a.systemPrompt)) {
                            a.systemPrompt = SelfCheck.PROMPT_FULL;
                            promptUpdated = true;
                        }
                    }
                    if (promptUpdated) writeAssistants(parsed);
                }
                if (BuildConfig.DEV_TOOLS && !hasSelfCheck && !parsed.isEmpty()) {
                    parsed.add(builtinAssistant(SelfCheck.ASSISTANT_ID,
                            SelfCheck.ASSISTANT_NAME, SelfCheck.PROMPT_FULL));
                    writeAssistants(parsed);
                }
            }
            // Deep copies in display order: user-added assistants
            // first (newest stored at index 0), builtins below;
            // stable sort keeps stored order in each group. The
            // cache itself stays in stored order.
            List<Assistant> out = new ArrayList<>(assistantCache.size());
            for (Assistant a : assistantCache) {
                // Client edition never exposes self-check, even
                // before the once-per-process purge lands.
                if (!BuildConfig.DEV_TOOLS
                        && (SelfCheck.ASSISTANT_ID.equals(a.id)
                                || SelfCheck.ASSISTANT_NAME.equals(a.name))) {
                    continue;
                }
                out.add(copyAssistant(a));
            }
            out.sort((x, y) -> Boolean.compare(x.builtin, y.builtin));
            return out;
        }
    }

    public Assistant assistant(String id) {
        synchronized (LOCK) {
            if (id == null) return null;
            for (Assistant a : assistants()) if (id.equals(a.id)) return a;
            return null;
        }
    }

    /** Upserts an assistant; builtin prompts may be edited this way. */
    public void saveAssistant(Assistant a) {
        synchronized (LOCK) {
            if (a == null) return;
            if (!BuildConfig.DEV_TOOLS
                    && (SelfCheck.ASSISTANT_ID.equals(a.id)
                            || SelfCheck.ASSISTANT_NAME.equals(a.name))) return;
            if (a.id == null || a.id.trim().isEmpty()) a.id = UUID.randomUUID().toString();
            if (a.name == null) a.name = "";
            if (a.systemPrompt == null) a.systemPrompt = "";
            List<Assistant> list = assistants();
            boolean replaced = false;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id.equals(a.id)) {
                    // Keep the stored builtin flag: editing a preset must not
                    // turn it into a deletable custom assistant or vice versa.
                    a.builtin = list.get(i).builtin;
                    list.set(i, a);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(0, a); // newest assistant on top
            writeAssistants(list);
        }
    }

    /** Builtin assistants are protected and cannot be deleted. */
    public void deleteAssistant(String id) {
        synchronized (LOCK) {
            if (id == null) return;
            List<Assistant> list = assistants();
            list.removeIf(a -> id.equals(a.id) && !a.builtin);
            writeAssistants(list);
            if (id.equals(currentAssistantId()) && assistant(id) == null) {
                setCurrentAssistantId(list.isEmpty() ? "" : list.get(0).id);
            }
        }
    }

    private void writeAssistants(List<Assistant> list) {
        JSONArray a = new JSONArray();
        List<Assistant> cached = new ArrayList<>(list.size());
        for (Assistant as : list) {
            cached.add(copyAssistant(as));
            try {
                JSONObject o = new JSONObject();
                o.put("id", as.id);
                o.put("name", as.name);
                o.put("systemPrompt", as.systemPrompt);
                o.put("builtin", as.builtin);
                a.put(o);
            } catch (Exception ignored) {
            }
        }
        assistantCache = cached;
        sp.edit().putString(K_ASSISTANTS, a.toString()).apply();
    }

    public String currentAssistantId() {
        String id = sp.getString(K_CURRENT_ASSISTANT, "");
        List<Assistant> list = assistants();
        if (!id.isEmpty()) {
            for (Assistant a : list) if (id.equals(a.id)) return id;
        }
        return list.isEmpty() ? "" : list.get(0).id;
    }

    public void setCurrentAssistantId(String id) {
        sp.edit().putString(K_CURRENT_ASSISTANT, id == null ? "" : id).apply();
    }

    // ---------- MCP servers ----------

    private static McpServer copyMcpServer(McpServer s) {
        McpServer c = new McpServer();
        c.id = s.id;
        c.name = s.name;
        c.url = s.url;
        c.authHeader = s.authHeader;
        c.enabled = s.enabled;
        c.toolCount = s.toolCount;
        c.lastStatus = s.lastStatus;
        return c;
    }

    public List<McpServer> mcpServers() {
        synchronized (LOCK) {
            if (mcpCache == null) {
                List<McpServer> parsed = new ArrayList<>();
                try {
                    JSONArray a = new JSONArray(sp.getString(K_MCP, "[]"));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        McpServer s = new McpServer();
                        s.id = o.optString("id", "");
                        s.name = o.optString("name", "");
                        s.url = o.optString("url", "");
                        s.authHeader = decryptField(o.optString("authHeader", ""));
                        s.enabled = o.optBoolean("enabled", false);
                        s.toolCount = o.optInt("toolCount", -1);
                        s.lastStatus = o.optString("lastStatus", "");
                        parsed.add(s);
                    }
                } catch (Exception ignored) {
                }
                mcpCache = parsed;
            }
            List<McpServer> out = new ArrayList<>(mcpCache.size());
            for (McpServer s : mcpCache) out.add(copyMcpServer(s));
            return out;
        }
    }

    public void saveMcpServer(McpServer s) {
        synchronized (LOCK) {
            if (s == null) return;
            if (s.id == null || s.id.trim().isEmpty()) s.id = UUID.randomUUID().toString();
            if (s.name == null) s.name = "";
            if (s.url == null) s.url = "";
            s.url = s.url.trim();
            if (s.authHeader == null) s.authHeader = "";
            s.authHeader = s.authHeader.trim();
            List<McpServer> list = mcpServers();
            boolean replaced = false;
            boolean configChanged = true;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id.equals(s.id)) {
                    McpServer old = list.get(i);
                    // Status/toolCount-only saves (after every send)
                    // must not defeat the tools cache.
                    configChanged = !java.util.Objects.equals(old.url, s.url)
                            || !java.util.Objects.equals(old.name, s.name)
                            || !java.util.Objects.equals(
                                    old.authHeader, s.authHeader)
                            || old.enabled != s.enabled;
                    list.set(i, s);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(0, s); // newest MCP server on top
            writeMcpServers(list);
            if (configChanged) McpClient.invalidateToolsCache();
        }
    }

    public void deleteMcpServer(String id) {
        synchronized (LOCK) {
            if (id == null) return;
            List<McpServer> list = mcpServers();
            list.removeIf(s -> id.equals(s.id));
            writeMcpServers(list);
            McpClient.invalidateToolsCache();
        }
    }

    private void writeMcpServers(List<McpServer> list) {
        JSONArray a = new JSONArray();
        List<McpServer> cached = new ArrayList<>(list.size());
        for (McpServer s : list) {
            cached.add(copyMcpServer(s));
            try {
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("url", s.url);
                o.put("authHeader", encryptField(s.authHeader));
                o.put("enabled", s.enabled);
                o.put("toolCount", s.toolCount);
                o.put("lastStatus", s.lastStatus == null ? "" : s.lastStatus);
                a.put(o);
            } catch (Exception ignored) {
            }
        }
        mcpCache = cached;
        sp.edit().putString(K_MCP, a.toString()).apply();
    }

    // ---------- conversations ----------

    private java.io.File convDir() {
        java.io.File dir = new java.io.File(ctx.getFilesDir(),
                "ai_conversations");
        convPersistDir = dir;
        return dir;
    }

    /** API-24-safe whole-file read (Files.readAllBytes is API 26). */
    private static String readFileUtf8(java.io.File f) throws Exception {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                // vc396: same 64MB ceiling as AI backup --
                // one corrupt/huge conversation file must
                // cost only itself, not OOM the history load
                // (catch-Throwable cannot recover from OOM).
                if (out.size() > 64L * 1024 * 1024) {
                    throw new java.io.IOException(
                            "conversation file too large");
                }
            }
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    /** Sort a copy most-recently-updated first. Keys are captured
     *  up front: Conversation objects are shared and their
     *  updatedAt can change on another thread mid-sort, which
     *  would break the comparator contract. */
    private static List<Conversation> sortedConversations(
            List<Conversation> list) {
        int n = list.size();
        long[] keys = new long[n];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            Conversation c = list.get(i);
            keys[i] = c == null ? 0 : c.updatedAt;
            order[i] = i;
        }
        java.util.Arrays.sort(order, (a, b) -> {
            int cmp = Long.compare(keys[b], keys[a]);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        List<Conversation> out = new ArrayList<>(n);
        for (int i : order) out.add(list.get(i));
        return out;
    }

    /** Queue the first full parse on the preload thread if nobody
     *  is loading / queued yet. LOCK must be held, cache null. */
    private void kickConversationLoadLocked() {
        if (convLoading || convLoadQueued) return;
        convLoadQueued = true;
        try {
            PRELOAD.execute(() -> {
                try { conversations(); } catch (Throwable ignored) { }
            });
        } catch (Throwable t) {
            convLoadQueued = false;
        }
    }

    private boolean hasLegacyConversationsLocked() {
        String legacy = sp.getString(K_CONVERSATIONS, null);
        return legacy != null && !legacy.isEmpty()
                && !"[]".equals(legacy);
    }

    /**
     * Effective state of one id before install, from the pending
     * channel: returns the live object when a pending save (or a
     * direct read not since deleted) proves it present, sets
     * deletedOut[0] when a pending delete / delete-all proves it
     * gone, and returns null with deletedOut false when only the
     * disk snapshot can decide. LOCK must be held.
     */
    private Conversation pendingConversationLocked(String id,
                                                   boolean[] deletedOut) {
        Conversation current = directConversationCache.get(id);
        boolean deleted = false;
        for (PendingConvOp op : pendingConvOps) {
            switch (op.type) {
                case PendingConvOp.SAVE:
                    if (id.equals(op.id)) {
                        current = op.conv;
                        deleted = false;
                    }
                    break;
                case PendingConvOp.DELETE:
                    if (id.equals(op.id)) {
                        current = null;
                        deleted = true;
                    }
                    break;
                case PendingConvOp.DELETE_ALL_EXCEPT:
                    if (op.id == null || !op.id.equals(id)) {
                        current = null;
                        deleted = true;
                    }
                    break;
                default:
                    break; // RENAME never creates or deletes
            }
        }
        deletedOut[0] = deleted;
        return deleted ? null : current;
    }

    /** Apply one pending op to the merged list at install.
     *  LOCK must be held. */
    private void applyPendingConvOpLocked(List<Conversation> merged,
                                          PendingConvOp op) {
        switch (op.type) {
            case PendingConvOp.SAVE: {
                Conversation c = op.conv;
                if (c == null || c.id == null) return;
                if (!BuildConfig.DEV_TOOLS
                        && SelfCheck.ASSISTANT_ID.equals(c.assistantId)) {
                    merged.removeIf(x -> x != null && c.id.equals(x.id));
                    directConversationCache.remove(c.id);
                    return;
                }
                boolean replaced = false;
                for (int i = 0; i < merged.size(); i++) {
                    Conversation x = merged.get(i);
                    if (x != null && c.id.equals(x.id)) {
                        merged.set(i, c); // keep the new object
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) merged.add(c);
                directConversationCache.put(c.id, c);
                break;
            }
            case PendingConvOp.DELETE:
                merged.removeIf(x -> x != null && op.id != null
                        && op.id.equals(x.id));
                if (op.id != null) directConversationCache.remove(op.id);
                break;
            case PendingConvOp.RENAME:
                for (Conversation x : merged) {
                    if (x != null && op.id != null && op.id.equals(x.id)) {
                        x.title = op.title;
                        x.titleManual = op.manual;
                        x.titleAuto = op.auto;
                        break;
                    }
                }
                break;
            case PendingConvOp.DELETE_ALL_EXCEPT: {
                int before = merged.size();
                merged.removeIf(x -> x == null || op.id == null
                        || !op.id.equals(x.id));
                op.removedCount = before - merged.size();
                directConversationCache.keySet().removeIf(
                        key -> op.id == null || !op.id.equals(key));
                break;
            }
            default:
                break;
        }
    }

    /**
     * All conversations, most recently updated first.
     *
     * The first call parses the whole history. That parse (file
     * IO + JSON, image base64 included) runs OUTSIDE LOCK: the
     * loader snapshots the direct cache and the legacy string
     * under LOCK, parses unlocked, then merges and installs under
     * LOCK. Concurrent callers wait on LOCK (wait releases it, so
     * the loader can install); concurrent writers do not wait at
     * all — they record ordered pending ops that install replays
     * over the disk snapshot, so no write landing mid-parse is
     * overwritten or lost. Direct-read objects added mid-parse
     * win over their parsed duplicates (identity preserved).
     * Callers must not hold LOCK when calling this.
     */
    public List<Conversation> conversations() {
        List<Conversation> ready = null;
        long gen = 0;
        java.io.File dir = null;
        String legacy = null;
        java.util.Map<String, Conversation> directSnapshot = null;
        boolean interrupted = false;
        synchronized (LOCK) {
            while (conversationCache == null && convLoading) {
                try {
                    LOCK.wait();
                } catch (InterruptedException e) {
                    interrupted = true; // keep waiting; restore below
                }
            }
            if (conversationCache != null) {
                // Shared Conversation objects (identity matters to
                // the chat page), fresh list so callers may
                // sort/remove freely.
                ready = new ArrayList<>(conversationCache);
            } else {
                // Become the loader. Snapshot inputs under LOCK;
                // the legacy string is immutable, direct objects
                // are shared by reference on purpose.
                convLoading = true;
                convLoadQueued = false;
                gen = ++convLoadGen;
                dir = convDir();
                legacy = sp.getString(K_CONVERSATIONS, null);
                directSnapshot =
                        new java.util.HashMap<>(directConversationCache);
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (ready != null) return sortedConversations(ready);

        // ---- parse outside LOCK ----
        List<Conversation> parsed = new ArrayList<>();
        java.util.Map<String, String> diskPrints =
                new java.util.HashMap<>();
        boolean legacyFound = false;
        try {
            java.io.File[] files = dir.listFiles(
                    (d, name) -> name.endsWith(".json"));
            if (files != null && files.length > 0) {
                // Direct-read conversations (main chat) are
                // already parsed with their disk fingerprint
                // registered: skip re-reading/re-parsing them.
                java.util.Map<String, Conversation> directByFile =
                        new java.util.HashMap<>();
                for (Conversation d : directSnapshot.values()) {
                    if (d != null && d.id != null) {
                        directByFile.put(convFileName(d.id), d);
                    }
                }
                // One file per conversation: a corrupt/huge file
                // costs only itself, never the whole history.
                for (java.io.File f : files) {
                    Conversation directHit = directByFile.get(f.getName());
                    if (directHit != null) {
                        parsed.add(directHit);
                        continue;
                    }
                    try {
                        String text = readFileUtf8(f);
                        Conversation c = conversationFromJson(
                                new JSONObject(text));
                        if (c.id == null || c.id.isEmpty()) continue;
                        diskPrints.put(c.id, conversationPrint(c));
                        Conversation direct = directSnapshot.get(c.id);
                        if (direct != null) c = direct;
                        parsed.add(c);
                    } catch (Throwable ignored) {
                        // Skip this file (parse error or OOM guard);
                        // the rest of the history still loads.
                    }
                }
            }
            // Legacy single-string format: merge any conversation
            // not already on disk (covers a migration interrupted
            // halfway), then persist migrates and drops the key.
            try {
                if (legacy != null && !legacy.isEmpty()
                        && !"[]".equals(legacy)) {
                    java.util.Set<String> have = new java.util.HashSet<>();
                    for (Conversation c : parsed) have.add(c.id);
                    JSONArray a = new JSONArray(legacy);
                    for (int i = 0; i < a.length(); i++) {
                        Conversation c = conversationFromJson(
                                a.getJSONObject(i));
                        if (c.id != null && !have.contains(c.id)) {
                            parsed.add(c);
                        }
                    }
                    legacyFound = true;
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            // Loader died: clear the flag and wake waiters so one
            // of them retries; pending ops stay queued, not lost.
            synchronized (LOCK) {
                if (convLoadGen == gen) convLoading = false;
                LOCK.notifyAll();
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            if (t instanceof Error) throw (Error) t;
            throw new IllegalStateException(t);
        }
        return installLoadedConversations(gen, parsed, diskPrints,
                legacyFound);
    }

    /** Merge a finished parse with everything that changed while
     *  it ran, install it as the cache, and wake waiters. */
    private List<Conversation> installLoadedConversations(
            long gen, List<Conversation> parsed,
            java.util.Map<String, String> diskPrints,
            boolean legacyFound) {
        List<Conversation> out;
        install: {
        synchronized (LOCK) {
            if (conversationCache != null) {
                // A newer load already installed; never overwrite
                // it (and its replayed writes) with this snapshot.
                if (convLoadGen == gen) convLoading = false;
                LOCK.notifyAll();
                out = new ArrayList<>(conversationCache);
                break install; // sort after releasing LOCK
            }
            List<Conversation> merged = new ArrayList<>(parsed);
            synchronized (convPersistedPrint) {
                for (java.util.Map.Entry<String, String> e
                        : diskPrints.entrySet()) {
                    convPersistedPrint.put(e.getKey(), e.getValue());
                    convPersistedIds.add(e.getKey());
                }
            }
            // Direct objects as they are NOW win over parsed
            // duplicates: one added or mutated mid-parse (chat
            // page holding the main conversation) keeps identity
            // and its newest in-memory state.
            java.util.Set<String> mergedIds = new java.util.HashSet<>();
            for (Conversation c : merged) {
                if (c != null && c.id != null) mergedIds.add(c.id);
            }
            for (int i = 0; i < merged.size(); i++) {
                Conversation c = merged.get(i);
                if (c == null || c.id == null) continue;
                Conversation direct = directConversationCache.get(c.id);
                if (direct != null && direct != c) merged.set(i, direct);
            }
            for (Conversation direct : directConversationCache.values()) {
                if (direct != null && direct.id != null
                        && !mergedIds.contains(direct.id)) {
                    merged.add(direct);
                    mergedIds.add(direct.id);
                }
            }
            // Client edition: self-check conversations never enter
            // the cache, even if the purge has not landed yet.
            boolean filteredSelfCheck = false;
            if (!BuildConfig.DEV_TOOLS) {
                int before = merged.size();
                merged.removeIf(c -> c != null
                        && SelfCheck.ASSISTANT_ID.equals(c.assistantId));
                filteredSelfCheck = merged.size() != before;
                directConversationCache.values().removeIf(c -> c != null
                        && SelfCheck.ASSISTANT_ID.equals(c.assistantId));
            }
            // Replay writes that landed during the parse, in the
            // order they were recorded, over the disk snapshot.
            List<PendingConvOp> ops = new ArrayList<>(pendingConvOps);
            pendingConvOps.clear();
            for (PendingConvOp op : ops) {
                applyPendingConvOpLocked(merged, op);
            }
            conversationCache = merged;
            if (legacyFound) convLegacyPending = true;
            convLoading = false;
            // Debounced pending saves are superseded by the
            // merged cache: cancel them under LOCK so a timer
            // firing after install cannot overwrite newer
            // cache-path saves with its older snapshot. One
            // already claimed is queued on PERSIST ahead of the
            // persist below (FIFO), and the fingerprint check
            // there still writes the merged state if it differs.
            // Their presence also forces that persist, so
            // cancelling never drops the latest state.
            boolean hadDebouncedSaves =
                    cancelAllPendingSavePersistsLocked();
            if (!ops.isEmpty() || legacyFound || filteredSelfCheck
                    || hadDebouncedSaves) {
                // Persist the merged truth: pending saves/renames
                // land, deleted files are reconciled away, legacy
                // migrates and its key drops. Fingerprint checks
                // inside skip files already written by the pending
                // single-file persist tasks.
                writeConversations(merged);
            }
            LOCK.notifyAll();
            out = new ArrayList<>(conversationCache);
        }
        }
        return sortedConversations(out);
    }

    /** True once the full history has been parsed into cache. */
    public boolean conversationsReady() {
        synchronized (LOCK) { return conversationCache != null; }
    }

    private static final java.util.concurrent.ExecutorService PRELOAD =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yupy-conv-preload");
                t.setDaemon(true);
                return t;
            });
    private static volatile boolean preloadRunning = false;

    /**
     * Parse the whole history off the UI thread (drawer first open
     * used to parse every conversation file synchronously).
     * done runs on the preload thread; callers post to UI.
     */
    public void preloadConversations(Runnable done) {
        if (conversationsReady()) {
            if (done != null) done.run();
            return;
        }
        synchronized (AiStore.class) {
            if (preloadRunning) {
                if (done != null) PRELOAD.execute(() -> {
                    conversations();
                    done.run();
                });
                return;
            }
            preloadRunning = true;
        }
        PRELOAD.execute(() -> {
            try { conversations(); } catch (Throwable ignored) { }
            preloadRunning = false;
            if (done != null) done.run();
        });
    }

    public Conversation conversation(String id) {
        if (id == null) return null;
        java.io.File file;
        synchronized (LOCK) {
            // Pending channel first: a save/delete recorded during
            // the first parse is newer than anything on disk.
            boolean[] deleted = new boolean[1];
            Conversation pending = pendingConversationLocked(id, deleted);
            if (deleted[0]) return null;
            if (pending != null) {
                return !BuildConfig.DEV_TOOLS
                        && SelfCheck.ASSISTANT_ID.equals(pending.assistantId)
                        ? null : pending;
            }
            if (conversationCache != null) {
                for (Conversation c : conversationCache) {
                    if (id.equals(c.id)) return c;
                }
                return null;
            }
            file = new java.io.File(convDir(), convFileName(id));
        }
        // Fast path: read only this conversation's file instead of
        // parsing the whole history before the AI page first frame.
        // The read itself runs outside LOCK; state is re-checked
        // under LOCK before the object is cached or returned, so
        // a save/delete/install landing mid-read wins.
        Conversation read = null;
        String readPrint = null;
        try {
            if (file.isFile()) {
                Conversation c = conversationFromJson(
                        new JSONObject(readFileUtf8(file)));
                if (id.equals(c.id)) {
                    read = c;
                    readPrint = conversationPrint(c);
                }
            }
        } catch (Throwable ignored) {
        }
        if (read != null) {
            synchronized (LOCK) {
                boolean[] deleted = new boolean[1];
                Conversation pending =
                        pendingConversationLocked(id, deleted);
                if (deleted[0]) return null;
                if (pending != null) {
                    return !BuildConfig.DEV_TOOLS
                            && SelfCheck.ASSISTANT_ID.equals(
                                    pending.assistantId)
                            ? null : pending;
                }
                if (conversationCache != null) {
                    for (Conversation c : conversationCache) {
                        if (id.equals(c.id)) return c;
                    }
                    return null;
                }
                if (!BuildConfig.DEV_TOOLS
                        && SelfCheck.ASSISTANT_ID.equals(read.assistantId)) {
                    return null;
                }
                directConversationCache.put(id, read);
                synchronized (convPersistedPrint) {
                    convPersistedPrint.put(read.id, readPrint);
                    convPersistedIds.add(read.id);
                }
                return read;
            }
        }
        // Legacy format / missing file: full scan decides. Joined
        // outside LOCK; pending writes replay at install, so the
        // result already includes them.
        for (Conversation c : conversations()) {
            if (id.equals(c.id)) return c;
        }
        return null;
    }

    /** Cheap existence check without parsing any conversation. */
    public boolean conversationExists(String id) {
        if (id == null || id.isEmpty()) return false;
        synchronized (LOCK) {
            boolean[] deleted = new boolean[1];
            Conversation pending = pendingConversationLocked(id, deleted);
            if (deleted[0]) return false;
            if (pending != null) {
                return BuildConfig.DEV_TOOLS
                        || !SelfCheck.ASSISTANT_ID.equals(
                                pending.assistantId);
            }
            if (conversationCache != null) {
                for (Conversation c : conversationCache) {
                    if (id.equals(c.id)) return true;
                }
                return false;
            }
            return new java.io.File(convDir(), convFileName(id)).isFile();
        }
    }

    /** The one main conversation the drawer AI entry opens by default. */
    public String mainConversationId() {
        return sp.getString("ai2_main_conversation", "");
    }

    public void setMainConversationId(String id) {
        sp.edit().putString("ai2_main_conversation", id == null ? "" : id).apply();
    }

    /** True when this conversation belongs to a .py file or a
     *  terminal run (so it must never double as the main one). */
    public boolean isMappedConversation(String convId) {
        if (convId == null || convId.isEmpty()) return false;
        for (String prefKey : new String[]{
                "ai2_terminal_sessions", "ai2_file_sessions"}) {
            try {
                JSONObject all = new JSONObject(sp.getString(prefKey, "{}"));
                java.util.Iterator<String> keys = all.keys();
                while (keys.hasNext()) {
                    if (convId.equals(all.optString(keys.next(), ""))) return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /** Terminal run key -> conversation id. Each fresh terminal run
     *  gets its own AI conversation; asking again from the same run
     *  reuses it; identical content may be resent. */
    public String terminalConversationId(String runKey) {
        return mappedConversationId("ai2_terminal_sessions", runKey);
    }

    public void setTerminalConversationId(String runKey, String convId) {
        setMappedConversationId("ai2_terminal_sessions", runKey, convId, 20);
    }

    /**
     * Stable identity of a real file, never its name: device+inode
     * when the file exists (survives rename/move on the same
     * filesystem, and two same-named files in different folders
     * differ), else its canonical path.
     */
    public static String identityForPath(String path) {
        if (path == null || path.isEmpty()) return "";
        try {
            android.system.StructStat st = android.system.Os.stat(path);
            if (st != null && st.st_ino != 0) {
                return "inode:" + st.st_dev + ":" + st.st_ino;
            }
        } catch (Exception ignored) {
        }
        try {
            return "path:" + new java.io.File(path).getCanonicalPath();
        } catch (Exception e) {
            return "path:" + new java.io.File(path).getAbsolutePath();
        }
    }

    /**
     * The specific key bound to one file identity. Generated once
     * per file and persisted; the conversation is bound to this
     * key, not to the file name, so same-named files never share a
     * conversation and renaming keeps the same conversation.
     */
    public String specificFileKey(String identity) {
        synchronized (LOCK) {
            if (identity == null || identity.isEmpty()) return "";
            // Learn chapters already carry a stable specific key.
            if (identity.startsWith("learn:")) return identity;
            try {
                JSONObject all = new JSONObject(
                        sp.getString("ai2_file_identity_keys", "{}"));
                String key = all.optString(identity, "");
                if (key.isEmpty()) {
                    key = "file:" + UUID.randomUUID().toString();
                    all.put(identity, key);
                    while (all.length() > 200) {
                        java.util.Iterator<String> keys = all.keys();
                        if (!keys.hasNext()) break;
                        all.remove(keys.next());
                    }
                    sp.edit().putString("ai2_file_identity_keys", all.toString())
                            .apply();
                }
                return key;
            } catch (Exception e) {
                return identity;
            }
        }
    }

    /** Carry a file's specific key to its new identity (save-as,
     *  first save of an unsaved tab, in-app rename). */
    public void migrateFileIdentity(String oldIdentity,
                                                 String newIdentity) {
        synchronized (LOCK) {
            if (oldIdentity == null || newIdentity == null
                    || oldIdentity.isEmpty() || newIdentity.isEmpty()
                    || oldIdentity.equals(newIdentity)) return;
            try {
                JSONObject all = new JSONObject(
                        sp.getString("ai2_file_identity_keys", "{}"));
                String key = all.optString(oldIdentity, "");
                if (key.isEmpty()) {
                    // No specific key yet: a legacy conversation may be
                    // bound straight to the old identity; adopt it.
                    String legacyConv = fileConversationId(oldIdentity);
                    if (!legacyConv.isEmpty()) {
                        key = specificFileKey(newIdentity);
                        setFileConversationId(key, legacyConv);
                    }
                    return;
                }
                all.put(newIdentity, key);
                sp.edit().putString("ai2_file_identity_keys", all.toString())
                        .apply();
            } catch (Exception ignored) {
            }
        }
    }

    /** Specific file key -> conversation id. Each .py file gets its
     *  own AI conversation; asking again from the same file reuses it. */
    public String fileConversationId(String fileKey) {
        return mappedConversationId("ai2_file_sessions", fileKey);
    }

    public void setFileConversationId(String fileKey, String convId) {
        setMappedConversationId("ai2_file_sessions", fileKey, convId, 60);
    }

    private String mappedConversationId(String prefKey, String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            JSONObject all = new JSONObject(sp.getString(prefKey, "{}"));
            return all.optString(key, "");
        } catch (Exception e) {
            return "";
        }
    }

    private void setMappedConversationId(String prefKey, String key,
                                         String convId, int keep) {
        synchronized (LOCK) {
        if (key == null || key.isEmpty() || convId == null) return;
        try {
            JSONObject all = new JSONObject(sp.getString(prefKey, "{}"));
            all.remove(key);
            all.put(key, convId);
            // Keep only the most recent mappings.
            while (all.length() > keep) {
                java.util.Iterator<String> keys = all.keys();
                if (!keys.hasNext()) break;
                all.remove(keys.next());
            }
            sp.edit().putString(prefKey, all.toString()).apply();
        } catch (Exception ignored) {
        }
        }
    }

    /**
     * Persist one pending save/rename straight to its own file,
     * without waiting for install: if the process dies mid-parse
     * the newest state is already on disk (install replay +
     * fingerprint reconciliation cover the in-memory side).
     * Debounced per id: a burst collapses to the latest snapshot
     * only, written 250ms after the last save — intermediate
     * snapshots are dropped, the latest never is (flush and
     * install also force it out, see below). The timer only
     * enqueues onto PERSIST, so save/delete file operations keep
     * record order: a delete cancels a not-yet-fired save for
     * its id (no resurrection), and a save recorded after a
     * delete enqueues its write after that delete (the file is
     * recreated with the new state). LOCK must be held; the
     * snapshot copy is taken here, scheduling is non-blocking,
     * the write is not done here.
     */
    private void enqueuePendingSavePersistLocked(Conversation c) {
        Conversation snapshot = copyConversationSnapshot(c);
        PendingSavePersist prev = pendingSavePersists.get(c.id);
        if (prev != null && prev.future != null) {
            prev.future.cancel(false);
        }
        long seq = ++pendingSaveSeq;
        PendingSavePersist entry =
                new PendingSavePersist(seq, snapshot, convDir());
        pendingSavePersists.put(c.id, entry);
        String id = c.id;
        try {
            entry.future = PENDING_SAVE_TIMER.schedule(
                    () -> firePendingSavePersist(id, seq),
                    PENDING_SAVE_DEBOUNCE_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            // Timer unavailable: write now rather than lose it.
            if (pendingSavePersists.get(id) == entry) {
                pendingSavePersists.remove(id);
                enqueuePendingSaveWriteLocked(entry);
            }
        }
    }

    /** Timer fired: claim the entry iff it is still the latest
     *  for its id, and enqueue its write on PERSIST. Claiming
     *  and enqueueing under LOCK makes this atomic against a
     *  delete cancelling it and against install cancelling all
     *  of them: either the write is queued ahead of the delete /
     *  install persist in FIFO order, or it never happens. */
    private static void firePendingSavePersist(String id, long seq) {
        synchronized (LOCK) {
            PendingSavePersist entry = pendingSavePersists.get(id);
            if (entry == null || entry.seq != seq) return;
            pendingSavePersists.remove(id);
            enqueuePendingSaveWriteLocked(entry);
        }
    }

    /** Enqueue one claimed pending save write on PERSIST.
     *  LOCK must be held (see firePendingSavePersist). */
    private static void enqueuePendingSaveWriteLocked(
            PendingSavePersist entry) {
        Conversation snapshot = entry.snapshot;
        java.io.File dir = entry.dir;
        try {
        PERSIST.execute(() -> {
            boolean ok = writeConversationFile(dir, snapshot);
            if (!ok) {
                try { Thread.sleep(120); } catch (Exception ignored) { }
                ok = writeConversationFile(dir, snapshot);
            }
            if (ok) {
                synchronized (convPersistedPrint) {
                    convPersistedPrint.put(snapshot.id,
                            conversationPrint(snapshot));
                    convPersistedIds.add(snapshot.id);
                }
            }
            // On failure the fingerprint stays stale, so install's
            // writeConversations retries this conversation.
        });
        } catch (Throwable ignored) {
            // Same retry path as a failed write, at install.
        }
    }

    /** Drop a not-yet-fired debounced save for one id (an
     *  earlier save must not resurrect a later delete). LOCK
     *  must be held. A save already claimed is queued on
     *  PERSIST ahead of the delete that follows, so FIFO still
     *  ends deleted. */
    private static void cancelPendingSavePersistLocked(String id) {
        if (id == null) return;
        PendingSavePersist entry = pendingSavePersists.remove(id);
        if (entry != null && entry.future != null) {
            entry.future.cancel(false);
        }
    }

    /** Drop every not-yet-fired debounced save (install: the
     *  merged cache supersedes them). Returns true if any were
     *  pending. LOCK must be held. */
    private static boolean cancelAllPendingSavePersistsLocked() {
        if (pendingSavePersists.isEmpty()) return false;
        for (PendingSavePersist entry
                : pendingSavePersists.values()) {
            if (entry.future != null) entry.future.cancel(false);
        }
        pendingSavePersists.clear();
        return true;
    }

    /** Enqueue every debounced save now (flush/onPause: do not
     *  leave the latest state only in memory for the debounce
     *  window). LOCK must be held. */
    private static void drainPendingSavePersistsLocked() {
        if (pendingSavePersists.isEmpty()) return;
        List<PendingSavePersist> entries =
                new ArrayList<>(pendingSavePersists.values());
        pendingSavePersists.clear();
        for (PendingSavePersist entry : entries) {
            if (entry.future != null) entry.future.cancel(false);
            enqueuePendingSaveWriteLocked(entry);
        }
    }

    /** Delete one pending-deleted file promptly (same durability
     *  reasoning as above). LOCK must be held. */
    private void enqueuePendingDeletePersistLocked(String id) {
        // Delete wins over an earlier not-yet-fired save of the
        // same id; a later save schedules a fresh entry whose
        // write enqueues after this delete.
        cancelPendingSavePersistLocked(id);
        java.io.File dir = convDir();
        try {
        PERSIST.execute(() -> {
            try {
                new java.io.File(dir, convFileName(id)).delete();
            } catch (Throwable ignored) {
            }
            synchronized (convPersistedPrint) {
                convPersistedPrint.remove(id);
                convPersistedIds.remove(id);
            }
        });
        } catch (Throwable ignored) {
            // Install reconciliation deletes the file instead.
        }
    }

    /** Upserts a conversation and stamps updatedAt to now. */
    public void saveConversation(Conversation c) {
        synchronized (LOCK) {
            if (c == null) return;
            if (!BuildConfig.DEV_TOOLS
                    && SelfCheck.ASSISTANT_ID.equals(c.assistantId)) return;
            if (c.id == null || c.id.trim().isEmpty()) c.id = UUID.randomUUID().toString();
            if (c.title == null) c.title = "";
            if (c.assistantId == null) c.assistantId = "";
            if (c.providerId == null) c.providerId = "";
            if (c.model == null) c.model = "";
            if (c.messages == null) c.messages = new JSONArray();
            long now = System.currentTimeMillis();
            if (c.createdAt <= 0) c.createdAt = now;
            c.updatedAt = now;
            if (conversationCache == null) {
                // First parse not installed yet: record, persist
                // this one file, and let install replay the exact
                // object over the disk snapshot. Never block on
                // (or trigger a second) full parse here.
                pendingConvOps.add(PendingConvOp.save(c));
                directConversationCache.put(c.id, c);
                enqueuePendingSavePersistLocked(c);
                kickConversationLoadLocked();
                return;
            }
            List<Conversation> list = new ArrayList<>(conversationCache);
            boolean replaced = false;
            for (int i = 0; i < list.size(); i++) {
                Conversation x = list.get(i);
                if (x != null && c.id.equals(x.id)) {
                    list.set(i, c);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(c);
            writeConversations(list);
        }
    }

    /** Rename without bumping updatedAt (no list reordering). */
    public void renameConversation(String id, String title,
                                                boolean manual, boolean auto) {
        synchronized (LOCK) {
            if (id == null || title == null) return;
            if (conversationCache == null) {
                boolean[] deleted = new boolean[1];
                Conversation known =
                        pendingConversationLocked(id, deleted);
                if (deleted[0]) return; // rename of a deleted id: no-op
                pendingConvOps.add(
                        PendingConvOp.rename(id, title, manual, auto));
                if (known != null) {
                    // Object already in hand (direct read / pending
                    // save): mutate + persist it now; replay sets
                    // the same values again at install.
                    known.title = title;
                    known.titleManual = manual;
                    known.titleAuto = auto;
                    enqueuePendingSavePersistLocked(known);
                }
                // Unknown id: replay renames the parsed object at
                // install and writeConversations persists it then.
                kickConversationLoadLocked();
                return;
            }
            List<Conversation> list = new ArrayList<>(conversationCache);
            for (Conversation c : list) {
                if (c != null && id.equals(c.id)) {
                    c.title = title;
                    c.titleManual = manual;
                    c.titleAuto = auto;
                    writeConversations(list);
                    return;
                }
            }
        }
    }

    /** Delete every conversation except the main one. Returns count. */
    public int deleteAllExcept(String keepId) {
        PendingConvOp op;
        synchronized (LOCK) {
            if (conversationCache != null) {
                List<Conversation> list =
                        new ArrayList<>(conversationCache);
                int before = list.size();
                list.removeIf(c -> c == null || keepId == null
                        || !keepId.equals(c.id));
                directConversationCache.keySet().removeIf(
                        key -> keepId == null || !keepId.equals(key));
                writeConversations(list);
                return before - list.size();
            }
            // Recorded in pending order, so a save recorded after
            // this call survives and one recorded before does not;
            // the exact count is filled in at replay.
            op = PendingConvOp.deleteAllExcept(keepId);
            pendingConvOps.add(op);
            kickConversationLoadLocked();
        }
        // Join the parse outside LOCK (this thread may become the
        // loader); install replays the op before returning.
        conversations();
        synchronized (LOCK) {
            return op.removedCount;
        }
    }

    public void deleteConversation(String id) {
        if (id == null) return;
        synchronized (LOCK) {
            if (conversationCache != null) {
                List<Conversation> list =
                        new ArrayList<>(conversationCache);
                list.removeIf(c -> c != null && id.equals(c.id));
                directConversationCache.remove(id);
                writeConversations(list);
                return;
            }
            if (!hasLegacyConversationsLocked()) {
                pendingConvOps.add(PendingConvOp.delete(id));
                directConversationCache.remove(id);
                enqueuePendingDeletePersistLocked(id);
                kickConversationLoadLocked();
                return;
            }
            // Legacy string still holds conversations: an early
            // file delete alone would resurrect this one from the
            // legacy copy if the process died before install.
            // Join the parse (outside LOCK) and delete against
            // the installed cache instead; migration then drops
            // the legacy key with the deletion included.
        }
        conversations();
        synchronized (LOCK) {
            if (conversationCache == null) {
                // Load failed and threw would have propagated;
                // defensive: record the delete so it is not lost.
                pendingConvOps.add(PendingConvOp.delete(id));
                directConversationCache.remove(id);
                kickConversationLoadLocked();
                return;
            }
            List<Conversation> list = new ArrayList<>(conversationCache);
            list.removeIf(c -> c != null && id.equals(c.id));
            directConversationCache.remove(id);
            writeConversations(list);
        }
    }

    /** Structural snapshot copy for the persist thread. */
    private static Conversation copyConversationSnapshot(Conversation c) {
        Conversation copy = new Conversation();
        copy.id = c.id; copy.title = c.title;
        copy.createdAt = c.createdAt; copy.updatedAt = c.updatedAt;
        copy.assistantId = c.assistantId; copy.providerId = c.providerId;
        copy.model = c.model; copy.titleManual = c.titleManual;
        copy.titleAuto = c.titleAuto;
        // Structural copy, NOT serialize+reparse: streaming
        // partial saves run this on the UI thread every ~2s,
        // and the old round-trip copied the whole history
        // (image base64 included) twice per save. Containers
        // are copied so later in-place edits (partial tail,
        // star) cannot mutate the snapshot; immutable leaves
        // (strings/numbers/booleans) are shared.
        copy.messages = c.messages == null ? new JSONArray()
                : copyMessagesTail(c.messages);
        return copy;
    }

    /** Install list as the cache and schedule its persist.
     *  LOCK must be held and the first parse must be installed
     *  (or installing): writing a partial list before then would
     *  make persist reconciliation delete every other file. */
    private void writeConversations(List<Conversation> list) {
        if (conversationCache == null) {
            // Defensive, unreachable via the public writers: keep
            // the objects as pending saves instead of installing
            // a partial cache. Absence-as-deletion is not honored
            // on this path, by design (no data loss over intent).
            for (Conversation c : list) {
                if (c != null && c.id != null && !c.id.isEmpty()) {
                    pendingConvOps.add(PendingConvOp.save(c));
                    directConversationCache.put(c.id, c);
                }
            }
            kickConversationLoadLocked();
            return;
        }
        conversationCache = new ArrayList<>(list);
        // Deep-snapshot changed conversations under LOCK: the persist
        // thread used to serialize the same mutable Conversation /
        // JSONArray objects the UI kept appending to, so a write
        // could capture a half-mutated tail (or fingerprint a state
        // that was never written). Unchanged conversations are not
        // copied; only their ids travel for deletion reconciliation.
        List<Conversation> snapshot = new ArrayList<>();
        java.util.Set<String> live = new java.util.HashSet<>();
        for (Conversation c : conversationCache) {
            if (c == null || c.id == null || c.id.isEmpty()) continue;
            live.add(c.id);
            String print = conversationPrint(c);
            synchronized (convPersistedPrint) {
                if (print.equals(convPersistedPrint.get(c.id))) continue;
            }
            snapshot.add(copyConversationSnapshot(c));
        }
        convPersistSnapshot = snapshot;
        convPersistLiveIds = live;
        convPersistGen++;
        convPersistSp = sp;
        convDir();
        if (convPersistPending) return;
        convPersistPending = true;
        PERSIST.execute(() -> {
            // Small debounce so a burst becomes one write.
            try { Thread.sleep(250); } catch (Exception ignored) {}
            persistConversationsNow();
        });
    }

    /**
     * Cheap change fingerprint: every mutation path (save, rename,
     * star, append) bumps updatedAt, title or message count, so an
     * unchanged fingerprint means the file on disk is already this
     * conversation and re-serializing it would be pure waste.
     */
    /** Snapshot messages: share immutable history containers, deep
     *  copy only the tail message that streaming mutates in place.
     *  Full-history deep copy on every partial save was O(history)
     *  on the UI thread; older messages are never mutated during
     *  streaming (star edits serialize their current state). */
    private static JSONArray copyMessagesTail(JSONArray src) {
        JSONArray out = new JSONArray();
        int n = src.length();
        for (int i = 0; i < n; i++) {
            Object v = src.opt(i);
            out.put(i == n - 1 ? copyJson(v, 0) : v);
        }
        return out;
    }

    /** Structural JSON copy sharing immutable leaves. */
    private static Object copyJson(Object v, int depth) {
        if (depth > 24) return v;
        if (v instanceof JSONObject) {
            JSONObject src = (JSONObject) v;
            JSONObject out = new JSONObject();
            java.util.Iterator<String> keys = src.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    out.put(k, copyJson(src.opt(k), depth + 1));
                } catch (Exception ignored) {
                }
            }
            return out;
        }
        if (v instanceof JSONArray) {
            JSONArray src = (JSONArray) v;
            JSONArray out = new JSONArray();
            for (int i = 0; i < src.length(); i++) {
                out.put(copyJson(src.opt(i), depth + 1));
            }
            return out;
        }
        return v;
    }

    /** String.hashCode() of s[from..to) without the
     *  substring copy (302 hot-path batch 5). */
    private static int sampleHash302(String s, int from302,
                                     int to302) {
        int h302 = 0;
        for (int i302 = from302; i302 < to302; i302++) {
            h302 = 31 * h302 + s.charAt(i302);
        }
        return h302;
    }

    private static String conversationPrint(Conversation c) {
        int n = c.messages == null ? 0 : c.messages.length();
        Object last = n > 0 ? c.messages.opt(n - 1) : null;
        // Cheap copy-stable summary of the tail message. The old
        // last.toString() serialized the whole tail (a tool image
        // is megabytes of base64) for EVERY conversation on EVERY
        // save, on the caller thread. Long strings contribute
        // length + sampled hash only.
        String lastText;
        if (last instanceof JSONObject) {
            JSONObject o = (JSONObject) last;
            StringBuilder sb = new StringBuilder();
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                Object v = o.opt(k);
                sb.append(k).append('=');
                if (v instanceof String) {
                    String s = (String) v;
                    if (s.length() <= 4096) {
                        sb.append(s.hashCode());
                    } else {
                        // Same sampled hashCodes, computed in
                        // place (302): substring(0,64) /
                        // substring(len-64) allocated two
                        // strings per long field per save.
                        sb.append(s.length()).append(':')
                                .append(sampleHash302(s, 0, 64))
                                .append(':')
                                .append(sampleHash302(s,
                                        s.length() - 64,
                                        s.length()));
                    }
                } else if (v instanceof JSONArray) {
                    sb.append('[').append(((JSONArray) v).length());
                } else if (v instanceof JSONObject) {
                    sb.append('{').append(((JSONObject) v).length());
                } else {
                    sb.append(v);
                }
                sb.append(';');
            }
            lastText = sb.toString();
        } else {
            lastText = last == null ? "" : String.valueOf(last);
        }
        // Content-based, copy-stable fingerprint. Identity hash made
        // every deep-copied snapshot look changed forever, so each
        // save re-copied and re-wrote every conversation.
        return c.updatedAt + "|" + n + "|"
                + lastText.length() + "|" + lastText.hashCode() + "|"
                + (c.title == null ? "" : c.title) + "|"
                + (c.model == null ? "" : c.model) + "|"
                + (c.assistantId == null ? "" : c.assistantId)
                + "|" + (c.providerId == null ? "" : c.providerId)
                + "|" + c.createdAt
                + "|" + c.titleManual + c.titleAuto;
    }

    private static String convFileName(String id) {
        return id.replaceAll("[^A-Za-z0-9._-]", "_") + ".json";
    }

    /**
     * Stream one conversation to its file: meta first, then each
     * message serialized individually, so peak memory is the
     * largest single message, never the whole history. Written to
     * a temp file and renamed over the old one.
     */
    private static boolean writeConversationFile(java.io.File dir,
                                                 Conversation c) {
        java.io.File tmp = new java.io.File(dir,
                convFileName(c.id) + ".tmp");
        java.io.File dst = new java.io.File(dir, convFileName(c.id));
        try {
            if (!dir.exists()) dir.mkdirs();
            JSONObject meta = new JSONObject();
            meta.put("id", c.id);
            meta.put("title", c.title);
            meta.put("createdAt", c.createdAt);
            meta.put("updatedAt", c.updatedAt);
            meta.put("assistantId", c.assistantId);
            meta.put("providerId", c.providerId);
            meta.put("model", c.model);
            meta.put("titleManual", c.titleManual);
            meta.put("titleAuto", c.titleAuto);
            String head = meta.toString();
            try (java.io.BufferedWriter w = new java.io.BufferedWriter(
                    new java.io.OutputStreamWriter(
                            new java.io.FileOutputStream(tmp),
                            StandardCharsets.UTF_8), 64 * 1024)) {
                w.write(head, 0, head.length() - 1);
                w.write(",\"messages\":[");
                JSONArray msgs = c.messages == null
                        ? new JSONArray() : c.messages;
                for (int i = 0; i < msgs.length(); i++) {
                    if (i > 0) w.write(',');
                    Object m = msgs.opt(i);
                    w.write(m == null ? "null" : m.toString());
                }
                w.write("]}");
            }
            if (!tmp.renameTo(dst)) {
                // API-24-safe replace (Files.move is API 26).
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) return false;
            }
            return true;
        } catch (Throwable e) {
            // Includes OutOfMemoryError: keep the previous file and
            // let the other conversations save; never crash here.
            try { tmp.delete(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private static void persistConversationsNow() {
        long gen = convPersistGen;
        List<Conversation> list = convPersistSnapshot;
        java.util.Set<String> snapshotLive = convPersistLiveIds;
        SharedPreferences target = convPersistSp;
        java.io.File dir = convPersistDir;
        convPersistPending = false;
        if (list == null || dir == null) return;
        java.util.Set<String> liveIds = snapshotLive != null
                ? new java.util.HashSet<>(snapshotLive)
                : new java.util.HashSet<>();
        boolean allWritten = true;
        for (Conversation c : list) {
            if (c == null || c.id == null || c.id.isEmpty()) continue;
            liveIds.add(c.id);
            String print = conversationPrint(c);
            synchronized (convPersistedPrint) {
                if (print.equals(convPersistedPrint.get(c.id))) continue;
            }
            // A message may be appended mid-write by the UI thread;
            // one retry with a fresh fingerprint covers it.
            boolean ok = writeConversationFile(dir, c);
            if (!ok) {
                try { Thread.sleep(120); } catch (Exception ignored) {}
                ok = writeConversationFile(dir, c);
            }
            if (ok) {
                synchronized (convPersistedPrint) {
                    convPersistedPrint.put(c.id, conversationPrint(c));
                    convPersistedIds.add(c.id);
                }
            } else {
                allWritten = false;
            }
        }
        // Remove files of deleted conversations.
        synchronized (convPersistedPrint) {
            java.util.Iterator<String> it = convPersistedIds.iterator();
            while (it.hasNext()) {
                String id = it.next();
                if (!liveIds.contains(id)) {
                    try {
                        new java.io.File(dir, convFileName(id)).delete();
                    } catch (Throwable ignored) {}
                    convPersistedPrint.remove(id);
                    it.remove();
                }
            }
        }
        convPersistDoneGen = Math.max(convPersistDoneGen, gen);
        // A save landed while we were writing: its debounce may have
        // been swallowed by convPersistPending, so requeue once.
        if (convPersistGen != gen) {
            PERSIST.execute(AiStore::persistConversationsNow);
        }
        if (allWritten && convLegacyPending && target != null) {
            convLegacyPending = false;
            try {
                target.edit().remove(K_CONVERSATIONS).apply();
            } catch (Throwable ignored) {}
        }
    }

    /** Flush any pending conversation write (call from onPause). */
    public void flushConversations() {
        synchronized (LOCK) {
            // Writes recorded before install already queued their
            // own single-file persists; make sure the parse that
            // replays + reconciles them is actually running.
            if (conversationCache == null && !pendingConvOps.isEmpty()) {
                kickConversationLoadLocked();
            }
            // Do not let the debounce window outlive a pause:
            // enqueue the latest snapshot of every id now (still
            // async on PERSIST, in record order vs deletes).
            drainPendingSavePersistsLocked();
        }
        if (convPersistGen <= convPersistDoneGen) return;
        PERSIST.execute(AiStore::persistConversationsNow);
    }

    private static Conversation conversationFromJson(JSONObject o) {
        Conversation c = new Conversation();
        c.id = o.optString("id", "");
        c.title = o.optString("title", "");
        c.createdAt = o.optLong("createdAt", 0);
        c.updatedAt = o.optLong("updatedAt", 0);
        c.assistantId = o.optString("assistantId", "");
        c.providerId = o.optString("providerId", "");
        c.model = o.optString("model", "");
        c.titleManual = o.optBoolean("titleManual", false);
        c.titleAuto = o.optBoolean("titleAuto", false);
        JSONArray m = o.optJSONArray("messages");
        c.messages = m == null ? new JSONArray() : m;
        return c;
    }

    // ---------- default provider / model ----------

    public String defaultProviderId() {
        return sp.getString(K_DEFAULT_PROVIDER, "");
    }

    public String defaultModel() {
        return sp.getString(K_DEFAULT_MODEL, "");
    }

    public void setDefault(String providerId, String model) {
        sp.edit()
                .putString(K_DEFAULT_PROVIDER, providerId == null ? "" : providerId)
                .putString(K_DEFAULT_MODEL, model == null ? "" : model)
                .apply();
    }

    // ---------- token usage ----------

    // Parsed usage cache, same pattern as the tool log
    // (300 hot-path batch 3): addUsage runs after every
    // round and re-parsed the whole month JSON, sorted all
    // day keys, and re-serialised it each time. Keyed by
    // the raw stored string; guarded by LOCK like its
    // callers. The sort/prune now only runs when the map
    // can actually exceed 31 days.
    private static JSONObject usageCache300;
    private static String usageCacheRaw300;

    private JSONObject usageLocked300() throws Exception {
        String raw = sp.getString(K_USAGE, "{}");
        if (usageCache300 != null && raw != null
                && raw.equals(usageCacheRaw300)) {
            return usageCache300;
        }
        JSONObject parsed = new JSONObject(raw == null ? "{}" : raw);
        usageCache300 = parsed;
        usageCacheRaw300 = raw;
        return parsed;
    }

    public void addUsage(int prompt, int completion, boolean estimated) {
        synchronized (LOCK) {
            if (prompt <= 0 && completion <= 0) return;
            try {
                JSONObject all = usageLocked300();
                String today = todayKey();
                JSONObject day = all.optJSONObject(today);
                if (day == null) day = new JSONObject();
                day.put("prompt", day.optInt("prompt", 0) + Math.max(0, prompt));
                day.put("completion", day.optInt("completion", 0) + Math.max(0, completion));
                day.put("estimated", day.optBoolean("estimated", false) || estimated);
                all.put(today, day);
                if (all.length() > 31) {
                    // Keep roughly the last month; keys are
                    // yyyy-MM-dd so they sort.
                    List<String> keys = new ArrayList<>();
                    Iterator<String> it = all.keys();
                    while (it.hasNext()) keys.add(it.next());
                    keys.sort(String::compareTo);
                    while (keys.size() > 31) all.remove(keys.remove(0));
                }
                String raw = all.toString();
                usageCache300 = all;
                usageCacheRaw300 = raw;
                sp.edit().putString(K_USAGE, raw).apply();
            } catch (Exception ignored) {
            }
        }
    }

    /** {date, prompt, completion, estimated} for today (local time). */
    public JSONObject todayUsage() {
        synchronized (LOCK) {
            String today = todayKey();
            JSONObject out = new JSONObject();
            try {
                JSONObject all = usageLocked300();
                JSONObject day = all.optJSONObject(today);
                out.put("date", today);
                out.put("prompt", day == null ? 0 : day.optInt("prompt", 0));
                out.put("completion", day == null ? 0 : day.optInt("completion", 0));
                out.put("estimated", day != null && day.optBoolean("estimated", false));
            } catch (Exception ignored) {
            }
            return out;
        }
    }

    private static String todayKey() {
        // Manual local-date key (300 batch 3): a fresh
        // SimpleDateFormat per usage read/write. Same
        // yyyy-MM-dd local date the formatter produced.
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int y = cal.get(java.util.Calendar.YEAR);
        int m = cal.get(java.util.Calendar.MONTH) + 1;
        int d = cal.get(java.util.Calendar.DAY_OF_MONTH);
        char[] out = new char[10];
        out[0] = (char) ('0' + (y / 1000) % 10);
        out[1] = (char) ('0' + (y / 100) % 10);
        out[2] = (char) ('0' + (y / 10) % 10);
        out[3] = (char) ('0' + y % 10);
        out[4] = '-';
        out[5] = (char) ('0' + m / 10);
        out[6] = (char) ('0' + m % 10);
        out[7] = '-';
        out[8] = (char) ('0' + d / 10);
        out[9] = (char) ('0' + d % 10);
        return new String(out);
    }

    // ---------- built-in tool permissions & call log ----------

    /** Normalizes a stored level; unknown values fall back to ask. */
    public static String normalizePermission(String level) {
        if (PERM_READONLY.equals(level) || PERM_FULL.equals(level)) return level;
        return PERM_ASK;
    }

    public static boolean isPermissionLevel(String level) {
        return PERM_READONLY.equals(level) || PERM_ASK.equals(level)
                || PERM_FULL.equals(level);
    }

    public static String permissionLabel(String level) {
        if (PERM_READONLY.equals(level)) return "只读";
        if (PERM_FULL.equals(level)) return "完全权限";
        return "询问用户";
    }

    public static String categoryLabel(String category) {
        if (CAT_FILE.equals(category)) return "文件";
        if (CAT_TERMINAL.equals(category)) return "终端";
        if (CAT_PIP.equals(category)) return "Pip";
        if (CAT_SETTINGS.equals(category)) return "设置";
        if (CAT_APP.equals(category)) return "App 动作";
        if (CAT_SENSITIVE.equals(category)) return "敏感读取";
        return "读取";
    }

    /** Pure resolution: a valid category override wins over the global. */
    public static String resolvePermission(String global, String categoryOverride) {
        if (isPermissionLevel(categoryOverride)) return categoryOverride;
        return normalizePermission(global);
    }

    /**
     * True for http:// to a non-local host: keys, auth headers and
     * chat content would travel unencrypted. LAN/localhost gateways
     * are a legitimate setup and do not warn.
     */
    public static boolean isCleartextNonLocal(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(java.util.Locale.ROOT);
        if (!u.startsWith("http://")) return false;
        String host = u.substring(7);
        int cut = host.length();
        for (char c : new char[]{'/', ':', '?', '#'}) {
            int i = host.indexOf(c);
            if (i >= 0 && i < cut) cut = i;
        }
        host = host.substring(0, cut);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        if (host.equals("localhost") || host.equals("127.0.0.1")
                || host.equals("::1") || host.endsWith(".local")) return false;
        if (host.startsWith("10.") || host.startsWith("192.168.")) return false;
        if (host.startsWith("172.")) {
            try {
                int second = Integer.parseInt(host.split("\\.")[1]);
                if (second >= 16 && second <= 31) return false;
            } catch (Exception ignored) {
            }
        }
        return !host.isEmpty();
    }

    /** User acknowledged cleartext for this host before. */
    public boolean cleartextAcked(String url) {
        return sp.getBoolean("ai2_http_ack_" + cleartextHost(url), false);
    }

    public void ackCleartext(String url) {
        sp.edit().putBoolean("ai2_http_ack_" + cleartextHost(url), true).apply();
    }

    private static String cleartextHost(String url) {
        try {
            String host = new java.net.URI(url.trim()).getHost();
            return host == null ? String.valueOf(url.hashCode())
                    : host.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return String.valueOf(url == null ? 0 : url.hashCode());
        }
    }

    /** Global level, default 询问用户 (ask). */
    public String toolPermissionGlobal() {
        return normalizePermission(sp.getString(K_TOOL_PERM_GLOBAL, PERM_ASK));
    }

    public void setToolPermissionGlobal(String level) {
        sp.edit().putString(K_TOOL_PERM_GLOBAL, normalizePermission(level)).apply();
    }

    /** Category override, or "" when the category follows the global. */
    public String toolPermissionCategory(String category) {
        if (category == null) return "";
        String v = sp.getString(K_TOOL_PERM_PREFIX + category, "");
        return isPermissionLevel(v) ? v : "";
    }

    /** Pass "" (or null) to clear the override back to following global. */
    public void setToolPermissionCategory(String category, String level) {
        if (category == null || category.isEmpty()) return;
        if (isPermissionLevel(level)) {
            sp.edit().putString(K_TOOL_PERM_PREFIX + category, level).apply();
        } else {
            sp.edit().remove(K_TOOL_PERM_PREFIX + category).apply();
        }
    }

    /** Effective level for a category (read tools are never gated). */
    public String effectiveToolPermission(String category) {
        if (CAT_READ.equals(category)) return PERM_FULL;
        return resolvePermission(toolPermissionGlobal(),
                toolPermissionCategory(category));
    }

    /** Short summary for the chat header, e.g. 询问用户 or 完全权限·文件只读. */
    public String toolPermissionSummary() {
        String global = toolPermissionGlobal();
        StringBuilder sb = new StringBuilder(permissionLabel(global));
        for (String cat : PERM_CATEGORIES) {
            String override = toolPermissionCategory(cat);
            if (!override.isEmpty() && !override.equals(global)) {
                sb.append("·").append(categoryLabel(cat))
                        .append(permissionLabel(override));
            }
        }
        return sb.toString();
    }

    // ---------- per-tool enable switches (MCP panel / MCP page) ----------
    // Default on; turning one off removes it from the schemas offered
    // to the model and refuses execution. Persisted per tool name.
    public boolean builtinToolEnabled(String name) {
        return sp.getBoolean("ai2_tool_on_" + name, true);
    }

    public void setBuiltinToolEnabled(String name, boolean enabled) {
        sp.edit().putBoolean("ai2_tool_on_" + name, enabled).apply();
    }

    /**
     * Records one built-in tool call locally (newest first, capped).
     * status: ok / denied / error. permission: the effective level the
     * call ran under ("read" for read tools).
     */
    // Parsed tool-log cache: addToolLog runs after every tool call
    // and used to re-parse + re-serialise the whole (<=100 entry)
    // JSON array each time. Keyed by the raw stored string, so an
    // external change still re-parses. Guarded by a static lock
    // because AiStore instances are created freely per call site.
    private static final Object TOOL_LOG_LOCK = new Object();
    private static JSONArray toolLogCache;
    private static String toolLogCacheRaw;

    public void addToolLog(String tool, String argsSummary,
                           String status, String permission) {
        addToolLog(tool, argsSummary, status, permission, "", 0);
    }

    public void addToolLog(String tool, String argsSummary,
                           String status, String permission,
                           String message, long durationMs) {
        synchronized (TOOL_LOG_LOCK) {
            try {
                JSONArray log = toolLogsLocked();
                JSONObject entry = new JSONObject();
                entry.put("time", System.currentTimeMillis());
                entry.put("tool", tool == null ? "" : tool);
                entry.put("args", argsSummary == null ? "" : argsSummary);
                entry.put("status", status == null ? "" : status);
                entry.put("permission",
                        permission == null ? "" : permission);
                entry.put("message", message == null ? "" : message);
                entry.put("durationMs", Math.max(0, durationMs));
                JSONArray out = new JSONArray();
                out.put(entry);
                for (int i = 0; i < log.length()
                        && out.length() < MAX_TOOL_LOG; i++) {
                    out.put(log.opt(i));
                }
                String raw = out.toString();
                toolLogCache = out;
                toolLogCacheRaw = raw;
                sp.edit().putString(K_TOOL_LOG, raw).apply();
            } catch (Exception ignored) {
            }
        }
    }

    /** Recent tool calls, newest first: [{time,tool,args,status,permission}]. */
    public JSONArray toolLogs() {
        synchronized (TOOL_LOG_LOCK) {
            return toolLogsLocked();
        }
    }

    private JSONArray toolLogsLocked() {
        try {
            String raw = sp.getString(K_TOOL_LOG, "[]");
            if (toolLogCache != null && raw != null
                    && raw.equals(toolLogCacheRaw)) {
                return toolLogCache;
            }
            JSONArray parsed = new JSONArray(raw == null ? "[]" : raw);
            toolLogCache = parsed;
            toolLogCacheRaw = raw;
            return parsed;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public void clearToolLogs() {
        synchronized (TOOL_LOG_LOCK) {
            toolLogCache = null;
            toolLogCacheRaw = null;
            sp.edit().remove(K_TOOL_LOG).apply();
        }
    }

    // ---------- token estimate & context compression ----------

    /**
     * Weighted token estimate: CJK ~0.75 token/char, ASCII word
     * chars ~0.28, whitespace ~0.1, other symbols ~0.5. Much closer
     * than chars/2 for mixed Chinese/code/JSON text.
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        // Bounded scan: a multi-MB tool result / pasted file must not
        // be walked char by char on every render/send. Sample the
        // head and scale; the estimate only drives display counts
        // and the rough context budget.
        int len = text.length();
        int scan = Math.min(len, 4096);
        double tokens = 0;
        for (int i = 0; i < scan; i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF || c >= 0x3400 && c <= 0x4DBF
                    || c >= 0xF900 && c <= 0xFAFF) {
                tokens += 0.75;
            } else if (c < 128) {
                // ASCII ranges instead of Character.* calls
                // per char (302): isLetterOrDigit below 128
                // is [A-Za-z0-9]; isWhitespace below 128 is
                // space, 0x09-0x0D and 0x1C-0x1F. Verified
                // over the whole BMP against the old body.
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9')) {
                    tokens += 0.28;
                } else if (c == ' ' || (c >= 0x09 && c <= 0x0D)
                        || (c >= 0x1C && c <= 0x1F)) {
                    tokens += 0.1;
                } else {
                    tokens += 0.5;
                }
            } else if (Character.isWhitespace(c)) {
                tokens += 0.1;
            } else {
                tokens += 0.5;
            }
        }
        if (scan < len) tokens = tokens * len / scan;
        return Math.max(1, (int) Math.round(tokens));
    }

    /**
     * Approximate serialized size of a JSON value WITHOUT building
     * the string: string lengths are O(1), so a base64 image part
     * costs nothing to size. Stops early once {@code cap} is passed
     * (returns some value &gt; cap), so sizing a huge message against
     * a small remaining budget is O(keys), not O(chars). Escapes are
     * not counted; callers use this for rough budgets only.
     */
    public static long estimateValueChars(Object v, long cap) {
        if (v == null || v == JSONObject.NULL) return 4;
        if (v instanceof String) return ((String) v).length() + 2L;
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            long sum = 2;
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                sum += k.length() + 3L
                        + estimateValueChars(o.opt(k), cap - sum);
                if (sum > cap) return sum;
            }
            return sum;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            long sum = 2;
            for (int i = 0; i < a.length(); i++) {
                sum += 1 + estimateValueChars(a.opt(i), cap - sum);
                if (sum > cap) return sum;
            }
            return sum;
        }
        return 16;
    }

    /** Capped serialized-size estimate of one message; see above. */
    public static long estimateMessageChars(JSONObject msg, long cap) {
        return msg == null ? 0 : estimateValueChars(msg, cap);
    }

    /**
     * Token estimate of one message's text content without
     * concatenating parts: string content is sampled by
     * {@link #estimateTokens(String)}, multimodal parts contribute
     * their text only (image payloads are never scanned).
     */
    public static int estimateMessageTokens(JSONObject msg) {
        if (msg == null) return 0;
        Object content = msg.opt("content");
        if (content instanceof String) {
            return estimateTokens((String) content);
        }
        if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            long sum = 0;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) {
                    sum += estimateTokens(part.optString("text", ""));
                }
            }
            return (int) Math.min(Integer.MAX_VALUE, sum);
        }
        return 0;
    }

    /** Total text length of a message's content, no concatenation. */
    public static long contentTextLength(JSONObject msg) {
        if (msg == null) return 0;
        Object content = msg.opt("content");
        if (content instanceof String) return ((String) content).length();
        if (content instanceof JSONArray) {
            JSONArray parts = (JSONArray) content;
            long sum = 0;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) sum += part.optString("text", "").length();
            }
            return sum;
        }
        return 0;
    }

    /**
     * Shallow copy of a message minus the named keys. Values (the
     * content string / parts array / tool_calls) are shared by
     * reference, so copying a message carrying a multi-MB image
     * costs O(keys), never a serialize+reparse deep copy. Callers
     * must treat shared nested values as read-only.
     */
    public static JSONObject shallowCopy(JSONObject msg, String... dropKeys) {
        JSONObject copy = new JSONObject();
        if (msg == null) return copy;
        Iterator<String> keys = msg.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            boolean drop = false;
            if (dropKeys != null) {
                for (String d : dropKeys) {
                    if (k.equals(d)) { drop = true; break; }
                }
            }
            if (drop) continue;
            try {
                copy.put(k, msg.opt(k));
            } catch (Exception ignored) {
            }
        }
        return copy;
    }

    /** How many recent messages are sent (context compression);
     *  0 = no count limit (char budget still applies). */
    public int contextKeepRecent() {
        return sp.getInt("ai2_context_keep_recent", 0); // default: unlimited, no compression
    }

    public void setContextKeepRecent(int keep) {
        sp.edit().putInt("ai2_context_keep_recent", Math.max(0, keep)).apply();
    }

    // ---------- chat preferences ----------

    /** Thinking depth 0..100 (slider); mapped to reasoning effort. */
    public int thinkingDepth() {
        return Math.max(0, Math.min(100, sp.getInt("ai2_thinking_depth", 50)));
    }

    public void setThinkingDepth(int depth) {
        sp.edit().putInt("ai2_thinking_depth",
                Math.max(0, Math.min(100, depth))).apply();
    }

    public boolean webSearchOn() {
        return sp.getBoolean("ai2_web_search", false);
    }

    public void setWebSearchOn(boolean on) {
        sp.edit().putBoolean("ai2_web_search", on).apply();
    }

    public String webSearchProvider() {
        return sp.getString("ai2_web_search_provider", "bing");
    }

    public void setWebSearchProvider(String provider) {
        sp.edit().putString("ai2_web_search_provider",
                provider == null ? "bing" : provider).apply();
    }

    /** Favorite models as "providerId\u0001model" entries. */
    public java.util.Set<String> favoriteModels() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            JSONArray a = new JSONArray(sp.getString("ai2_favorite_models", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i, ""));
        } catch (Exception ignored) {
        }
        out.remove("");
        return out;
    }

    public boolean isFavoriteModel(String providerId, String model) {
        return favoriteModels().contains(providerId + "\u0001" + model);
    }

    public void toggleFavoriteModel(String providerId, String model) {
        synchronized (LOCK) {
        java.util.Set<String> favorites = favoriteModels();
        String key = providerId + "\u0001" + model;
        if (favorites.contains(key)) favorites.remove(key);
        else favorites.add(key);
        sp.edit().putString("ai2_favorite_models",
                new JSONArray(favorites).toString()).apply();
        }
    }

    public boolean notifyOnDone() {
        return sp.getBoolean("ai2_notify_done", false);
    }

    public void setNotifyOnDone(boolean on) {
        sp.edit().putBoolean("ai2_notify_done", on).apply();
    }

    public boolean showTokenRow() {
        return sp.getBoolean("ai2_show_token_row", true);
    }

    public void setShowTokenRow(boolean show) {
        sp.edit().putBoolean("ai2_show_token_row", show).apply();
    }

    /** Raw per-day usage map {yyyy-MM-dd: {prompt, completion}}. */
    public JSONObject usageByDay() {
        synchronized (LOCK) {
            try {
                return new JSONObject(sp.getString(K_USAGE, "{}"));
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }


    // ---------- extensions (quick / inject / world / skills) ----------

    public static final String EXT_QUICK = "quick";
    public static final String EXT_INJECT = "inject";
    public static final String EXT_WORLD = "world";
    public static final String EXT_SKILLS = "skills";

    public static final class ExtensionItem {
        public String id = "";
        public String name = "";
        public String content = "";
        public String keywords = "";
        public boolean enabled = true;
    }

    private static String extKey(String kind) {
        return "ai2_ext_" + (kind == null ? EXT_QUICK : kind);
    }

    private static ExtensionItem copyExtension(ExtensionItem item) {
        ExtensionItem c = new ExtensionItem();
        c.id = item.id;
        c.name = item.name;
        c.content = item.content;
        c.keywords = item.keywords;
        c.enabled = item.enabled;
        return c;
    }

    public List<ExtensionItem> extensions(String kind) {
        synchronized (LOCK) {
            String key = extKey(kind);
            List<ExtensionItem> cached = extensionCache.get(key);
            if (cached == null) {
                cached = new ArrayList<>();
                try {
                    JSONArray a = new JSONArray(sp.getString(key, "[]"));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.optJSONObject(i);
                        if (o == null) continue;
                        ExtensionItem item = new ExtensionItem();
                        item.id = o.optString("id", "");
                        item.name = o.optString("name", "");
                        item.content = o.optString("content", "");
                        item.keywords = o.optString("keywords", "");
                        item.enabled = o.optBoolean("enabled", true);
                        if (!item.content.trim().isEmpty()) cached.add(item);
                    }
                } catch (Exception ignored) {
                }
                extensionCache.put(key, cached);
            }
            List<ExtensionItem> out = new ArrayList<>(cached.size());
            for (ExtensionItem item : cached) {
                if (!BuildConfig.DEV_TOOLS
                        && (isSelfCheckText(item.name)
                                || isSelfCheckText(item.content))) {
                    continue;
                }
                out.add(copyExtension(item));
            }
            return out;
        }
    }

    public void saveExtension(String kind, ExtensionItem item) {
        synchronized (LOCK) {
            if (item == null || item.content == null
                    || item.content.trim().isEmpty()) return;
            if (!BuildConfig.DEV_TOOLS && (isSelfCheckText(item.name)
                    || isSelfCheckText(item.content))) return;
            if (item.id == null || item.id.isEmpty()) {
                item.id = java.util.UUID.randomUUID().toString();
            }
            if (item.name == null || item.name.trim().isEmpty()) {
                // First line by scan, not split (291 hot-path):
                // content can be a whole skill/world-book entry.
                String trimmed = item.content.trim();
                int nl = trimmed.indexOf('\n');
                String first = (nl < 0 ? trimmed
                        : trimmed.substring(0, nl)).trim();
                item.name = first.length() > 20
                        ? first.substring(0, 20) + "…" : first;
            }
            List<ExtensionItem> list = extensions(kind);
            boolean replaced = false;
            for (int i = 0; i < list.size(); i++) {
                if (item.id.equals(list.get(i).id)) {
                    list.set(i, item);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(0, item);
            writeExtensions(kind, list);
        }
    }

    public void deleteExtension(String kind, String id) {
        synchronized (LOCK) {
            List<ExtensionItem> list = extensions(kind);
            list.removeIf(item -> id != null && id.equals(item.id));
            writeExtensions(kind, list);
        }
    }

    private void writeExtensions(String kind, List<ExtensionItem> list) {
        JSONArray a = new JSONArray();
        List<ExtensionItem> cached = new ArrayList<>(list.size());
        try {
            for (ExtensionItem item : list) {
                cached.add(copyExtension(item));
                JSONObject o = new JSONObject();
                o.put("id", item.id);
                o.put("name", item.name);
                o.put("content", item.content);
                o.put("keywords", item.keywords);
                o.put("enabled", item.enabled);
                a.put(o);
            }
        } catch (Exception ignored) {
        }
        extensionCache.put(extKey(kind), cached);
        sp.edit().putString(extKey(kind), a.toString()).apply();
    }

    /**
     * System-prompt block from enabled extensions: mode injections and
     * skills always apply; world-book entries apply when a keyword hits
     * the latest user text (entries without keywords always apply).
     */
    public String extensionPrompt(String latestUserText) {
        StringBuilder sb = new StringBuilder();
        appendExtensions(sb, EXT_INJECT, "模式注入", null);
        appendExtensions(sb, EXT_SKILLS, "Skills", null);
        appendExtensions(sb, EXT_WORLD, "世界书",
                latestUserText == null ? "" : latestUserText);
        return sb.toString().trim();
    }

    /** Delimiter of the old keyword split "[,，、\\s]+"
     *  (302): \\s is [ \t\n\u000B\f\r]. */
    private static boolean isKeywordDelim302(char c302) {
        return c302 == ',' || c302 == '，' || c302 == '、'
                || c302 == ' ' || c302 == '\t' || c302 == '\n'
                || c302 == '\u000B' || c302 == '\f'
                || c302 == '\r';
    }

    private void appendExtensions(StringBuilder sb, String kind,
                                  String label, String matchText) {
        for (ExtensionItem item : extensions(kind)) {
            if (!item.enabled) continue;
            if (matchText != null && item.keywords != null
                    && !item.keywords.trim().isEmpty()) {
                // Manual token scan (302 hot-path batch 5):
                // split("[,，、\\s]+") recompiled its regex
                // for every world-book entry on every send.
                // Tokens are the maximal non-delimiter runs,
                // exactly the non-empty split pieces.
                boolean hit = false;
                String keywords302 = item.keywords;
                int i302 = 0;
                int n302 = keywords302.length();
                while (i302 < n302 && !hit) {
                    while (i302 < n302 && isKeywordDelim302(
                            keywords302.charAt(i302))) {
                        i302++;
                    }
                    int start302 = i302;
                    while (i302 < n302 && !isKeywordDelim302(
                            keywords302.charAt(i302))) {
                        i302++;
                    }
                    if (i302 > start302 && matchText.contains(
                            keywords302.substring(start302, i302))) {
                        hit = true;
                    }
                }
                if (!hit) continue;
            }
            sb.append("\n【").append(label);
            if (item.name != null && !item.name.trim().isEmpty()) {
                sb.append(" · ").append(item.name.trim());
            }
            sb.append("】\n").append(item.content.trim()).append("\n");
        }
    }

    // ---------- context trimming ----------

    /**
     * Trims a message array to roughly maxChars of JSON text, keeping
     * every system message plus the most recent whole turns. An
     * assistant message carrying tool_calls and the tool results that
     * follow it form one unit and are never split, so the result never
     * starts with an orphan tool message or leaves a tool_calls
     * assistant without its results. The newest unit is always kept,
     * even if it alone exceeds the budget. Callers detect trimming by
     * comparing lengths. Sizing uses capped length estimates (never
     * serializes a message) and the result shares message objects
     * with the input — callers must not mutate them in place; use
     * {@link #shallowCopy} copy-on-write for the few they change.
     */
    public static JSONArray trimContext(JSONArray messages, int maxChars) {
        return trimContext(messages, maxChars, 0);
    }

    /**
     * Context compression: system messages plus only the most
     * recent keepRecent messages (whole tool units, never split),
     * additionally bounded by the char budget. Stored history is
     * untouched; only what is sent is compressed.
     */
    public static JSONArray trimContext(JSONArray messages, int maxChars,
                                        int keepRecent) {
        JSONArray out = new JSONArray();
        if (messages == null || messages.length() == 0) return out;
        if (maxChars <= 0) maxChars = 1;

        List<JSONObject> system = new ArrayList<>();
        List<List<JSONObject>> units = new ArrayList<>();
        int i = 0;
        while (i < messages.length()) {
            JSONObject m = messages.optJSONObject(i);
            i++;
            if (m == null) continue;
            String role = m.optString("role", "");
            if ("system".equals(role)) {
                system.add(m);
                continue;
            }
            List<JSONObject> unit = new ArrayList<>();
            unit.add(m);
            if ("assistant".equals(role) && m.optJSONArray("tool_calls") != null
                    && m.optJSONArray("tool_calls").length() > 0) {
                while (i < messages.length()) {
                    JSONObject next = messages.optJSONObject(i);
                    if (next == null || !"tool".equals(next.optString("role", ""))) break;
                    unit.add(next);
                    i++;
                }
            }
            units.add(unit);
        }

        long budget = maxChars;
        for (JSONObject m : system) {
            budget -= estimateMessageChars(m, Math.max(0, budget));
        }

        int keepFrom = units.size();
        long used = 0;
        for (int u = units.size() - 1; u >= 0; u--) {
            // Cap each unit's sizing at the remaining budget: a unit
            // bigger than that only needs to know it does not fit,
            // so base64 payloads are never serialized or scanned.
            long cap = Math.max(0, budget - used);
            long unitChars = 0;
            for (JSONObject m : units.get(u)) {
                unitChars += estimateMessageChars(m, cap - unitChars);
                if (unitChars > cap) break;
            }
            boolean isNewest = u == units.size() - 1;
            if (!isNewest && used + unitChars > budget) break;
            used += unitChars;
            keepFrom = u;
            if (used >= budget) break;
        }

        if (keepRecent > 0) {
            int kept = 0;
            for (int u = keepFrom; u < units.size(); u++) kept += units.get(u).size();
            while (kept > keepRecent && keepFrom < units.size() - 1) {
                kept -= units.get(keepFrom).size();
                keepFrom++;
            }
        }

        for (JSONObject m : system) out.put(m);
        for (int u = keepFrom; u < units.size(); u++) {
            for (JSONObject m : units.get(u)) out.put(m);
        }
        return out;
    }
}
