package com.yuez.yupy;

import android.content.Context;
import android.content.Intent;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Extra edit / read tools (v1.8.0), wired into BuiltinTools by the
 * parent: categoryOf / isBuiltin / CATALOG / schemas / execute all
 * delegate here for these names. Every result is a JSON object string
 * ({ok:true,...} or {ok:false,error,message}), same as BuiltinTools.
 *
 * Permissions mirror BuiltinTools.gate: CAT_READ never gated; other
 * categories follow AiStore.effectiveToolPermission — readonly
 * refuses, ask confirms once via ActionConfirmer (detail carries a
 * diff summary for edits), full runs directly. project_notes is
 * CAT_FILE as a whole, but its read action skips the gate inside
 * handle() (note: BuiltinTools' readonly pre-check still runs before
 * dispatch, so readonly blocks even notes-read until that pre-check
 * special-cases it).
 *
 * Paths: relative paths join the snapshot projectDir (filesDir/
 * ai_context.json), falling back to the default projects dir when no
 * project is open (same as BuiltinTools.create_file). Absolute paths
 * must stay inside the project, the app dir or /storage/emulated/0;
 * writes are limited to project / filesDir / shared storage. System
 * directories are always refused. read_external_file additionally
 * accepts other absolute paths outside those roots, still refusing
 * system dirs and other apps' private data.
 *
 * Backups: filesDir/ai_backups/ holds raw copies plus index.json
 * [{id,path,name,time,size,file}]. backupFile() is public so other
 * modules can reuse the same store.
 */
public final class ExtraEditTools {

    private ExtraEditTools() {}

    private static final int MAX_TEXT_CHARS = 2000000;
    private static final int MAX_DIFF_CHARS = 6000;
    private static final int MAX_BINARY_BYTES = 262144;
    private static final int MAX_IMAGE_BYTES = 4194304;
    private static final int MAX_BACKUPS = 200;
    private static final int MAX_ZIP_ENTRIES = 5000;
    private static final long MAX_ZIP_TOTAL = 200L * 1024 * 1024;
    private static final long MAX_ZIP_ENTRY = 100L * 1024 * 1024;
    private static final Object BACKUP_LOCK = new Object();

    // ---------- catalogue ----------

    public static final String[][] CATALOG = {
            {"patch_file", "锚点修改", "按唯一锚点文本替换文件片段（先备份）"},
            {"edit_lines", "按行修改", "替换/插入指定行范围（先备份）"},
            {"apply_multi_edits", "多文件批量修改", "多文件一次校验、一次确认、原子提交"},
            {"preview_edit", "预览修改", "只生成 diff 不写入"},
            {"list_backups", "列备份", "AI 修改前的备份清单"},
            {"restore_backup", "恢复备份", "把文件恢复到某次备份（恢复前再备份）"},
            {"cleanup_backups", "清理旧备份", "按保留条数/天数清理 ai_backups 旧备份"},
            {"format_code", "格式化代码", "black 格式化代码片段或项目 .py 文件"},
            {"rename_file", "重命名", "重命名项目内文件/文件夹"},
            {"move_file", "移动文件", "移动文件/文件夹到目标位置"},
            {"mkdir", "新建文件夹", "创建文件夹（含父目录）"},
            {"file_info", "文件信息", "大小/修改时间/类型/行数"},
            {"read_binary", "读二进制", "base64 读取，图片可供多模态查看"},
            {"read_external_file", "读外部文件", "读项目外绝对路径文本（按行区间）"},
            {"zip_project", "打包项目", "把当前项目打包为 zip"},
            {"unzip_file", "解压文件", "解压 zip 到项目内（防路径穿越）"},
            {"search_project", "搜索项目", "在项目文本文件里 grep 搜索"},
            {"outline", "文件大纲", "Python 类/函数签名与行号、imports"},
            {"project_outline", "项目大纲", "全项目 .py 大纲摘要"},
            {"read_file_range", "按行读文件", "按行区间读取文本文件"},
            {"editor_reveal", "定位到行", "在编辑器打开文件并定位到指定行"},
            {"project_notes", "项目笔记", "项目根 .yupy_notes.md 读写"},
    };

    public static boolean isExtra(String name) {
        if (name == null) return false;
        for (String[] row : CATALOG) {
            if (row[0].equals(name)) return true;
        }
        return false;
    }

    /** Permission category of a tool (AiStore.CAT_*). */
    public static String categoryOf(String name) {
        if (name == null) return AiStore.CAT_READ;
        switch (name) {
            case "patch_file":
            case "edit_lines":
            case "apply_multi_edits":
            case "restore_backup":
            case "cleanup_backups":
            case "format_code":
            case "rename_file":
            case "move_file":
            case "mkdir":
            case "zip_project":
            case "unzip_file":
            case "project_notes":
                return AiStore.CAT_FILE;
            case "editor_reveal":
                return AiStore.CAT_APP;
            default:
                return AiStore.CAT_READ;
        }
    }

    // ---------- schemas ----------

    private static JSONObject sProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "string");
        p.put("description", description);
        return p;
    }

    private static JSONObject iProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "integer");
        p.put("description", description);
        return p;
    }

    private static JSONObject bProp(String description) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "boolean");
        p.put("description", description);
        return p;
    }

    private static JSONObject enumProp(String description, String... values)
            throws Exception {
        JSONObject p = sProp(description);
        JSONArray options = new JSONArray();
        for (String v : values) options.put(v);
        p.put("enum", options);
        return p;
    }

    private static JSONObject tool(String name, String description,
                                   JSONObject properties,
                                   String... required) throws Exception {
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", properties);
        JSONArray req = new JSONArray();
        for (String r : required) req.put(r);
        params.put("required", req);
        params.put("additionalProperties", false);
        JSONObject fn = new JSONObject();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", params);
        JSONObject entry = new JSONObject();
        entry.put("type", "function");
        entry.put("function", fn);
        return entry;
    }

    public static void addSchemas(JSONArray tools) throws Exception {
        JSONObject p;

        p = new JSONObject();
        p.put("path", sProp("项目内相对路径或允许的绝对路径，如 main.py"));
        p.put("old_text", sProp("要替换的原文锚点，必须在文件中恰好出现一次，"
                + "带足上下文保证唯一；0 次或多次都会报错不写"));
        p.put("new_text", sProp("替换后的新文本（可为空字符串表示删除锚点）"));
        p.put("reason", sProp("可选：修改原因，简短说明给用户看"));
        p.put("allow_empty", bProp("可选：true 才允许结果为空文件覆盖非空源文件（默认禁止，防空快照误覆盖）"));
        tools.put(tool("patch_file",
                "锚点式修改文件一处：小改动优先用它，不要整文件重写。"
                        + "锚点唯一匹配才替换，写前自动备份并返回 diff，受文件权限等级控制",
                p, "path", "old_text", "new_text"));

        p = new JSONObject();
        p.put("path", sProp("项目内相对路径或允许的绝对路径"));
        p.put("start", iProp("起始行号，1-based，含该行"));
        p.put("end", iProp("结束行号，含该行；end=start-1 表示在 start 行前插入不删除"));
        p.put("new_content", sProp("新内容（可多行；为空字符串表示删除该行范围）"));
        p.put("allow_empty", bProp("可选：true 才允许结果为空文件覆盖非空源文件（默认禁止，防空快照误覆盖）"));
        tools.put(tool("edit_lines",
                "按行范围修改文件：替换 start..end 行或在某行前插入。"
                        + "写前自动备份并返回 diff，受文件权限等级控制",
                p, "path", "start", "end", "new_content"));

        JSONObject itemProps = new JSONObject();
        itemProps.put("path", sProp("项目内相对路径或允许的绝对路径"));
        itemProps.put("old_text", sProp("锚点原文（与 new_text 配对，须唯一匹配）"));
        itemProps.put("new_text", sProp("锚点替换后的新文本"));
        itemProps.put("new_content", sProp("整文件新内容（与锚点二选一；文件不存在则新建）"));
        JSONObject item = new JSONObject();
        item.put("type", "object");
        item.put("properties", itemProps);
        item.put("required", new JSONArray().put("path"));
        item.put("additionalProperties", false);
        JSONObject editsProp = new JSONObject();
        editsProp.put("type", "array");
        editsProp.put("description", "编辑列表，每项 {path,old_text,new_text} 或 {path,new_content}；"
                + "同一文件多项按顺序依次应用");
        editsProp.put("items", item);
        p = new JSONObject();
        p.put("edits", editsProp);
        p.put("allow_empty", bProp("可选：true 才允许某文件结果为空覆盖非空源文件（默认禁止，防空快照误覆盖）"));
        tools.put(tool("apply_multi_edits",
                "多文件批量修改：先全部校验，任一失败全部不写；一次权限确认展示全部 diff 摘要；"
                        + "逐文件备份后原子提交，失败自动回滚。跨文件改动优先用它，受文件权限等级控制",
                p, "edits"));

        p = new JSONObject();
        p.put("path", sProp("项目内相对路径或允许的绝对路径"));
        p.put("old_text", sProp("锚点原文（与 new_text 配对预览）"));
        p.put("new_text", sProp("锚点替换后的新文本"));
        p.put("new_content", sProp("整文件新内容（与锚点二选一预览）"));
        tools.put(tool("preview_edit",
                "预览一次修改的 diff 和增删行摘要，不写入文件（只读）",
                p, "path"));

        p = new JSONObject();
        p.put("limit", iProp("可选：最多返回条数，默认 50，上限 200（新到旧）"));
        tools.put(tool("list_backups",
                "列出 AI 修改前的备份（id/原路径/时间/大小，只读），恢复时用 restore_backup",
                p));

        p = new JSONObject();
        p.put("id", sProp("备份 id（list_backups 返回的 id）"));
        p.put("path", sProp("或原文件路径/文件名，恢复该文件最近一次备份"));
        tools.put(tool("restore_backup",
                "恢复一次备份到原文件位置，恢复前会先备份当前内容，受文件权限等级控制",
                p));

        p = new JSONObject();
        p.put("keep_latest", iProp("可选：保留最近多少条备份，默认 20（0 表示不按条数保留）"));
        p.put("older_than_days", iProp("可选：只删早于多少天的备份，默认 0（不按天数限制）；与 keep_latest 同时满足才删"));
        p.put("dry_run", bProp("可选：true 只汇报将删多少条/多大，不真删（不弹确认）"));
        tools.put(tool("cleanup_backups",
                "清理 AI 修改备份（ai_backups）：保留最近 keep_latest 条，"
                        + "其余（且早于 older_than_days 天，若设置）删除，并清掉失效索引与孤儿文件。"
                        + "dry_run=true 先看将删多少。受文件权限等级控制",
                p));

        p = new JSONObject();
        p.put("path", sProp("可选：项目内 .py 文件路径；只给 path 时格式化并写回（先备份）"));
        p.put("code", sProp("可选：直接格式化这段代码并返回 formatted，不写文件（与 path 二选一，优先 code）"));
        p.put("apply", bProp("可选：path 模式是否写回，默认 true；false 只返回格式化结果与 diff 不写"));
        tools.put(tool("format_code",
                "用预装 black 格式化 Python 代码：给 code 返回 formatted；给 path 格式化该文件"
                        + "（apply 默认写回，先备份，可 restore_backup 恢复）。语法错误返回 line/col。"
                        + "写回受文件权限等级控制；只格式化片段/预览不写文件时只读权限也可用",
                p));

        p = new JSONObject();
        p.put("path", sProp("要重命名的文件/文件夹路径"));
        p.put("new_name", sProp("新名字（不含路径分隔符，与 new_path 二选一）"));
        p.put("new_path", sProp("或新完整路径（项目内/允许路径）"));
        tools.put(tool("rename_file",
                "重命名文件或文件夹，目标已存在会报错，受文件权限等级控制",
                p, "path"));

        p = new JSONObject();
        p.put("path", sProp("要移动的文件/文件夹路径"));
        p.put("dest", sProp("目标路径；若 dest 是已有文件夹则移入其内"));
        tools.put(tool("move_file",
                "移动文件或文件夹，目标已存在会报错，受文件权限等级控制",
                p, "path", "dest"));

        p = new JSONObject();
        p.put("path", sProp("要创建的文件夹路径（父目录一并创建）"));
        tools.put(tool("mkdir",
                "创建文件夹，受文件权限等级控制", p, "path"));

        p = new JSONObject();
        p.put("path", sProp("文件/文件夹路径"));
        tools.put(tool("file_info",
                "查看文件信息：大小、修改时间、类型、文本行数等（只读）",
                p, "path"));

        p = new JSONObject();
        p.put("path", sProp("文件路径"));
        p.put("offset", iProp("可选：起始字节偏移，默认 0"));
        p.put("length", iProp("可选：读取字节数，默认 65536，上限 262144（图片默认整图，上限 4MB）"));
        tools.put(tool("read_binary",
                "以 base64 读取二进制文件（限长）；图片文件额外返回 image{mime,base64} 供多模态查看（只读）",
                p, "path"));

        p = new JSONObject();
        p.put("path", sProp("项目外绝对路径，如 /storage/emulated/0/Download/a.txt"));
        p.put("offset", iProp("可选：起始行号 1-based，默认 1"));
        p.put("limit", iProp("可选：读取行数，默认 500，上限 2000"));
        tools.put(tool("read_external_file",
                "读取项目外绝对路径的文本文件（按行区间；系统目录拒绝，只读）",
                p, "path"));

        p = new JSONObject();
        p.put("dest", sProp("可选：zip 输出路径，默认项目目录下「项目名.zip」"));
        tools.put(tool("zip_project",
                "把当前项目打包为 zip（跳过 .git/__pycache__），返回路径/大小/文件数，"
                        + "受文件权限等级控制",
                p));

        p = new JSONObject();
        p.put("path", sProp("zip 文件路径"));
        p.put("dest", sProp("可选：解压目标目录，默认项目内以 zip 名命名的文件夹"));
        tools.put(tool("unzip_file",
                "解压 zip 到项目内目录（防路径穿越；覆盖已有文件前先备份），受文件权限等级控制",
                p, "path"));

        p = new JSONObject();
        p.put("pattern", sProp("要搜索的文本（regex=true 时为正则表达式）"));
        p.put("glob", sProp("可选：文件名通配，如 *.py 或 src/**/*.py"));
        p.put("regex", bProp("可选：pattern 是否按正则匹配，默认 false"));
        p.put("ignoreCase", bProp("可选：是否忽略大小写，默认 false"));
        p.put("maxResults", iProp("可选：最多返回条数，默认 100，上限 500"));
        tools.put(tool("search_project",
                "在当前项目文本文件里 grep 搜索，返回 文件:行号:内容（跳过二进制/大文件/.git，只读）。"
                        + "找定义/引用先用它，不要逐个读文件",
                p, "pattern"));

        p = new JSONObject();
        p.put("path", sProp("Python 文件路径"));
        tools.put(tool("outline",
                "解析 Python 文件大纲：类/函数/方法签名、行号、装饰器、嵌套父级和 imports（只读）",
                p, "path"));

        tools.put(tool("project_outline",
                "全项目 .py 文件大纲摘要：每文件类/函数清单（只读）",
                new JSONObject()));

        p = new JSONObject();
        p.put("path", sProp("文本文件路径"));
        p.put("offset", iProp("起始行号，1-based"));
        p.put("limit", iProp("读取行数，上限 2000"));
        tools.put(tool("read_file_range",
                "按行区间读取文本文件（只读），大文件先 outline/search 再定点读",
                p, "path", "offset", "limit"));

        p = new JSONObject();
        p.put("path", sProp("要在编辑器打开的文件路径"));
        p.put("line", iProp("定位行号，1-based"));
        p.put("endLine", iProp("可选：选区结束行，默认等于 line"));
        tools.put(tool("editor_reveal",
                "在编辑器打开文件并定位/选中指定行，给用户指出位置时用（受 App 动作权限控制）",
                p, "path", "line"));

        p = new JSONObject();
        p.put("action", enumProp("read 读 / write 覆盖写 / append 追加", "read", "write", "append"));
        p.put("content", sProp("write/append 时的笔记内容（Markdown）"));
        tools.put(tool("project_notes",
                "项目根 .yupy_notes.md 笔记：记录项目结构/约定/待办，跨对话延续上下文。"
                        + "read 只读，write/append 受文件权限等级控制",
                p, "action"));
    }

    // ---------- execution ----------

    private static final class Fail extends Exception {
        final String code;
        Fail(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    public static String handle(Context ctx,
                                BuiltinTools.ActionConfirmer confirmer,
                                String name, JSONObject args) throws Exception {
        Context app = ctx.getApplicationContext();
        if (args == null) args = new JSONObject();
        try {
            switch (name == null ? "" : name) {
                case "patch_file": return patchFile(app, confirmer, args);
                case "edit_lines": return editLines(app, confirmer, args);
                case "apply_multi_edits": return applyMultiEdits(app, confirmer, args);
                case "preview_edit": return previewEdit(app, args);
                case "list_backups": return listBackups(app, args);
                case "restore_backup": return restoreBackup(app, confirmer, args);
                case "cleanup_backups": return cleanupBackups(app, confirmer, args);
                case "format_code": return formatCodeTool(app, confirmer, args);
                case "rename_file": return renameFile(app, confirmer, args);
                case "move_file": return moveFile(app, confirmer, args);
                case "mkdir": return mkdir(app, confirmer, args);
                case "file_info": return fileInfo(app, args);
                case "read_binary": return readBinary(app, args);
                case "read_external_file": return readExternalFile(app, args);
                case "zip_project": return zipProject(app, confirmer, args);
                case "unzip_file": return unzipFile(app, confirmer, args);
                case "search_project": return searchProject(app, args);
                case "outline": return outline(app, args);
                case "project_outline": return projectOutline(app);
                case "read_file_range": return readFileRange(app, args);
                case "editor_reveal": return editorReveal(app, confirmer, args);
                case "project_notes": return projectNotes(app, confirmer, args);
                default:
                    return err("unknown_tool", "未知工具：" + name);
            }
        } catch (Fail f) {
            return err(f.code, f.getMessage());
        } catch (Exception e) {
            String msg = e.getMessage();
            return err("exception",
                    msg == null || msg.isEmpty() ? e.getClass().getSimpleName() : msg);
        }
    }

    private static JSONObject ok() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static String err(String code, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", code);
            o.put("message", message == null ? "" : message);
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n…（已截断，共 " + s.length() + " 字符）";
    }

    /**
     * Permission gate, same semantics as BuiltinTools.gate. Returns
     * null when the action may proceed, else a JSON denial string.
     */
    private static String gate(Context ctx,
                               BuiltinTools.ActionConfirmer confirmer,
                               String tool, String category,
                               String title, String detail) {
        String level = new AiStore(ctx).effectiveToolPermission(category);
        if (AiStore.PERM_FULL.equals(level)) return null;
        if (AiStore.PERM_READONLY.equals(level)) {
            return err("permission_denied",
                    "当前" + AiStore.categoryLabel(category)
                            + "权限为只读，已拒绝 " + tool
                            + "。用户可在 AI 设置的「工具权限」里改等级。");
        }
        if (confirmer == null || !confirmer.confirm(tool, title, detail)) {
            return err("user_rejected", "用户拒绝了 " + tool);
        }
        return null;
    }

    // ---------- args helpers ----------

    private static boolean hasArg(JSONObject args, String... keys) {
        for (String k : keys) {
            if (args.has(k) && !args.isNull(k)) return true;
        }
        return false;
    }

    private static String strArg(JSONObject args, String... keys) {
        for (String k : keys) {
            if (args.has(k) && !args.isNull(k)) {
                Object v = args.opt(k);
                return v == null ? "" : String.valueOf(v);
            }
        }
        return "";
    }

    private static int intArg(JSONObject args, int fallback, String... keys) {
        for (String k : keys) {
            if (args.has(k) && !args.isNull(k)) return args.optInt(k, fallback);
        }
        return fallback;
    }

    // ---------- snapshot & path resolution ----------

    private static JSONObject snapshot(Context ctx) {
        return BuiltinTools.snapshotCached(ctx);
    }

    private static String projectDirPath(Context ctx) {
        return snapshot(ctx).optString("projectDir", "").trim();
    }

    private static File requireProject(Context ctx) throws Fail {
        String pd = projectDirPath(ctx);
        if (pd.isEmpty()) {
            throw new Fail("no_project", "当前没有打开的项目（编辑器快照无 projectDir）");
        }
        File dir = new File(pd);
        if (!dir.isDirectory()) {
            throw new Fail("no_project", "项目目录不存在：" + pd);
        }
        try {
            return dir.getCanonicalFile();
        } catch (IOException e) {
            return dir;
        }
    }

    private static String canonPath(File f) {
        try {
            return f.getCanonicalPath();
        } catch (Exception e) {
            return f.getAbsolutePath();
        }
    }

    private static boolean isUnder(String path, String root) {
        if (root == null || root.isEmpty()) return false;
        return path.equals(root) || path.startsWith(root + "/");
    }

    private static final String[] SYSTEM_ROOTS = {
            "/system", "/proc", "/sys", "/dev", "/vendor", "/apex",
            "/product", "/odm", "/etc", "/bin", "/sbin", "/usr", "/root",
            "/data/app", "/data/system", "/data/misc", "/data/local",
            "/data/property", "/data/resource-cache",
    };

    private static boolean isSystemPath(String path) {
        for (String root : SYSTEM_ROOTS) {
            if (isUnder(path, root)) return true;
        }
        return false;
    }

    private static String appDirPath(Context ctx) {
        File parent = ctx.getFilesDir().getParentFile();
        return parent == null ? "" : canonPath(parent);
    }

    private static boolean inStorage(Context ctx, String path) {
        if (isUnder(path, "/storage/emulated/0") || isUnder(path, "/sdcard")) {
            return true;
        }
        File ext = ctx.getExternalFilesDir(null);
        return ext != null && isUnder(path, canonPath(ext));
    }

    /**
     * Resolves a tool path. Relative joins projectDir (or the default
     * projects dir). Absolute must be inside project / app dir /
     * shared storage; writes narrow to project / filesDir / storage.
     */
    private static File resolve(Context ctx, String raw, boolean write)
            throws Fail {
        if (raw == null || raw.trim().isEmpty()) {
            throw new Fail("missing_arg", "缺少文件路径");
        }
        String t = raw.trim();
        if (t.indexOf('\0') >= 0) throw new Fail("bad_path", "路径含非法字符");
        if (t.startsWith("content://")) {
            throw new Fail("unsupported_uri",
                    "本工具不支持 content:// 路径，请传真实文件路径，或用 propose_edit/write_file 改编辑器文件");
        }
        File f;
        if (t.startsWith("/")) {
            f = new File(t);
        } else {
            String pd = projectDirPath(ctx);
            File base = pd.isEmpty() ? new Prefs(ctx).projectsDir() : new File(pd);
            f = new File(base, t);
        }
        File canon;
        try {
            canon = f.getCanonicalFile();
        } catch (IOException e) {
            throw new Fail("bad_path", "无法解析路径：" + raw);
        }
        String path = canon.getPath();
        if (Io.isAppPrivateData(ctx, canon)) {
            throw new Fail("dangerous_path", "拒绝访问 App 私有数据（会话/备份/草稿/凭据）：" + path);
        }
        if (isSystemPath(path)) {
            throw new Fail("dangerous_path", "拒绝操作系统目录：" + path);
        }
        String pd = projectDirPath(ctx);
        boolean inProject = !pd.isEmpty() && isUnder(path, canonPath(new File(pd)));
        String filesDir = canonPath(ctx.getFilesDir());
        boolean inFiles = isUnder(path, filesDir);
        boolean inApp = isUnder(path, appDirPath(ctx));
        boolean inShared = inStorage(ctx, path);
        if (write) {
            if (!inProject && !inFiles && !inShared) {
                throw new Fail("outside_allowed",
                        "写操作只允许项目内、App 目录或 /storage/emulated/0 下：" + path);
            }
            if (isUnder(path, filesDir + "/ai_backups")) {
                throw new Fail("dangerous_path", "不能直接改备份目录：" + path);
            }
            // filesDir holds site-packages (.pth persistence),
            // conversations, drafts and state: AI file writes
            // there bypass terminal gating. Only projects/.
            if (inFiles && !inProject
                    && !isUnder(path, filesDir + "/projects")) {
                throw new Fail("dangerous_path",
                        "不能直接改 App 内部目录（仅项目目录可写）：" + path);
            }
            String name = canon.getName();
            if (filesDir.equals(canonPath(canon.getParentFile() == null
                    ? canon : canon.getParentFile()))
                    && (name.equals("ai_context.json") || name.equals("ai_undo.json")
                    || name.equals("pending_replace.json")
                    || name.equals("editor_reveal.json"))) {
                throw new Fail("dangerous_path", "不能直接改 App 内部状态文件：" + name);
            }
        } else {
            if (!inProject && !inApp && !inShared) {
                throw new Fail("outside_allowed",
                        "只允许读项目内、App 目录或 /storage/emulated/0 下的文件：" + path
                                + "；项目外文件请用 read_external_file");
            }
            String app = appDirPath(ctx);
            if (isUnder(path, app + "/shared_prefs")
                    || isUnder(path, app + "/databases")) {
                throw new Fail("dangerous_path", "拒绝读取凭据/数据库目录：" + path);
            }
        }
        return canon;
    }

    /** Absolute path outside the usual roots (read_external_file). */
    private static File resolveExternal(Context ctx, String raw) throws Fail {
        if (raw == null || raw.trim().isEmpty()) {
            throw new Fail("missing_arg", "缺少文件路径");
        }
        String t = raw.trim();
        if (!t.startsWith("/")) {
            throw new Fail("bad_path", "read_external_file 需要绝对路径：" + raw);
        }
        if (t.indexOf('\0') >= 0) throw new Fail("bad_path", "路径含非法字符");
        File canon;
        try {
            canon = new File(t).getCanonicalFile();
        } catch (IOException e) {
            throw new Fail("bad_path", "无法解析路径：" + raw);
        }
        String path = canon.getPath();
        if (isSystemPath(path)) {
            throw new Fail("dangerous_path", "拒绝读系统目录：" + path);
        }
        if (isUnder(path, appDirPath(ctx))) {
            // Own private dir holds provider keys / MCP auth in
            // shared_prefs; external reads must never reach it.
            throw new Fail("dangerous_path", "拒绝读 App 私有目录：" + path);
        }
        if (path.startsWith("/data/data/") || path.startsWith("/data/user/")) {
            throw new Fail("dangerous_path", "拒绝读其他应用的私有数据：" + path);
        }
        return canon;
    }

    /** Read resolution that also accepts external absolute paths. */
    private static File resolveReadFlexible(Context ctx, String raw)
            throws Fail {
        try {
            return resolve(ctx, raw, false);
        } catch (Fail f) {
            if ("outside_allowed".equals(f.code) && raw != null
                    && raw.trim().startsWith("/")) {
                return resolveExternal(ctx, raw);
            }
            throw f;
        }
    }

    private static File requireFile(File f, String raw) throws Fail {
        if (!f.exists()) throw new Fail("not_found", "文件不存在：" + raw);
        if (f.isDirectory()) throw new Fail("is_directory", "是文件夹不是文件：" + raw);
        return f;
    }

    private static String readText(File f) throws Exception {
        if (f.length() > MAX_TEXT_CHARS * 3L) {
            throw new Fail("too_large",
                    "文件过大（" + Io.humanSize(f.length()) + "），请用 read_file_range 分段读");
        }
        String content = Io.read(f);
        if (content.length() > MAX_TEXT_CHARS) {
            throw new Fail("too_large",
                    "文件过大（" + content.length() + " 字符），请用 read_file_range 分段读");
        }
        return content;
    }

    // ---------- backups ----------

    private static File backupDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "ai_backups");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    // In-memory index cache keyed by file stamp: backupFile runs on
    // every AI write and used to re-read + re-parse the whole
    // (<=200 entry) index.json each time. Callers hold BACKUP_LOCK
    // or accept a snapshot; the returned array is the live cache,
    // so mutating callers must write it back via writeBackupIndex.
    private static JSONArray backupIndexCache;
    private static long backupIndexStamp = -1L;
    private static String backupIndexPath = "";

    private static JSONArray readBackupIndex(Context ctx) {
        try {
            File index = new File(backupDir(ctx), "index.json");
            long stamp = index.exists()
                    ? index.lastModified() * 31L + index.length() : -1L;
            if (backupIndexCache != null && stamp == backupIndexStamp
                    && index.getAbsolutePath().equals(backupIndexPath)) {
                return backupIndexCache;
            }
            JSONArray parsed = index.exists()
                    ? new JSONArray(Io.read(index)) : new JSONArray();
            backupIndexCache = parsed;
            backupIndexStamp = stamp;
            backupIndexPath = index.getAbsolutePath();
            return parsed;
        } catch (Exception ignored) {
        }
        return new JSONArray();
    }

    private static void writeBackupIndex(Context ctx, JSONArray index)
            throws Exception {
        File file = new File(backupDir(ctx), "index.json");
        Io.write(file, index.toString());
        backupIndexCache = index;
        backupIndexStamp = file.lastModified() * 31L + file.length();
        backupIndexPath = file.getAbsolutePath();
    }

    /**
     * Copies target into filesDir/ai_backups/ and records it in
     * index.json. Returns the backup id, or null when there is
     * nothing to back up / the copy failed. Reusable by other modules.
     */
    public static String backupFile(Context context, File target) {
        if (context == null || target == null) return null;
        Context ctx = context.getApplicationContext();
        synchronized (BACKUP_LOCK) {
            try {
                if (!target.isFile()) return null;
                // vc379: a 500MB target copied on every AI edit
                // filled storage; restore also read it whole.
                if (target.length() > 64L * 1024 * 1024) return null;
                File dir = backupDir(ctx);
                if (!dir.isDirectory()) return null;
                String id;
                File dest;
                do {
                    id = System.currentTimeMillis() + "-"
                            + Integer.toHexString(
                                    (int) (Math.random() * 0xFFFFFF));
                    dest = new File(dir, id + "_"
                            + Io.sanitizeName(target.getName(), "file"));
                } while (dest.exists());
                copyFile(target, dest);
                JSONArray index = readBackupIndex(ctx);
                JSONObject entry = new JSONObject();
                entry.put("id", id);
                entry.put("path", canonPath(target));
                entry.put("name", target.getName());
                entry.put("time", System.currentTimeMillis());
                entry.put("size", target.length());
                entry.put("file", dest.getName());
                index.put(entry);
                while (index.length() > MAX_BACKUPS) {
                    JSONObject old = index.optJSONObject(0);
                    index.remove(0);
                    if (old != null) {
                        new File(dir, old.optString("file", "")).delete();
                    }
                }
                writeBackupIndex(ctx, index);
                return id;
            } catch (Exception e) {
                return null;
            }
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = new BufferedInputStream(new FileInputStream(from));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
    }

    private static void writeBytesAtomic(File target, byte[] bytes)
            throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp-" + System.nanoTime());
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.flush();
        }
        if (!tmp.renameTo(target)) {
            try {
                copyFile(tmp, target);
            } finally {
                tmp.delete();
            }
        }
    }

    // ---------- edit helpers ----------

    /**
     * D5 snapshot/source consistency guard: an empty result must
     * never silently overwrite a non-empty source file. The classic
     * failure is an empty editor snapshot (code="") being treated
     * as the file's real content and written back over it. Clearing
     * a file on purpose stays possible with allow_empty=true.
     */
    private static void guardEmptyOverwrite(String oldContent,
                                            String newContent,
                                            boolean allowEmpty,
                                            String display) throws Fail {
        if (!allowEmpty && oldContent != null && !oldContent.trim().isEmpty()
                && (newContent == null || newContent.trim().isEmpty())) {
            throw new Fail("empty_overwrite_blocked",
                    "已阻止空内容覆盖非空文件 " + display + "（原 "
                            + oldContent.length() + " 字符）：这通常是空快照"
                            + "误当源文件。先 get_current_code 核对 "
                            + "diskPath/diskChars/differs；确要清空文件请传 "
                            + "allow_empty=true，或用 delete_file 删除");
        }
    }

    private static boolean allowEmptyArg(JSONObject args) {
        return args != null && (args.optBoolean("allow_empty", false)
                || args.optBoolean("allowEmpty", false));
    }

    private static JSONObject diffSummary(String diff) throws Exception {
        int added = 0;
        int removed = 0;
        if (diff != null && !diff.isEmpty()) {
            for (String line : diff.split("\n")) {
                if (line.startsWith("+") && !line.startsWith("+++")) added++;
                else if (line.startsWith("-") && !line.startsWith("---")) removed++;
            }
        }
        JSONObject s = new JSONObject();
        s.put("addedLines", added);
        s.put("removedLines", removed);
        return s;
    }

    private static String diffSummaryText(String diff) {
        try {
            JSONObject s = diffSummary(diff);
            return "+" + s.optInt("addedLines", 0)
                    + " / -" + s.optInt("removedLines", 0) + " 行";
        } catch (Exception e) {
            return "";
        }
    }

    private static int countOccurrences(String content, String anchor) {
        int count = 0;
        int idx = 0;
        while (true) {
            idx = content.indexOf(anchor, idx);
            if (idx < 0) return count;
            count++;
            idx += Math.max(1, anchor.length());
        }
    }

    /** Unique-anchor replacement; throws Fail, never writes. */
    private static String computePatch(String content, String oldText,
                                       String newText, String display)
            throws Fail {
        if (oldText == null || oldText.isEmpty()) {
            throw new Fail("missing_arg", "old_text 不能为空（锚点需带足上下文）");
        }
        int count = countOccurrences(content, oldText);
        if (count == 0) {
            throw new Fail("anchor_not_found",
                    display + " 里找不到锚点 old_text，未修改。先读文件确认原文（注意空格/缩进）");
        }
        if (count > 1) {
            throw new Fail("anchor_not_unique",
                    display + " 里锚点出现 " + count + " 次，未修改。请把 old_text 扩到唯一（含上下文行）");
        }
        int idx = content.indexOf(oldText);
        return content.substring(0, idx) + newText
                + content.substring(idx + oldText.length());
    }

    private static String patchFile(Context ctx,
                                    BuiltinTools.ActionConfirmer confirmer,
                                    JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolve(ctx, rawPath, true), rawPath);
        if (!hasArg(args, "old_text", "oldText")) {
            throw new Fail("missing_arg", "缺少 old_text");
        }
        if (!hasArg(args, "new_text", "newText")) {
            throw new Fail("missing_arg", "缺少 new_text");
        }
        String oldText = strArg(args, "old_text", "oldText");
        String newText = strArg(args, "new_text", "newText");
        String reason = strArg(args, "reason").trim();
        String oldContent = readText(file);
        String newContent = computePatch(oldContent, oldText, newText, file.getName());
        guardEmptyOverwrite(oldContent, newContent,
                allowEmptyArg(args), file.getName());
        String diff = BuiltinTools.unifiedDiff(oldContent, newContent, file.getName());
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        if (diff.isEmpty()) {
            o.put("applied", false);
            o.put("note", "内容无变化，未修改");
            return o.toString();
        }
        String detail = "工具：patch_file\n修改文件：" + file.getAbsolutePath()
                + (reason.isEmpty() ? "" : "\n原因：" + reason)
                + "\n变更：" + diffSummaryText(diff)
                + "\n修改前会备份，可用 restore_backup 恢复。\n\n"
                + truncate(diff, 3000);
        String denied = gate(ctx, confirmer, "patch_file", AiStore.CAT_FILE,
                "AI 想修改文件", detail);
        if (denied != null) return denied;
        String backupId = backupFile(ctx, file);
        if (backupId == null) {
            throw new Fail("backup_failed", "备份原文件失败，未写入");
        }
        Io.write(file, newContent);
        AiContextSnapshotWriter.syncAfterWrite(ctx,
                file.getAbsolutePath(), file.getName(), newContent, false);
        o.put("applied", true);
        o.put("backupId", backupId);
        o.put("summary", diffSummary(diff));
        o.put("diff", truncate(diff, MAX_DIFF_CHARS));
        if (!reason.isEmpty()) o.put("reason", reason);
        return o.toString();
    }

    private static final class Lines {
        final List<String> lines = new ArrayList<>();
        String eol = "\n";
        boolean trailingNewline;
    }

    private static Lines splitLines(String content) {
        Lines out = new Lines();
        if (content.contains("\r\n")) out.eol = "\r\n";
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        out.trailingNewline = normalized.endsWith("\n");
        if (!normalized.isEmpty()) {
            String[] parts = normalized.split("\n", -1);
            int count = out.trailingNewline ? parts.length - 1 : parts.length;
            for (int i = 0; i < count; i++) out.lines.add(parts[i]);
        }
        return out;
    }

    private static String joinLines(Lines lines) {
        if (lines.lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.lines.size(); i++) {
            if (i > 0) sb.append(lines.eol);
            sb.append(lines.lines.get(i));
        }
        if (lines.trailingNewline) sb.append(lines.eol);
        return sb.toString();
    }

    private static List<String> contentLines(String content) {
        Lines parsed = splitLines(content == null ? "" : content);
        return parsed.lines;
    }

    private static String editLines(Context ctx,
                                    BuiltinTools.ActionConfirmer confirmer,
                                    JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolve(ctx, rawPath, true), rawPath);
        if (!hasArg(args, "start") || !hasArg(args, "end")
                || !hasArg(args, "new_content", "newContent")) {
            throw new Fail("missing_arg", "缺少 start/end/new_content");
        }
        int start = intArg(args, 0, "start");
        int end = intArg(args, 0, "end");
        String newContentArg = strArg(args, "new_content", "newContent");
        String oldContent = readText(file);
        Lines parsed = splitLines(oldContent);
        int total = parsed.lines.size();
        if (start < 1) {
            throw new Fail("bad_range", "start 必须 >= 1，收到 " + start);
        }
        boolean insert = end < start;
        if (insert) {
            if (end != start - 1) {
                throw new Fail("bad_range",
                        "插入时 end 必须等于 start-1，收到 start=" + start + " end=" + end);
            }
            if (start > total + 1) {
                throw new Fail("bad_range",
                        "插入位置超出文件：共 " + total + " 行，start=" + start);
            }
        } else {
            if (end > total) {
                throw new Fail("bad_range",
                        "end 超出文件：共 " + total + " 行，end=" + end);
            }
        }
        List<String> replacement = contentLines(newContentArg);
        List<String> merged = new ArrayList<>();
        merged.addAll(parsed.lines.subList(0, start - 1));
        merged.addAll(replacement);
        int tailFrom = insert ? start - 1 : end;
        if (tailFrom < total) merged.addAll(parsed.lines.subList(tailFrom, total));
        Lines result = new Lines();
        result.lines.addAll(merged);
        result.eol = parsed.eol;
        result.trailingNewline = parsed.trailingNewline || total == 0;
        String newContent = joinLines(result);
        guardEmptyOverwrite(oldContent, newContent,
                allowEmptyArg(args), file.getName());
        String diff = BuiltinTools.unifiedDiff(oldContent, newContent, file.getName());
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("start", start);
        o.put("end", end);
        o.put("insert", insert);
        o.put("totalLinesBefore", total);
        o.put("totalLinesAfter", merged.size());
        if (diff.isEmpty()) {
            o.put("applied", false);
            o.put("note", "内容无变化，未修改");
            return o.toString();
        }
        String detail = "工具：edit_lines\n修改文件：" + file.getAbsolutePath()
                + "\n行范围：" + (insert
                        ? "在第 " + start + " 行前插入 " + replacement.size() + " 行"
                        : "替换第 " + start + "-" + end + " 行")
                + "\n变更：" + diffSummaryText(diff)
                + "\n修改前会备份，可用 restore_backup 恢复。\n\n"
                + truncate(diff, 3000);
        String denied = gate(ctx, confirmer, "edit_lines", AiStore.CAT_FILE,
                "AI 想按行修改文件", detail);
        if (denied != null) return denied;
        String backupId = backupFile(ctx, file);
        if (backupId == null) {
            throw new Fail("backup_failed", "备份原文件失败，未写入");
        }
        Io.write(file, newContent);
        AiContextSnapshotWriter.syncAfterWrite(ctx,
                file.getAbsolutePath(), file.getName(), newContent, false);
        o.put("applied", true);
        o.put("backupId", backupId);
        o.put("summary", diffSummary(diff));
        o.put("diff", truncate(diff, MAX_DIFF_CHARS));
        return o.toString();
    }

    private static final class Plan {
        File file;
        String oldContent = "";
        String newContent = "";
        boolean existed;
        String backupId;
        File temp;
        String diff; // computed once, reused for detail + result
    }

    private static String applyMultiEdits(Context ctx,
                                          BuiltinTools.ActionConfirmer confirmer,
                                          JSONObject args) throws Exception {
        JSONArray edits = args.optJSONArray("edits");
        if (edits == null || edits.length() == 0) {
            throw new Fail("missing_arg", "edits 不能为空数组");
        }
        if (edits.length() > 50) {
            throw new Fail("too_large", "一次最多 50 项编辑，收到 " + edits.length());
        }
        // Phase 1: validate everything, compute new contents. Same
        // file multiple times applies sequentially to the plan.
        Map<String, Plan> plans = new LinkedHashMap<>();
        for (int i = 0; i < edits.length(); i++) {
            JSONObject item = edits.optJSONObject(i);
            if (item == null) {
                throw new Fail("bad_arg", "edits[" + i + "] 不是对象，未写入任何文件");
            }
            String rawPath = strArg(item, "path", "name");
            File file;
            Plan plan;
            try {
                file = resolve(ctx, rawPath, true);
                String key = file.getAbsolutePath();
                plan = plans.get(key);
                if (plan == null) {
                    plan = new Plan();
                    plan.file = file;
                    plan.existed = file.isFile();
                    if (file.exists() && !file.isFile()) {
                        throw new Fail("is_directory", "是文件夹不是文件：" + rawPath);
                    }
                    plan.oldContent = plan.existed ? readText(file) : "";
                    plan.newContent = plan.oldContent;
                    plans.put(key, plan);
                }
                if (hasArg(item, "new_content", "newContent")) {
                    plan.newContent = strArg(item, "new_content", "newContent");
                } else if (hasArg(item, "old_text", "oldText")
                        && hasArg(item, "new_text", "newText")) {
                    if (!plan.existed && plan.newContent.isEmpty()) {
                        throw new Fail("not_found",
                                "锚点修改要求文件已存在：" + rawPath);
                    }
                    plan.newContent = computePatch(plan.newContent,
                            strArg(item, "old_text", "oldText"),
                            strArg(item, "new_text", "newText"),
                            file.getName());
                } else {
                    throw new Fail("missing_arg",
                            "edits[" + i + "] 需 {old_text,new_text} 或 {new_content}");
                }
                if (plan.newContent.length() > MAX_TEXT_CHARS) {
                    throw new Fail("too_large", rawPath + " 新内容超过上限");
                }
            } catch (Fail f) {
                throw new Fail(f.code,
                        "edits[" + i + "]（" + rawPath + "）校验失败，未写入任何文件："
                                + f.getMessage());
            }
        }
        List<Plan> changed = new ArrayList<>();
        for (Plan plan : plans.values()) {
            if (plan.existed) {
                guardEmptyOverwrite(plan.oldContent, plan.newContent,
                        allowEmptyArg(args), plan.file.getName());
            }
            if (!plan.newContent.equals(plan.oldContent) || !plan.existed) {
                changed.add(plan);
            }
        }
        for (Plan plan : changed) {
            plan.diff = BuiltinTools.unifiedDiff(
                    plan.oldContent, plan.newContent, plan.file.getName());
        }
        JSONObject o = ok();
        if (changed.isEmpty()) {
            o.put("applied", false);
            o.put("note", "全部内容无变化，未修改");
            o.put("files", new JSONArray());
            return o.toString();
        }
        // One permission window with every file's diff summary.
        StringBuilder detail = new StringBuilder();
        detail.append("工具：apply_multi_edits\n共修改 ")
                .append(changed.size()).append(" 个文件：");
        for (Plan plan : changed) {
            String diff = plan.diff;
            detail.append("\n- ").append(plan.file.getAbsolutePath())
                    .append(plan.existed ? "（" : "（新建，")
                    .append(diffSummaryText(diff)).append("）");
        }
        detail.append("\n修改前逐文件备份，可用 restore_backup 恢复。\n");
        for (Plan plan : changed) {
            if (detail.length() > 6000) {
                detail.append("\n…（其余 diff 已省略）");
                break;
            }
            detail.append("\n").append(truncate(plan.diff, 1500)).append("\n");
        }
        String denied = gate(ctx, confirmer, "apply_multi_edits",
                AiStore.CAT_FILE, "AI 想批量修改文件", detail.toString());
        if (denied != null) return denied;
        // Phase 2: back up everything before writing anything.
        for (Plan plan : changed) {
            if (plan.existed) {
                plan.backupId = backupFile(ctx, plan.file);
                if (plan.backupId == null) {
                    throw new Fail("backup_failed",
                            "备份失败，未写入任何文件：" + plan.file.getAbsolutePath());
                }
            }
        }
        // Phase 3: write temp files, then rename all; roll back on
        // any failure so the set is all-or-nothing.
        List<Plan> committed = new ArrayList<>();
        try {
            for (Plan plan : changed) {
                File parent = plan.file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                plan.temp = new File(parent, plan.file.getName()
                        + ".tmp-" + System.nanoTime());
                try (OutputStream out = new FileOutputStream(plan.temp)) {
                    out.write(plan.newContent.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
            for (Plan plan : changed) {
                if (!plan.temp.renameTo(plan.file)) {
                    copyFile(plan.temp, plan.file);
                    plan.temp.delete();
                }
                plan.temp = null;
                committed.add(plan);
            }
        } catch (Exception writeError) {
            for (Plan plan : changed) {
                if (plan.temp != null) plan.temp.delete();
            }
            int rolledBack = 0;
            for (Plan plan : committed) {
                try {
                    if (plan.existed) {
                        Io.write(plan.file, plan.oldContent);
                    } else {
                        plan.file.delete();
                    }
                    rolledBack++;
                } catch (Exception ignored) {
                }
            }
            throw new Fail("write_failed",
                    "批量写入失败，已回滚 " + rolledBack + "/" + committed.size()
                            + " 个已写文件：" + writeError.getMessage());
        }
        for (Plan plan : changed) {
            AiContextSnapshotWriter.syncAfterWrite(ctx,
                    plan.file.getAbsolutePath(), plan.file.getName(),
                    plan.newContent, false);
        }
        JSONArray files = new JSONArray();
        for (Plan plan : changed) {
            String diff = plan.diff;
            JSONObject entry = new JSONObject();
            entry.put("path", plan.file.getAbsolutePath());
            entry.put("name", plan.file.getName());
            entry.put("created", !plan.existed);
            if (plan.backupId != null) entry.put("backupId", plan.backupId);
            entry.put("summary", diffSummary(diff));
            entry.put("diff", truncate(diff, 3000));
            files.put(entry);
        }
        o.put("applied", true);
        o.put("count", changed.size());
        o.put("files", files);
        return o.toString();
    }

    private static String previewEdit(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        String oldContent = readText(file);
        String newContent;
        if (hasArg(args, "new_content", "newContent")) {
            newContent = strArg(args, "new_content", "newContent");
        } else if (hasArg(args, "old_text", "oldText")
                && hasArg(args, "new_text", "newText")) {
            newContent = computePatch(oldContent,
                    strArg(args, "old_text", "oldText"),
                    strArg(args, "new_text", "newText"), file.getName());
        } else {
            throw new Fail("missing_arg",
                    "需提供 {old_text,new_text} 或 {new_content} 之一");
        }
        String diff = BuiltinTools.unifiedDiff(oldContent, newContent, file.getName());
        JSONObject o = ok();
        o.put("applied", false);
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("changed", !diff.isEmpty());
        o.put("summary", diffSummary(diff));
        o.put("oldChars", oldContent.length());
        o.put("newChars", newContent.length());
        o.put("diff", truncate(diff, MAX_DIFF_CHARS));
        o.put("note", "仅预览，未写入");
        return o.toString();
    }

    private static String listBackups(Context ctx, JSONObject args)
            throws Exception {
        int limit = intArg(args, 50, "limit");
        if (limit < 1) limit = 1;
        if (limit > MAX_BACKUPS) limit = MAX_BACKUPS;
        JSONArray index;
        synchronized (BACKUP_LOCK) {
            index = readBackupIndex(ctx);
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        JSONArray out = new JSONArray();
        for (int i = index.length() - 1; i >= 0 && out.length() < limit; i--) {
            JSONObject e = index.optJSONObject(i);
            if (e == null) continue;
            JSONObject entry = new JSONObject(e.toString());
            entry.put("exists",
                    new File(backupDir(ctx), e.optString("file", "")).isFile());
            entry.put("sizeHuman", Io.humanSize(e.optLong("size", 0)));
            entry.put("timeText", fmt.format(new Date(e.optLong("time", 0))));
            out.put(entry);
        }
        JSONObject o = ok();
        o.put("backups", out);
        o.put("total", index.length());
        o.put("dir", backupDir(ctx).getAbsolutePath());
        return o.toString();
    }

    private static JSONObject findBackup(Context ctx, String key) {
        JSONArray index;
        synchronized (BACKUP_LOCK) {
            index = readBackupIndex(ctx);
        }
        String canonKey = key.startsWith("/") ? canonPath(new File(key)) : key;
        JSONObject byName = null;
        for (int i = index.length() - 1; i >= 0; i--) {
            JSONObject e = index.optJSONObject(i);
            if (e == null) continue;
            if (key.equals(e.optString("id", ""))
                    || key.equals(e.optString("file", ""))
                    || key.equals(e.optString("path", ""))
                    || canonKey.equals(e.optString("path", ""))) {
                return e;
            }
            if (byName == null && key.equals(e.optString("name", ""))) {
                byName = e;
            }
        }
        return byName;
    }

    private static String restoreBackup(Context ctx,
                                        BuiltinTools.ActionConfirmer confirmer,
                                        JSONObject args) throws Exception {
        String key = strArg(args, "id");
        if (key.trim().isEmpty()) key = strArg(args, "path", "name");
        key = key.trim();
        if (key.isEmpty()) {
            throw new Fail("missing_arg", "缺少备份 id 或原文件 path");
        }
        JSONObject entry = findBackup(ctx, key);
        if (entry == null) {
            throw new Fail("not_found",
                    "找不到备份：" + key + "，先用 list_backups 查看");
        }
        File backup = new File(backupDir(ctx), entry.optString("file", ""));
        if (!backup.isFile()) {
            throw new Fail("not_found", "备份文件已丢失：" + entry.optString("file", ""));
        }
        String targetPath = entry.optString("path", "");
        File target = resolve(ctx, targetPath, true);
        if (target.isDirectory()) {
            throw new Fail("is_directory", "恢复目标是文件夹：" + targetPath);
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        String detail = "工具：restore_backup\n恢复文件：" + target.getAbsolutePath()
                + "\n备份时间：" + fmt.format(new Date(entry.optLong("time", 0)))
                + "\n备份大小：" + Io.humanSize(entry.optLong("size", 0))
                + "\n恢复前会先备份当前内容。";
        String denied = gate(ctx, confirmer, "restore_backup",
                AiStore.CAT_FILE, "AI 想恢复备份", detail);
        if (denied != null) return denied;
        String preBackupId = target.isFile() ? backupFile(ctx, target) : null;
        // vc379: stream copy, never hold the whole backup.
        long restoredSize = backup.length();
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent,
                target.getName() + ".tmp-" + System.nanoTime());
        try {
            copyFile(backup, tmp);
            if (!tmp.renameTo(target)) {
                copyFile(tmp, target);
                tmp.delete();
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        }
        JSONObject o = ok();
        o.put("restored", true);
        o.put("id", entry.optString("id", ""));
        o.put("path", target.getAbsolutePath());
        o.put("name", target.getName());
        o.put("size", restoredSize);
        if (preBackupId != null) o.put("preRestoreBackupId", preBackupId);
        return o.toString();
    }

    // ---------- file operations ----------

    private static void guardNotRoot(Context ctx, File file, String tool)
            throws Fail {
        String path = file.getAbsolutePath();
        String pd = projectDirPath(ctx);
        if (path.equals("/") || path.equals("/storage/emulated/0")
                || path.equals("/sdcard")
                || path.equals(canonPath(ctx.getFilesDir()))
                || (!pd.isEmpty() && path.equals(canonPath(new File(pd))))) {
            throw new Fail("dangerous_path", tool + " 拒绝操作根目录：" + path);
        }
    }

    private static void moveRecursive(File from, File to) throws IOException {
        if (from.isDirectory()) {
            if (!to.exists() && !to.mkdirs()) {
                throw new IOException("无法创建目标文件夹 " + to.getAbsolutePath());
            }
            File[] kids = from.listFiles();
            if (kids != null) {
                for (File kid : kids) {
                    moveRecursive(kid, new File(to, kid.getName()));
                }
            }
            if (!from.delete()) {
                throw new IOException("已复制但无法删除源文件夹 " + from.getAbsolutePath());
            }
        } else {
            copyFile(from, to);
            if (!from.delete()) {
                throw new IOException("已复制但无法删除源文件 " + from.getAbsolutePath());
            }
        }
    }

    private static String doMove(Context ctx,
                                 BuiltinTools.ActionConfirmer confirmer,
                                 String tool, String title,
                                 File source, File dest) throws Exception {
        if (!source.exists()) {
            throw new Fail("not_found", "源不存在：" + source.getAbsolutePath());
        }
        guardNotRoot(ctx, source, tool);
        if (dest.exists()) {
            throw new Fail("target_exists", "目标已存在，未操作：" + dest.getAbsolutePath());
        }
        if (source.isDirectory()
                && isUnder(dest.getAbsolutePath(), source.getAbsolutePath())) {
            throw new Fail("bad_path", "不能把文件夹移入它自己内部");
        }
        String detail = "工具：" + tool
                + "\n源：" + source.getAbsolutePath()
                + "\n目标：" + dest.getAbsolutePath()
                + (source.isFile() ? "\n移动前会备份源文件。" : "");
        String denied = gate(ctx, confirmer, tool, AiStore.CAT_FILE, title, detail);
        if (denied != null) return denied;
        String backupId = source.isFile() ? backupFile(ctx, source) : null;
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        if (!source.renameTo(dest)) {
            moveRecursive(source, dest);
        }
        JSONObject o = ok();
        o.put("from", source.getAbsolutePath());
        o.put("to", dest.getAbsolutePath());
        o.put("name", dest.getName());
        o.put("isDirectory", dest.isDirectory());
        if (backupId != null) o.put("backupId", backupId);
        return o.toString();
    }

    private static String renameFile(Context ctx,
                                     BuiltinTools.ActionConfirmer confirmer,
                                     JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File source = resolve(ctx, rawPath, true);
        File dest;
        if (hasArg(args, "new_path", "newPath")) {
            dest = resolve(ctx, strArg(args, "new_path", "newPath"), true);
        } else if (hasArg(args, "new_name", "newName")) {
            String newName = strArg(args, "new_name", "newName").trim();
            if (newName.isEmpty() || newName.contains("/") || newName.contains("\\")
                    || newName.equals(".") || newName.equals("..")) {
                throw new Fail("bad_name",
                        "new_name 只能是单个名字（不含路径分隔符）：" + newName);
            }
            File parent = source.getParentFile();
            dest = new File(parent == null ? new File(".") : parent, newName);
            dest = resolve(ctx, dest.getAbsolutePath(), true);
        } else {
            throw new Fail("missing_arg", "缺少 new_name 或 new_path");
        }
        return doMove(ctx, confirmer, "rename_file", "AI 想重命名", source, dest);
    }

    private static String moveFile(Context ctx,
                                   BuiltinTools.ActionConfirmer confirmer,
                                   JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File source = resolve(ctx, rawPath, true);
        String rawDest = strArg(args, "dest", "destination", "new_path");
        if (rawDest.trim().isEmpty()) throw new Fail("missing_arg", "缺少 dest");
        File dest = resolve(ctx, rawDest, true);
        if (dest.isDirectory()) {
            dest = resolve(ctx,
                    new File(dest, source.getName()).getAbsolutePath(), true);
        }
        return doMove(ctx, confirmer, "move_file", "AI 想移动文件", source, dest);
    }

    private static String mkdir(Context ctx,
                                BuiltinTools.ActionConfirmer confirmer,
                                JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File dir = resolve(ctx, rawPath, true);
        JSONObject o = ok();
        o.put("path", dir.getAbsolutePath());
        if (dir.isDirectory()) {
            o.put("created", false);
            o.put("note", "文件夹已存在");
            return o.toString();
        }
        if (dir.exists()) {
            throw new Fail("target_exists", "已存在同名文件：" + dir.getAbsolutePath());
        }
        String denied = gate(ctx, confirmer, "mkdir", AiStore.CAT_FILE,
                "AI 想新建文件夹",
                "工具：mkdir\n创建文件夹：" + dir.getAbsolutePath());
        if (denied != null) return denied;
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new Fail("mkdir_failed", "创建文件夹失败：" + dir.getAbsolutePath());
        }
        o.put("created", true);
        return o.toString();
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.US);
    }

    private static String mimeOf(String name, byte[] head) {
        if (head != null && head.length >= 4) {
            if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N'
                    && head[3] == 'G') return "image/png";
            if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8) {
                return "image/jpeg";
            }
            if (head[0] == 'G' && head[1] == 'I' && head[2] == 'F') {
                return "image/gif";
            }
            if (head.length >= 12 && head[0] == 'R' && head[1] == 'I'
                    && head[2] == 'F' && head[3] == 'F' && head[8] == 'W'
                    && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
                return "image/webp";
            }
            if (head[0] == 'B' && head[1] == 'M') return "image/bmp";
            if (head[0] == '%' && head[1] == 'P' && head[2] == 'D'
                    && head[3] == 'F') return "application/pdf";
            if (head[0] == 'P' && head[1] == 'K') return "application/zip";
        }
        switch (extensionOf(name)) {
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "bmp": return "image/bmp";
            case "svg": return "image/svg+xml";
            case "py": return "text/x-python";
            case "txt": case "md": case "log": return "text/plain";
            case "json": return "application/json";
            case "html": case "htm": return "text/html";
            case "css": return "text/css";
            case "js": return "text/javascript";
            case "xml": return "text/xml";
            case "pdf": return "application/pdf";
            case "zip": return "application/zip";
            case "mp3": return "audio/mpeg";
            case "wav": return "audio/wav";
            case "mp4": return "video/mp4";
            default: return "application/octet-stream";
        }
    }

    private static boolean isImageMime(String mime) {
        return mime != null && mime.startsWith("image/")
                && !mime.equals("image/svg+xml");
    }

    private static boolean looksBinary(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int n = in.read(buf);
            for (int i = 0; i < n; i++) {
                if (buf[i] == 0) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static String fileInfo(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = resolveReadFlexible(ctx, rawPath);
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("exists", file.exists());
        if (!file.exists()) {
            o.put("note", "文件不存在");
            return o.toString();
        }
        boolean dir = file.isDirectory();
        o.put("isDirectory", dir);
        o.put("type", dir ? "directory" : "file");
        o.put("readable", file.canRead());
        o.put("writable", file.canWrite());
        o.put("modified", file.lastModified());
        o.put("modifiedText", new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(file.lastModified())));
        if (dir) {
            File[] kids = file.listFiles();
            o.put("children", kids == null ? 0 : kids.length);
        } else {
            o.put("size", file.length());
            o.put("sizeHuman", Io.humanSize(file.length()));
            o.put("extension", extensionOf(file.getName()));
            byte[] head = new byte[16];
            int headLen = 0;
            try (InputStream in = new FileInputStream(file)) {
                headLen = in.read(head);
            } catch (Exception ignored) {
            }
            byte[] headTrim = new byte[Math.max(0, headLen)];
            System.arraycopy(head, 0, headTrim, 0, headTrim.length);
            o.put("mime", mimeOf(file.getName(), headTrim));
            boolean binary = looksBinary(file);
            o.put("binary", binary);
            if (!binary && file.length() <= 5L * 1024 * 1024) {
                int lines = 0;
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(file),
                                StandardCharsets.UTF_8))) {
                    while (reader.readLine() != null) lines++;
                }
                o.put("lineCount", lines);
            }
        }
        return o.toString();
    }

    private static String readBinary(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        long offset = args.has("offset") ? args.optLong("offset", 0) : 0;
        if (offset < 0) throw new Fail("bad_offset", "offset 必须 >= 0");
        long total = file.length();
        if (offset > total) {
            throw new Fail("bad_offset",
                    "offset 超出文件大小 " + total + "：" + offset);
        }
        byte[] head = new byte[16];
        int headLen = 0;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            headLen = raf.read(head);
        }
        byte[] headTrim = new byte[Math.max(0, headLen)];
        System.arraycopy(head, 0, headTrim, 0, headTrim.length);
        String mime = mimeOf(file.getName(), headTrim);
        boolean image = isImageMime(mime);
        long length;
        if (hasArg(args, "length")) {
            length = args.optLong("length", 0);
            if (length <= 0) throw new Fail("bad_arg", "length 必须 > 0");
        } else {
            length = image ? Math.min(total, MAX_IMAGE_BYTES) : 65536;
        }
        long cap = image ? MAX_IMAGE_BYTES : MAX_BINARY_BYTES;
        if (length > cap) length = cap;
        long available = total - offset;
        int toRead = (int) Math.min(length, available);
        byte[] bytes = new byte[toRead];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            raf.readFully(bytes);
        }
        String base64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("mime", mime);
        o.put("offset", offset);
        o.put("length", toRead);
        o.put("totalSize", total);
        o.put("truncated", offset + toRead < total);
        if (!(image && offset == 0 && toRead >= total)) o.put("base64", base64);
        if (image && offset == 0 && toRead >= total) {
            JSONObject img = new JSONObject();
            img.put("name", file.getName());
            img.put("mime", mime);
            img.put("base64", base64);
            img.put("truncated", toRead < total);
            o.put("image", img);
        }
        return o.toString();
    }

    /** Line-range text read shared by read_external_file/read_file_range. */
    private static String readRange(File file, int offset, int limit)
            throws Exception {
        if (offset < 1) throw new Fail("bad_range", "offset 必须 >= 1（1-based 行号）");
        if (limit < 1) throw new Fail("bad_range", "limit 必须 >= 1");
        if (limit > 2000) limit = 2000;
        if (file.length() > 20L * 1024 * 1024) {
            throw new Fail("too_large",
                    "文件过大（" + Io.humanSize(file.length()) + "），请用 read_binary 分段读");
        }
        if (looksBinary(file)) {
            throw new Fail("binary_file",
                    "是二进制文件，请用 read_binary：" + file.getAbsolutePath());
        }
        List<String> all = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) all.add(line);
        }
        int total = all.size();
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("totalLines", total);
        o.put("offset", offset);
        if (offset > total) {
            o.put("content", "");
            o.put("returnedLines", 0);
            o.put("truncated", false);
            o.put("note", "offset 超出总行数 " + total);
            return o.toString();
        }
        int from = offset - 1;
        int to = Math.min(total, from + limit);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append('\n');
            sb.append(all.get(i));
        }
        o.put("content", sb.toString());
        o.put("startLine", offset);
        o.put("endLine", to);
        o.put("returnedLines", to - from);
        o.put("truncated", to < total);
        return o.toString();
    }

    private static String readExternalFile(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file;
        if (rawPath.trim().startsWith("/")) {
            file = resolveExternal(ctx, rawPath);
        } else {
            file = resolve(ctx, rawPath, false);
        }
        requireFile(file, rawPath);
        int offset = intArg(args, 1, "offset");
        int limit = intArg(args, 500, "limit");
        return readRange(file, offset, limit);
    }

    private static String readFileRange(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        int offset = intArg(args, 1, "offset");
        int limit = intArg(args, 200, "limit");
        return readRange(file, offset, limit);
    }

    // ---------- zip / unzip ----------

    private static boolean skipDirName(String name) {
        return name.equals(".git") || name.equals("__pycache__")
                || name.equals("node_modules") || name.equals(".idea");
    }

    /** Entry kind from one lstat (307 hot-path10): the
     *  collectors below ran isDirectory() + isSymlink()
     *  (lstat) + isFile() -- three stat syscalls per entry
     *  over up to 5000 searched / zipped files. 1 = real
     *  directory (recurse), 2 = file (collect, including a
     *  symlink to a file, exactly as isFile() decided),
     *  0 = anything else (symlink to a directory, broken
     *  link, fifo/socket, vanished entry). Only a symlink
     *  still pays the follow-up isFile() stat. */
    private static int entryKindH10(File kid) {
        try {
            int modeH10 = android.system.Os
                    .lstat(kid.getAbsolutePath()).st_mode;
            if (android.system.OsConstants.S_ISDIR(modeH10)) {
                return 1;
            }
            if (android.system.OsConstants.S_ISREG(modeH10)) {
                return 2;
            }
            if (android.system.OsConstants.S_ISLNK(modeH10)) {
                return kid.isFile() ? 2 : 0;
            }
            return 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static void collectFiles(File dir, List<File> out, File exclude)
            throws Fail {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        // Exclude path once per directory, not per file.
        String excludePathH10 = exclude == null ? null
                : exclude.getAbsolutePath();
        for (File kid : kids) {
            int kindH10 = entryKindH10(kid);
            if (kindH10 == 1) {
                if (!skipDirName(kid.getName())) collectFiles(kid, out, exclude);
            } else if (kindH10 == 2) {
                if (excludePathH10 != null
                        && kid.getAbsolutePath().equals(excludePathH10)) {
                    continue;
                }
                out.add(kid);
                if (out.size() > MAX_ZIP_ENTRIES) {
                    throw new Fail("too_large",
                            "文件数超过 " + MAX_ZIP_ENTRIES + "，拒绝打包");
                }
            }
        }
    }

    private static String zipProject(Context ctx,
                                     BuiltinTools.ActionConfirmer confirmer,
                                     JSONObject args) throws Exception {
        File project = requireProject(ctx);
        String projectName = Io.sanitizeName(project.getName(), "project");
        File dest;
        if (hasArg(args, "dest") && !strArg(args, "dest").trim().isEmpty()) {
            dest = resolve(ctx, strArg(args, "dest"), true);
            if (dest.isDirectory()) {
                dest = resolve(ctx,
                        new File(dest, projectName + ".zip").getAbsolutePath(), true);
            } else if (!dest.getName().toLowerCase(Locale.US).endsWith(".zip")) {
                dest = resolve(ctx, dest.getAbsolutePath() + ".zip", true);
            }
        } else {
            dest = new File(project, projectName + ".zip");
        }
        List<File> files = new ArrayList<>();
        collectFiles(project, files, dest);
        long totalBytes = 0;
        for (File f : files) totalBytes += f.length();
        if (totalBytes > MAX_ZIP_TOTAL) {
            throw new Fail("too_large",
                    "项目总大小 " + Io.humanSize(totalBytes) + " 超过打包上限");
        }
        String detail = "工具：zip_project\n打包项目：" + project.getAbsolutePath()
                + "\n输出：" + dest.getAbsolutePath()
                + "\n文件数：" + files.size()
                + "，总大小：" + Io.humanSize(totalBytes)
                + (dest.exists()
                        ? (dest.length() <= 20L * 1024 * 1024
                                ? "\n目标已存在，将覆盖（先备份）。"
                                : "\n目标已存在且较大，将直接覆盖（不备份）。")
                        : "");
        String denied = gate(ctx, confirmer, "zip_project", AiStore.CAT_FILE,
                "AI 想打包项目", detail);
        if (denied != null) return denied;
        String backupId = null;
        if (dest.isFile() && dest.length() <= 20L * 1024 * 1024) {
            backupId = backupFile(ctx, dest);
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File temp = new File(parent, dest.getName() + ".tmp-" + System.nanoTime());
        String rootPath = project.getAbsolutePath();
        try (ZipOutputStream zip = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(temp)))) {
            byte[] buf = new byte[16384];
            for (File f : files) {
                String rel = f.getAbsolutePath().substring(rootPath.length() + 1)
                        .replace(File.separatorChar, '/');
                zip.putNextEntry(new ZipEntry(rel));
                try (InputStream in = new BufferedInputStream(
                        new FileInputStream(f))) {
                    int n;
                    while ((n = in.read(buf)) != -1) zip.write(buf, 0, n);
                }
                zip.closeEntry();
            }
        } catch (Exception e) {
            temp.delete();
            throw e;
        }
        if (!temp.renameTo(dest)) {
            try {
                copyFile(temp, dest);
            } finally {
                temp.delete();
            }
        }
        JSONObject o = ok();
        o.put("path", dest.getAbsolutePath());
        o.put("name", dest.getName());
        o.put("size", dest.length());
        o.put("sizeHuman", Io.humanSize(dest.length()));
        o.put("fileCount", files.size());
        o.put("project", project.getAbsolutePath());
        if (backupId != null) o.put("backupId", backupId);
        return o.toString();
    }

    private static String unzipFile(Context ctx,
                                    BuiltinTools.ActionConfirmer confirmer,
                                    JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File zip = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        File dest;
        if (hasArg(args, "dest") && !strArg(args, "dest").trim().isEmpty()) {
            dest = resolve(ctx, strArg(args, "dest"), true);
        } else {
            File project = requireProject(ctx);
            String base = zip.getName();
            if (base.toLowerCase(Locale.US).endsWith(".zip")) {
                base = base.substring(0, base.length() - 4);
            }
            dest = new File(project, Io.sanitizeName(base, "unzipped"));
        }
        if (dest.exists() && !dest.isDirectory()) {
            throw new Fail("target_exists", "解压目标是已有文件：" + dest.getAbsolutePath());
        }
        String destPath = canonPath(dest);
        // Pass 1: validate every entry (zip slip / size caps) and
        // count overwrites before asking permission.
        List<ZipEntry> entries = new ArrayList<>();
        long totalBytes = 0;
        int overwriteCount = 0;
        try (ZipFile zipFile = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = zipFile.entries();
            while (en.hasMoreElements()) {
                ZipEntry entry = en.nextElement();
                entries.add(entry);
                if (entries.size() > MAX_ZIP_ENTRIES) {
                    throw new Fail("too_large",
                            "zip 条目超过 " + MAX_ZIP_ENTRIES + "，拒绝解压");
                }
                String entryName = entry.getName().replace('\\', '/');
                if (entryName.startsWith("/")
                        || entryName.matches("^[A-Za-z]:.*")) {
                    throw new Fail("dangerous_path",
                            "zip 含非法条目路径：" + entry.getName());
                }
                File target = new File(dest, entryName);
                if (!isUnder(canonPath(target), destPath)) {
                    throw new Fail("dangerous_path",
                            "zip 条目试图写到目标目录外（zip slip）：" + entry.getName());
                }
                if (!entry.isDirectory()) {
                    long size = entry.getSize();
                    if (size > MAX_ZIP_ENTRY) {
                        throw new Fail("too_large",
                                "zip 条目过大：" + entry.getName());
                    }
                    if (size > 0) totalBytes += size;
                    if (totalBytes > MAX_ZIP_TOTAL) {
                        throw new Fail("too_large", "zip 解压总大小超过上限");
                    }
                    if (target.isFile()) overwriteCount++;
                }
            }
        } catch (Fail f) {
            throw f;
        } catch (Exception e) {
            throw new Fail("bad_zip", "无法读取 zip：" + e.getMessage());
        }
        String detail = "工具：unzip_file\n解压：" + zip.getAbsolutePath()
                + "\n到：" + dest.getAbsolutePath()
                + "\n条目数：" + entries.size()
                + "，解压大小约 " + Io.humanSize(totalBytes)
                + (overwriteCount > 0
                        ? "\n将覆盖 " + overwriteCount + " 个已有文件（先逐个备份）。"
                        : "");
        String denied = gate(ctx, confirmer, "unzip_file", AiStore.CAT_FILE,
                "AI 想解压文件", detail);
        if (denied != null) return denied;
        if (!dest.exists()) dest.mkdirs();
        // Pass 2: extract; back up overwritten files, roll back on
        // failure (delete created, restore overwritten from backup).
        List<File> created = new ArrayList<>();
        Map<File, String> overwritten = new LinkedHashMap<>();
        int fileCount = 0;
        long written = 0;
        try (ZipFile zipFile = new ZipFile(zip)) {
            for (ZipEntry entry : entries) {
                String entryName = entry.getName().replace('\\', '/');
                File target = new File(dest, entryName);
                if (entry.isDirectory()) {
                    target.mkdirs();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                boolean existed = target.isFile();
                String backupId = existed ? backupFile(ctx, target) : null;
                if (existed && backupId == null) {
                    throw new IOException("备份失败：" + target.getAbsolutePath());
                }
                File temp = new File(parent, target.getName()
                        + ".tmp-" + System.nanoTime());
                long entryWritten = 0;
                try (InputStream in = new BufferedInputStream(
                        zipFile.getInputStream(entry));
                     OutputStream out = new BufferedOutputStream(
                             new FileOutputStream(temp))) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        entryWritten += n;
                        if (entryWritten > MAX_ZIP_ENTRY
                                || written + entryWritten > MAX_ZIP_TOTAL) {
                            throw new IOException(
                                    "解压大小超过上限（疑似 zip 炸弹）：" + entry.getName());
                        }
                    }
                } catch (Exception e) {
                    temp.delete();
                    throw e;
                }
                if (!temp.renameTo(target)) {
                    try {
                        copyFile(temp, target);
                    } finally {
                        temp.delete();
                    }
                }
                written += entryWritten;
                fileCount++;
                if (existed) overwritten.put(target, backupId);
                else created.add(target);
            }
        } catch (Exception extractError) {
            for (File f : created) f.delete();
            for (Map.Entry<File, String> e : overwritten.entrySet()) {
                JSONObject backupEntry = findBackup(ctx, e.getValue());
                if (backupEntry != null) {
                    File backup = new File(backupDir(ctx),
                            backupEntry.optString("file", ""));
                    try {
                        if (backup.isFile()) copyFile(backup, e.getKey());
                    } catch (Exception ignored) {
                    }
                }
            }
            throw new Fail("unzip_failed",
                    "解压失败，已回滚新建/覆盖文件：" + extractError.getMessage());
        }
        JSONObject o = ok();
        o.put("dest", dest.getAbsolutePath());
        o.put("fileCount", fileCount);
        o.put("totalBytes", written);
        o.put("overwritten", overwritten.size());
        return o.toString();
    }

    // ---------- search & outline ----------

    private static void collectForSearch(File dir, List<File> out, int cap) {
        if (out.size() >= cap) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File kid : kids) {
            if (out.size() >= cap) return;
            int kindH10 = entryKindH10(kid);
            if (kindH10 == 1) {
                if (!skipDirName(kid.getName())) collectForSearch(kid, out, cap);
            } else if (kindH10 == 2) {
                out.add(kid);
            }
        }
    }

    private static boolean isBinaryExt(String name) {
        switch (extensionOf(name)) {
            case "png": case "jpg": case "jpeg": case "gif": case "webp":
            case "bmp": case "ico": case "zip": case "jar": case "apk":
            case "pyc": case "so": case "dex": case "class": case "pdf":
            case "mp3": case "wav": case "mp4": case "mov": case "db":
            case "sqlite": case "bin": case "dat": case "woff": case "woff2":
            case "ttf": case "otf":
                return true;
            default:
                return false;
        }
    }

    private static java.util.regex.Pattern globPattern(String glob) {
        StringBuilder sb = new StringBuilder();
        sb.append("^");
        int i = 0;
        while (i < glob.length()) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    sb.append(".*");
                    i += 2;
                    if (i < glob.length() && glob.charAt(i) == '/') i++;
                } else {
                    sb.append("[^/]*");
                    i++;
                }
            } else if (c == '?') {
                sb.append("[^/]");
                i++;
            } else {
                if ("\\.+()|[]{}^$".indexOf(c) >= 0) sb.append('\\');
                sb.append(c);
                i++;
            }
        }
        sb.append("$");
        return java.util.regex.Pattern.compile(sb.toString());
    }

    private static boolean isAsciiH8(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }

    /** ASCII-only case-insensitive contains; a non-ASCII
     *  char in the line simply never matches an ASCII
     *  needle char at that position. */
    private static boolean containsIgnoreCaseAsciiH8(
            String line, String needle) {
        int max = line.length() - needle.length();
        for (int i = 0; i <= max; i++) {
            boolean eq = true;
            for (int j = 0; j < needle.length(); j++) {
                char c = line.charAt(i + j);
                if (c > 127) { eq = false; break; }
                if (c >= 'A' && c <= 'Z') c += 32;
                if (c != needle.charAt(j)) { eq = false; break; }
            }
            if (eq) return true;
        }
        return false;
    }

    private static String searchProject(Context ctx, JSONObject args)
            throws Exception {
        File project = requireProject(ctx);
        String pattern = strArg(args, "pattern", "query");
        if (pattern.isEmpty()) throw new Fail("missing_arg", "缺少 pattern");
        boolean regex = args.optBoolean("regex", false);
        boolean ignoreCase = args.optBoolean("ignoreCase", false);
        String glob = strArg(args, "glob").trim();
        int maxResults = intArg(args, 100, "maxResults");
        if (maxResults < 1) maxResults = 1;
        if (maxResults > 500) maxResults = 500;
        java.util.regex.Pattern compiled = null;
        if (regex) {
            // vc364: same backtracking guard as the regex tool;
            // a single long minified line is enough to hang
            // the search thread on (a+)+ / .*.* shapes.
            if (RegexGuard.risky(pattern)) {
                throw new Fail("risky_regex",
                        "正则有灾难性回溯风险（量词套量词/分支或"
                                + "相邻重叠量词），已拒绝执行，请简化");
            }
            try {
                compiled = java.util.regex.Pattern.compile(pattern,
                        ignoreCase
                                ? java.util.regex.Pattern.CASE_INSENSITIVE : 0);
            } catch (Exception e) {
                throw new Fail("bad_regex", "正则不合法：" + e.getMessage());
            }
        }
        java.util.regex.Pattern globCompiled = glob.isEmpty()
                ? null : globPattern(glob.replace('\\', '/'));
        String needle = ignoreCase ? pattern.toLowerCase(Locale.US) : pattern;
        // Matcher reuse + ASCII ignore-case (306 hot-path8):
        // a fresh Matcher was allocated for the glob test
        // (twice) and for every scanned line, and ignore-case
        // search lowercased every line of every file. The
        // needle is already lowercased; an ASCII hit found
        // by containsIgnoreCaseAsciiH8 is exactly a hit of
        // toLowerCase(US).contains(needle), with no copy,
        // and an all-ASCII line with no such hit is settled.
        // A non-ASCII line or needle keeps the old lowercase
        // path (Unicode folding can create ASCII hits an
        // ASCII scan would miss, and vice versa).
        java.util.regex.Matcher regexMatcherH8 = compiled == null
                ? null : compiled.matcher("");
        java.util.regex.Matcher globMatcherH8 = globCompiled == null
                ? null : globCompiled.matcher("");
        boolean needleAsciiH8 = true;
        for (int i = 0; i < needle.length(); i++) {
            if (needle.charAt(i) > 127) {
                needleAsciiH8 = false;
                break;
            }
        }
        List<File> files = new ArrayList<>();
        collectForSearch(project, files, 5000);
        String rootPath = project.getAbsolutePath();
        JSONArray matches = new JSONArray();
        int scanned = 0;
        boolean truncated = false;
        for (File file : files) {
            if (matches.length() >= maxResults) {
                truncated = true;
                break;
            }
            // Name once, binary-extension test before the
            // rel-path substring/replace (307 hot-path10):
            // getName() rescanned the path three times per
            // file and binary files paid for a rel string
            // that was then thrown away. The length stat
            // stays after the glob test, as before, so
            // glob-excluded files still avoid it; the skip
            // set is unchanged.
            String nameH10 = file.getName();
            if (isBinaryExt(nameH10)) continue;
            String absPathH10 = file.getAbsolutePath();
            String rel = absPathH10.substring(rootPath.length() + 1)
                    .replace(File.separatorChar, '/');
            if (globMatcherH8 != null
                    && !globMatcherH8.reset(rel).matches()
                    && !globMatcherH8.reset(nameH10).matches()) {
                continue;
            }
            if (file.length() > 1024 * 1024) {
                continue;
            }
            if (looksBinary(file)) continue;
            scanned++;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                int lineNo = 0;
                while ((line = reader.readLine()) != null) {
                    lineNo++;
                    boolean hit;
                    if (regex) {
                        hit = regexMatcherH8.reset(line).find();
                    } else if (!ignoreCase) {
                        hit = line.contains(needle);
                    } else if (needleAsciiH8
                            && containsIgnoreCaseAsciiH8(line, needle)) {
                        hit = true;
                    } else {
                        // No ASCII hit: a non-ASCII line can
                        // still fold into the needle, so only
                        // an all-ASCII line is settled here.
                        hit = needleAsciiH8 && isAsciiH8(line)
                                ? false
                                : line.toLowerCase(Locale.US)
                                        .contains(needle);
                    }
                    if (!hit) continue;
                    JSONObject m = new JSONObject();
                    m.put("file", rel);
                    m.put("path", absPathH10);
                    m.put("line", lineNo);
                    String text = line.trim();
                    m.put("text", text.length() > 300
                            ? text.substring(0, 300) + "…" : text);
                    matches.put(m);
                    if (matches.length() >= maxResults) {
                        truncated = true;
                        break;
                    }
                }
            } catch (Exception ignored) {
                // Unreadable file: skip, keep searching the rest.
            }
        }
        JSONObject o = ok();
        o.put("pattern", pattern);
        o.put("regex", regex);
        if (!glob.isEmpty()) o.put("glob", glob);
        o.put("matches", matches);
        o.put("total", matches.length());
        o.put("filesScanned", scanned);
        o.put("truncated", truncated);
        if (matches.length() == 0) o.put("note", "没有匹配");
        return o.toString();
    }

    /** line.trim().isEmpty() without the copy. */
    private static boolean isBlankLineH8(String line) {
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) > ' ') return false;
        }
        return true;
    }

    private static int indentOf(String line) {
        int indent = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') indent++;
            else if (c == '\t') indent += 4;
            else break;
        }
        return indent;
    }

    /** Index of the header ':' at bracket depth 0, or -1. */
    private static int headerColon(CharSequence sig) {
        int depth = 0;
        for (int k = 0; k < sig.length(); k++) {
            char c = sig.charAt(k);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ':' && depth == 0) return k;
        }
        return -1;
    }

    // Outline patterns compiled once (303 hot-path6):
    // parseOutline recompiled four regexes per file, and
    // the whitespace collapses recompiled per symbol.
    private static final java.util.regex.Pattern OUTLINE_DEF =
            java.util.regex.Pattern.compile(
                    "^(\\s*)(async\\s+def|def|class)\\s+"
                            + "([\\p{L}_][\\p{L}\\p{Nd}_]*)\\s*(\\(|:)");
    private static final java.util.regex.Pattern OUTLINE_IMPORT =
            java.util.regex.Pattern.compile(
                    "^\\s*(from\\s+\\S+\\s+import\\s+.+"
                            + "|import\\s+.+)$");
    private static final java.util.regex.Pattern OUTLINE_ASSIGN =
            java.util.regex.Pattern.compile(
                    "^([\\p{L}_][\\p{L}\\p{Nd}_]*"
                            + "(?:\\s*,\\s*[\\p{L}_]"
                            + "[\\p{L}\\p{Nd}_]*)*)"
                            + "\\s*(?::[^=]+)?=(?!=)");
    private static final java.util.regex.Pattern OUTLINE_TODO =
            java.util.regex.Pattern.compile(
                    "(TODO|FIXME|XXX|HACK)\\b[:：]?\\s*(.*)");
    private static final java.util.regex.Pattern WS_RUN_H6 =
            java.util.regex.Pattern.compile("\\s+");

    /** Parses one Python file into {totalLines, imports, symbols}. */
    private static JSONObject parseOutline(File file) throws Exception {
        String content = readText(file);
        Lines parsed = splitLines(content);
        List<String> lines = parsed.lines;
        java.util.regex.Pattern defPattern = OUTLINE_DEF;
        java.util.regex.Pattern importPattern = OUTLINE_IMPORT;
        JSONArray imports = new JSONArray();
        JSONArray symbols = new JSONArray();
        List<JSONObject> stack = new ArrayList<>();
        List<Integer> stackIndents = new ArrayList<>();
        // Matcher reuse + deferred trim (306 hot-path8):
        // every line allocated two Matchers and a trim()
        // copy, although most lines are neither import nor
        // def/class and never read the trimmed form. Trim
        // bounds (chars <= ' ') answer blank/comment in
        // place; the copy is made only on a match.
        java.util.regex.Matcher im = importPattern.matcher("");
        java.util.regex.Matcher m = defPattern.matcher("");
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int taH8 = 0, tbH8 = line.length();
            while (taH8 < tbH8 && line.charAt(taH8) <= ' ') taH8++;
            while (tbH8 > taH8 && line.charAt(tbH8 - 1) <= ' ') {
                tbH8--;
            }
            if (taH8 >= tbH8 || line.charAt(taH8) == '#') continue;
            if (im.reset(line).matches()) {
                JSONObject imp = new JSONObject();
                imp.put("line", i + 1);
                imp.put("text", line.substring(taH8, tbH8));
                imp.put("indent", indentOf(line));
                imports.put(imp);
                continue;
            }
            if (!m.reset(line).find()) continue;
            String stripped = line.substring(taH8, tbH8);
            int indent = indentOf(line);
            String keyword = WS_RUN_H6.matcher(m.group(2))
                    .replaceAll(" ");
            String name = m.group(3);
            // Signature may span lines until parens balance and the
            // header colon (a ':' at depth 0) is reached, cap 6 lines.
            // A one-line body (def f(): return 1) ends at that colon.
            StringBuilder sig = new StringBuilder(stripped);
            int j = i;
            while (headerColon(sig) < 0
                    && j + 1 < lines.size() && j - i < 6) {
                j++;
                sig.append(' ').append(lines.get(j).trim());
            }
            String signature = WS_RUN_H6
                    .matcher(sig.toString())
                    .replaceAll(" ").trim();
            int colon = headerColon(signature);
            if (colon >= 0) signature = signature.substring(0, colon).trim();
            // Decorators: contiguous @ lines right above, same indent.
            JSONArray decorators = new JSONArray();
            List<String> decos = new ArrayList<>();
            for (int k = i - 1; k >= 0; k--) {
                String above = lines.get(k);
                String aboveStripped = above.trim();
                if (aboveStripped.startsWith("@") && indentOf(above) == indent) {
                    decos.add(0, aboveStripped);
                } else {
                    break;
                }
            }
            for (String d : decos) decorators.put(d);
            while (!stack.isEmpty()
                    && stackIndents.get(stackIndents.size() - 1) >= indent) {
                stack.remove(stack.size() - 1);
                stackIndents.remove(stackIndents.size() - 1);
            }
            JSONObject parent = stack.isEmpty()
                    ? null : stack.get(stack.size() - 1);
            String kind;
            if (keyword.equals("class")) kind = "class";
            else if (parent != null && "class".equals(parent.optString("kind", ""))) {
                kind = keyword.startsWith("async") ? "async_method" : "method";
            } else {
                kind = keyword.startsWith("async") ? "async_function" : "function";
            }
            JSONObject symbol = new JSONObject();
            symbol.put("name", name);
            symbol.put("kind", kind);
            symbol.put("signature", signature);
            symbol.put("line", i + 1);
            symbol.put("indent", indent);
            symbol.put("level", stack.size());
            if (parent != null) {
                String parentPath = parent.optString("path", parent.optString("name", ""));
                symbol.put("parent", parent.optString("name", ""));
                symbol.put("path", parentPath + "." + name);
            } else {
                symbol.put("path", name);
            }
            if (decorators.length() > 0) symbol.put("decorators", decorators);
            symbols.put(symbol);
            stack.add(symbol);
            stackIndents.add(indent);
            i = j;
        }
        // endLine: line before the next symbol at same/shallower
        // indent (minus its decorators), else end of file.
        // Linear next-shallower scan (306 hot-path8): the
        // nested loop was O(symbols^2) with a JSONObject
        // lookup per pair -- a file with thousands of defs
        // (projectOutline runs this per file) paid millions
        // of optInt calls. One reverse pass with a monotonic
        // stack finds the same next index: pop deeper
        // symbols, the remaining top is the first symbol to
        // the right at same/shallower indent.
        int symCountH8 = symbols.length();
        int[] symIndentH8 = new int[symCountH8];
        int[] symLineH8 = new int[symCountH8];
        int[] symNextLineH8 = new int[symCountH8];
        int[] symDecoH8 = new int[symCountH8];
        for (int i = 0; i < symCountH8; i++) {
            JSONObject symbol = symbols.optJSONObject(i);
            symIndentH8[i] = symbol.optInt("indent", 0);
            symLineH8[i] = symbol.optInt("line", 1);
            // The old nested loop read the NEXT symbol's
            // line with a lines.size()+1 default; keep it.
            symNextLineH8[i] = symbol.optInt("line",
                    lines.size() + 1);
            JSONArray decos = symbol.optJSONArray("decorators");
            symDecoH8[i] = decos == null ? 0 : decos.length();
        }
        int[] nextSymH8 = new int[symCountH8];
        int[] stackH8 = new int[symCountH8];
        int stackTopH8 = 0;
        for (int i = symCountH8 - 1; i >= 0; i--) {
            while (stackTopH8 > 0
                    && symIndentH8[stackH8[stackTopH8 - 1]]
                            > symIndentH8[i]) {
                stackTopH8--;
            }
            nextSymH8[i] = stackTopH8 > 0
                    ? stackH8[stackTopH8 - 1] : -1;
            stackH8[stackTopH8++] = i;
        }
        for (int i = 0; i < symCountH8; i++) {
            JSONObject symbol = symbols.optJSONObject(i);
            int next = nextSymH8[i];
            int end = next < 0 ? lines.size()
                    : symNextLineH8[next] - 1 - symDecoH8[next];
            // Blank-line walk in place (306 hot-path8):
            // trim().isEmpty() copied every trailing line.
            while (end > symLineH8[i]
                    && isBlankLineH8(lines.get(end - 1))) {
                end--;
            }
            symbol.put("endLine", Math.max(end, symLineH8[i]));
        }
        // Globals, entry points and TODOs: same coverage as the
        // in-app mind-map outline, so AI and UI agree.
        JSONArray globals = new JSONArray();
        JSONArray entryPoints = new JSONArray();
        JSONArray todos = new JSONArray();
        java.util.regex.Pattern assignPattern = OUTLINE_ASSIGN;
        java.util.regex.Pattern todoPattern = OUTLINE_TODO;
        // Matcher reuse + deferred trim (306 hot-path8),
        // same as the symbol loop above: indented lines
        // (the majority) never read the trimmed form, and
        // the TODO scan only needs its substring on a '#'.
        java.util.regex.Matcher tm = todoPattern.matcher("");
        java.util.regex.Matcher am = assignPattern.matcher("");
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int hash = line.indexOf('#');
            if (hash >= 0) {
                if (tm.reset(line.substring(hash + 1).trim())
                        .find()) {
                    JSONObject t = new JSONObject();
                    t.put("line", i + 1);
                    t.put("kind", tm.group(1));
                    t.put("text", tm.group(2).trim());
                    todos.put(t);
                }
            }
            if (indentOf(line) != 0) continue;
            int taH8 = 0, tbH8 = line.length();
            while (taH8 < tbH8 && line.charAt(taH8) <= ' ') taH8++;
            while (tbH8 > taH8 && line.charAt(tbH8 - 1) <= ' ') {
                tbH8--;
            }
            if (taH8 >= tbH8 || line.charAt(taH8) == '#') continue;
            String stripped = line.substring(taH8, tbH8);
            if (stripped.startsWith("if __name__")) {
                JSONObject e = new JSONObject();
                e.put("line", i + 1);
                e.put("text", stripped);
                entryPoints.put(e);
                continue;
            }
            if (am.reset(stripped).find()) {
                JSONObject g = new JSONObject();
                g.put("line", i + 1);
                g.put("name", WS_RUN_H6
                        .matcher(am.group(1))
                        .replaceAll(""));
                globals.put(g);
            }
        }
        JSONObject o = new JSONObject();
        o.put("totalLines", lines.size());
        o.put("imports", imports);
        o.put("symbols", symbols);
        o.put("globals", globals);
        o.put("entryPoints", entryPoints);
        o.put("todos", todos);
        return o;
    }

    private static String outline(Context ctx, JSONObject args)
            throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        JSONObject parsed = parseOutline(file);
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("name", file.getName());
        o.put("totalLines", parsed.optInt("totalLines", 0));
        o.put("imports", parsed.optJSONArray("imports"));
        o.put("symbols", parsed.optJSONArray("symbols"));
        o.put("globals", parsed.optJSONArray("globals"));
        o.put("entryPoints", parsed.optJSONArray("entryPoints"));
        o.put("todos", parsed.optJSONArray("todos"));
        return o.toString();
    }

    private static String projectOutline(Context ctx) throws Exception {
        File project = requireProject(ctx);
        List<File> all = new ArrayList<>();
        collectForSearch(project, all, 2000);
        String rootPath = project.getAbsolutePath();
        JSONArray files = new JSONArray();
        int totalSymbols = 0;
        int pyCount = 0;
        boolean truncated = false;
        for (File file : all) {
            if (!file.getName().toLowerCase(Locale.US).endsWith(".py")) continue;
            pyCount++;
            if (files.length() >= 200) {
                truncated = true;
                continue;
            }
            if (file.length() > 1024 * 1024 || looksBinary(file)) continue;
            try {
                JSONObject parsed = parseOutline(file);
                JSONArray symbols = parsed.optJSONArray("symbols");
                JSONArray slim = new JSONArray();
                if (symbols != null) {
                    for (int i = 0; i < symbols.length() && i < 100; i++) {
                        JSONObject s = symbols.optJSONObject(i);
                        if (s == null) continue;
                        JSONObject entry = new JSONObject();
                        entry.put("name", s.optString("name", ""));
                        entry.put("kind", s.optString("kind", ""));
                        entry.put("line", s.optInt("line", 0));
                        entry.put("path", s.optString("path", ""));
                        slim.put(entry);
                    }
                    totalSymbols += symbols.length();
                }
                JSONObject entry = new JSONObject();
                entry.put("file", file.getAbsolutePath()
                        .substring(rootPath.length() + 1)
                        .replace(File.separatorChar, '/'));
                entry.put("path", file.getAbsolutePath());
                entry.put("lines", parsed.optInt("totalLines", 0));
                JSONArray imports = parsed.optJSONArray("imports");
                entry.put("imports", imports == null ? 0 : imports.length());
                entry.put("symbols", slim);
                files.put(entry);
            } catch (Exception ignored) {
                // Skip unparseable file, keep the rest of the outline.
            }
        }
        JSONObject o = ok();
        o.put("project", project.getAbsolutePath());
        o.put("files", files);
        o.put("totalFiles", pyCount);
        o.put("totalSymbols", totalSymbols);
        o.put("truncated", truncated);
        return o.toString();
    }


    // ---------- cleanup_backups / format_code ----------

    /**
     * D9: prune ai_backups. Keeps the newest keep_latest entries;
     * older entries are deleted when they are also older than
     * older_than_days (0 = no age limit). Stale index entries
     * (file gone) and orphan files (not in the index) are cleaned
     * too. dry_run reports without deleting and skips the gate.
     */
    private static String cleanupBackups(Context ctx,
                                         BuiltinTools.ActionConfirmer confirmer,
                                         JSONObject args) throws Exception {
        int keepLatest = intArg(args, 20, "keep_latest", "keepLatest");
        if (keepLatest < 0) keepLatest = 0;
        int olderThanDays = intArg(args, 0,
                "older_than_days", "olderThanDays");
        if (olderThanDays < 0) olderThanDays = 0;
        boolean dryRun = args.optBoolean("dry_run", false)
                || args.optBoolean("dryRun", false);
        long cutoff = olderThanDays > 0
                ? System.currentTimeMillis()
                        - olderThanDays * 24L * 60L * 60L * 1000L
                : Long.MAX_VALUE;
        synchronized (BACKUP_LOCK) {
            JSONArray index = readBackupIndex(ctx);
            File dir = backupDir(ctx);
            // Newest first ordering for the keep decision; the index
            // itself is append-ordered (oldest first).
            List<JSONObject> entries = new ArrayList<>();
            for (int i = 0; i < index.length(); i++) {
                JSONObject e = index.optJSONObject(i);
                if (e != null) entries.add(e);
            }
            entries.sort((a, b) -> Long.compare(
                    b.optLong("time", 0), a.optLong("time", 0)));
            List<JSONObject> doomed = new ArrayList<>();
            List<JSONObject> kept = new ArrayList<>();
            long freed = 0;
            int stale = 0;
            for (int i = 0; i < entries.size(); i++) {
                JSONObject e = entries.get(i);
                File f = new File(dir, e.optString("file", ""));
                if (!f.isFile()) {
                    stale++;
                    doomed.add(e);
                    continue;
                }
                boolean beyondKeep = i >= keepLatest;
                boolean oldEnough = e.optLong("time", 0) < cutoff;
                if (beyondKeep && oldEnough) {
                    doomed.add(e);
                    freed += f.length();
                } else {
                    kept.add(e);
                }
            }
            // Orphan files: in the dir but not referenced by index.
            java.util.Set<String> referenced = new java.util.HashSet<>();
            for (JSONObject e : entries) {
                referenced.add(e.optString("file", ""));
            }
            List<File> orphans = new ArrayList<>();
            File[] kids = dir.listFiles();
            if (kids != null) {
                for (File kid : kids) {
                    if (kid.isFile() && !kid.getName().equals("index.json")
                            && !referenced.contains(kid.getName())) {
                        orphans.add(kid);
                        freed += kid.length();
                    }
                }
            }
            JSONObject o = ok();
            o.put("dryRun", dryRun);
            o.put("totalBefore", entries.size());
            o.put("keepLatest", keepLatest);
            o.put("olderThanDays", olderThanDays);
            o.put("wouldDelete", doomed.size() + orphans.size());
            o.put("staleIndexEntries", stale);
            o.put("orphanFiles", orphans.size());
            o.put("freedBytes", freed);
            o.put("freedHuman", Io.humanSize(freed));
            o.put("remaining", kept.size());
            if (dryRun) {
                o.put("note", "dry_run：未删除任何备份；去掉 dry_run 真清理");
                return o.toString();
            }
            if (doomed.isEmpty() && orphans.isEmpty()) {
                o.put("deleted", 0);
                o.put("note", "没有需要清理的旧备份");
                return o.toString();
            }
            String denied = gate(ctx, confirmer, "cleanup_backups",
                    AiStore.CAT_FILE, "AI 想清理旧备份",
                    "工具：cleanup_backups\n将删除 " + (doomed.size()
                            + orphans.size()) + " 条旧备份（"
                            + Io.humanSize(freed) + "），保留最近 "
                            + kept.size() + " 条。删除后不可恢复。");
            if (denied != null) return denied;
            int deleted = 0;
            for (JSONObject e : doomed) {
                File f = new File(dir, e.optString("file", ""));
                if (!f.exists() || f.delete()) deleted++;
            }
            for (File orphan : orphans) {
                if (orphan.delete()) deleted++;
            }
            // Rewrite the index oldest-first, kept entries only.
            kept.sort((a, b) -> Long.compare(
                    a.optLong("time", 0), b.optLong("time", 0)));
            JSONArray newIndex = new JSONArray();
            for (JSONObject e : kept) newIndex.put(e);
            writeBackupIndex(ctx, newIndex);
            o.put("deleted", deleted);
            o.put("note", "已清理旧备份，保留最近 " + kept.size()
                    + " 条；list_backups 可核对");
            return o.toString();
        }
    }

    /**
     * D7: black formatting as an AI tool (black 24.10.0 is
     * preinstalled; same ide.py path as the editor menu).
     * code mode: format and return, never writes.
     * path mode: format the file; apply (default true) writes back
     * after backup + gate, apply=false previews with a diff.
     * Available in client and dev builds alike (not a self-check
     * tool); write-back is CAT_FILE, preview/code mode also works
     * under readonly (BuiltinTools pre-check exception).
     */
    private static String formatCodeTool(Context ctx,
                                         BuiltinTools.ActionConfirmer confirmer,
                                         JSONObject args) throws Exception {
        boolean hasCode = hasArg(args, "code");
        String rawPath = strArg(args, "path", "name").trim();
        if (!hasCode && rawPath.isEmpty()) {
            throw new Fail("missing_arg",
                    "format_code 需要 code（格式化片段）或 path（格式化文件）之一");
        }
        File file = null;
        String source;
        if (hasCode) {
            source = strArg(args, "code");
            if (!rawPath.isEmpty()) {
                file = resolve(ctx, rawPath, true);
            }
        } else {
            file = requireFile(resolve(ctx, rawPath, true), rawPath);
            source = readText(file);
        }
        boolean apply = args.has("apply")
                ? args.optBoolean("apply", true)
                : file != null && !hasCode;
        if (apply && file == null) {
            throw new Fail("missing_arg",
                    "apply=true 需要 path 指定写回哪个文件");
        }
        JSONObject result = new JSONObject(
                IdeTools.formatCodeBlocking(ctx, source, 60));
        if (!result.optBoolean("ok", false)) {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", result.optString("error", "format_failed"));
            o.put("message", result.optString("message", "格式化失败"));
            if (result.has("line")) o.put("line", result.optInt("line", 0));
            if (result.has("col")) o.put("col", result.optInt("col", 0));
            if (file != null) o.put("path", file.getAbsolutePath());
            return o.toString();
        }
        String formatted = result.optString("formatted",
                result.optString("code", source));
        boolean changed = !formatted.equals(source);
        JSONObject o = ok();
        o.put("changed", changed);
        o.put("formatter", "black");
        o.put("oldChars", source.length());
        o.put("newChars", formatted.length());
        if (file != null) {
            o.put("path", file.getAbsolutePath());
            o.put("name", file.getName());
        }
        if (!apply) {
            o.put("applied", false);
            o.put("formatted", truncate(formatted, MAX_TEXT_CHARS));
            if (file != null && changed) {
                o.put("diff", truncate(BuiltinTools.unifiedDiff(
                        source, formatted, file.getName()), MAX_DIFF_CHARS));
            }
            o.put("note", changed
                    ? "仅预览未写回；path 模式传 apply=true 写回"
                    : "已经是 black 格式，无需修改");
            return o.toString();
        }
        if (!changed) {
            o.put("applied", false);
            o.put("note", "已经是 black 格式，未修改");
            return o.toString();
        }
        guardEmptyOverwrite(source, formatted, false, file.getName());
        String diff = BuiltinTools.unifiedDiff(
                source, formatted, file.getName());
        String denied = gate(ctx, confirmer, "format_code",
                AiStore.CAT_FILE, "AI 想格式化文件",
                "工具：format_code\n文件：" + file.getAbsolutePath()
                        + "\n变更：" + diffSummaryText(diff)
                        + "\n写回前会备份，可用 restore_backup 恢复。\n\n"
                        + truncate(diff, 3000));
        if (denied != null) return denied;
        // Re-read before writing: if the file changed under us
        // (editor save), formatting the stale copy would clobber it.
        String now = file.isFile() ? readText(file) : "";
        if (!now.equals(source)) {
            throw new Fail("source_changed",
                    file.getName() + " 在格式化期间已被修改，未写回；"
                            + "重新调用 format_code 即可");
        }
        String backupId = backupFile(ctx, file);
        if (backupId == null) {
            throw new Fail("backup_failed", "备份原文件失败，未写入");
        }
        Io.write(file, formatted);
        AiContextSnapshotWriter.syncAfterWrite(ctx,
                file.getAbsolutePath(), file.getName(), formatted, false);
        o.put("applied", true);
        o.put("backupId", backupId);
        o.put("summary", diffSummary(diff));
        o.put("diff", truncate(diff, MAX_DIFF_CHARS));
        return o.toString();
    }

    // ---------- editor reveal & project notes ----------

    private static String editorReveal(Context ctx,
                                       BuiltinTools.ActionConfirmer confirmer,
                                       JSONObject args) throws Exception {
        String rawPath = strArg(args, "path", "name");
        File file = requireFile(resolveReadFlexible(ctx, rawPath), rawPath);
        int line = intArg(args, 1, "line");
        if (line < 1) throw new Fail("bad_range", "line 必须 >= 1");
        int endLine = intArg(args, line, "endLine");
        if (endLine < line) endLine = line;
        String denied = gate(ctx, confirmer, "editor_reveal", AiStore.CAT_APP,
                "AI 想在编辑器定位",
                "工具：editor_reveal\n打开文件：" + file.getAbsolutePath()
                        + "\n定位到第 " + line + " 行"
                        + (endLine > line ? "-" + endLine + " 行" : ""));
        if (denied != null) return denied;
        JSONObject record = new JSONObject();
        record.put("path", file.getAbsolutePath());
        record.put("line", line);
        record.put("endLine", endLine);
        record.put("time", System.currentTimeMillis());
        Io.write(new File(ctx.getFilesDir(), "editor_reveal.json"),
                record.toString());
        Intent broadcast = new Intent("com.yuez.yupy.EDITOR_REVEAL");
        broadcast.setPackage(ctx.getPackageName());
        broadcast.putExtra("reveal_path", file.getAbsolutePath());
        broadcast.putExtra("reveal_line", line);
        broadcast.putExtra("reveal_end_line", endLine);
        ctx.sendBroadcast(broadcast);
        android.app.Activity current = YuPyApp.currentActivity();
        Context base = current != null && !current.isFinishing()
                && !current.isDestroyed() ? current : ctx;
        Intent intent = new Intent(base, MainActivity.class);
        if (base == ctx) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("reveal_path", file.getAbsolutePath());
        intent.putExtra("reveal_line", line);
        intent.putExtra("reveal_end_line", endLine);
        // Exit the page the AI visited before this jump first
        // (no stacking); the editor home itself is protected.
        String exitedPage = YuPyApp.exitPreviousAiPage(MainActivity.class);
        base.startActivity(intent);
        YuPyApp.noteAiVisitedPage(MainActivity.class);
        JSONObject o = ok();
        o.put("path", file.getAbsolutePath());
        o.put("line", line);
        o.put("endLine", endLine);
        o.put("exitedPreviousPage", exitedPage == null
                ? JSONObject.NULL : exitedPage);
        o.put("note", "已打开编辑器并定位（MainActivity 消费 reveal_path/reveal_line）；"
                + "跳多页时先退出上一个页面再跳，不叠栈");
        return o.toString();
    }

    /** First-use .yupy_notes.md template (D9). */
    private static String notesTemplate(File project) {
        String name = project == null ? "项目" : project.getName();
        return "# " + name + " 项目笔记\n\n"
                + "## 项目结构\n\n"
                + "- 入口文件：\n- 主要模块：\n\n"
                + "## 约定\n\n"
                + "- 代码风格 / 命名：\n- 运行方式：\n\n"
                + "## 待办\n\n"
                + "- [ ] \n\n"
                + "## 备注\n\n";
    }

    private static String projectNotes(Context ctx,
                                       BuiltinTools.ActionConfirmer confirmer,
                                       JSONObject args) throws Exception {
        String action = strArg(args, "action").trim().toLowerCase(Locale.US);
        if (action.isEmpty()) action = "read";
        File project = requireProject(ctx);
        File notes = new File(project, ".yupy_notes.md");
        JSONObject o = ok();
        o.put("path", notes.getAbsolutePath());
        o.put("action", action);
        if (action.equals("read")) {
            // Read skips the gate even though the tool is CAT_FILE.
            if (!notes.isFile()) {
                // D9 first-use template: under full permission the
                // first read creates .yupy_notes.md from the
                // template; ask/readonly never write on a read, so
                // they get the template as a preview and the first
                // write/append creates the file with it prepended.
                String template = notesTemplate(project);
                String level = new AiStore(ctx)
                        .effectiveToolPermission(AiStore.CAT_FILE);
                if (AiStore.PERM_FULL.equals(level)) {
                    Io.write(notes, template);
                    o.put("exists", true);
                    o.put("created", true);
                    o.put("content", template);
                    o.put("note", "项目笔记首次使用，已自动创建模板 "
                            + ".yupy_notes.md，可用 append 补充");
                    return o.toString();
                }
                o.put("exists", false);
                o.put("content", "");
                o.put("template", template);
                o.put("note", "项目笔记还不存在；首次 write/append 会自动"
                        + "创建并带上模板（见 template），也可直接 write 全文");
                return o.toString();
            }
            o.put("exists", true);
            o.put("content", truncate(Io.read(notes, 1024L * 1024), 20000)/*vc380*/);
            return o.toString();
        }
        if (!action.equals("write") && !action.equals("append")) {
            throw new Fail("bad_arg", "action 只能是 read/write/append：" + action);
        }
        if (!hasArg(args, "content")) {
            throw new Fail("missing_arg", "write/append 缺少 content");
        }
        String content = strArg(args, "content");
        String denied = gate(ctx, confirmer, "project_notes", AiStore.CAT_FILE,
                "AI 想写项目笔记",
                "工具：project_notes\n动作：" + action
                        + "\n文件：" + notes.getAbsolutePath()
                        + "\n内容：" + content.length() + " 字符");
        if (denied != null) return denied;
        boolean firstCreate = !notes.isFile();
        if (action.equals("write") && notes.isFile()) {
            guardEmptyOverwrite(Io.read(notes), content,
                    allowEmptyArg(args), ".yupy_notes.md");
        }
        String backupId = notes.isFile() ? backupFile(ctx, notes) : null;
        String finalContent;
        if (action.equals("append") && notes.isFile()) {
            String old = Io.read(notes);
            finalContent = old.isEmpty() || old.endsWith("\n")
                    ? old + content
                    : old + "\n" + content;
        } else if (firstCreate && !content.trim().startsWith("#")) {
            // First write/append auto-creates with the template
            // header so structure/conventions/todo sections exist
            // from the start (D9).
            finalContent = notesTemplate(project) + "\n" + content
                    + (content.endsWith("\n") ? "" : "\n");
        } else {
            finalContent = content;
        }
        Io.write(notes, finalContent);
        o.put("exists", true);
        o.put("created", firstCreate);
        o.put("chars", finalContent.length());
        if (backupId != null) o.put("backupId", backupId);
        return o.toString();
    }
}
