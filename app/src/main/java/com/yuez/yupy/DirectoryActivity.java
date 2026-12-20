package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Full-screen file manager (the drawer in MainActivity, expanded).
 * One directory state shared with the drawer: every navigation writes
 * the fm_state_* preferences and the result extras, so expanding,
 * shrinking back, or opening a file never loses the folder, the
 * highlighted file or the scroll position. A folder IS the project:
 * entering it lists its children; there is no separate project page.
 *
 * Result protocol (consumed by MainActivity):
 *   fm_mode/fm_path/fm_tree/fm_doc/fm_project/fm_highlight/
 *   fm_trail_ids/fm_trail_names/fm_scroll_key/fm_scroll_y
 *       current directory state, always present
 *   action=openProjectPath, path, projectDir   internal file
 *   action=openProjectFile, uri, treeUri, name, projectName
 *   action=openUri, uri, name                  single external file
 *   action=openTree, treeUri, name             folder to browse
 *   fm_reopen_drawer=true                      shrink back to drawer
 */
public class DirectoryActivity extends Activity {
    private static final int REQ_TREE = 21;
    private static final int REQ_FILE = 22;

    /** One child document of a SAF tree. */
    public static final class Doc {
        public final String name;
        public final Uri uri;
        public final String documentId;
        public final boolean isDir;
        public final long size;
        public final String mime;
        public final long lastModified;

        Doc(String name, Uri uri, String documentId, boolean isDir, long size) {
            this(name, uri, documentId, isDir, size, null, 0);
        }

        Doc(String name, Uri uri, String documentId, boolean isDir,
            long size, String mime, long lastModified) {
            this.name = name;
            this.uri = uri;
            this.documentId = documentId;
            this.isDir = isDir;
            this.size = size;
            this.mime = mime;
            this.lastModified = lastModified;
        }
    }

    /** Children of a SAF tree root, folders first then .py then name. */
    public static List<Doc> listChildren(Context c, Uri treeUri) {
        return listChildrenOf(c, treeUri, DocumentsContract.getTreeDocumentId(treeUri));
    }

    /** Children of one folder inside a SAF tree (for recursive mirroring). */
    public static List<Doc> listChildrenOf(Context c, Uri treeUri, String parentDocId) {
        List<Doc> out = new ArrayList<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        };
        try (Cursor cur = c.getContentResolver().query(children, cols, null, null, null)) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    String docId = cur.getString(0);
                    String name = cur.getString(1);
                    String mime = cur.getString(2);
                    long size = cur.isNull(3) ? -1 : cur.getLong(3);
                    long modified = cur.getColumnCount() > 4
                            && !cur.isNull(4) ? cur.getLong(4) : 0;
                    if (docId == null || name == null) continue;
                    boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    Uri uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    out.add(new Doc(name, uri, docId, isDir, size,
                            mime, modified));
                }
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            boolean ap = a.name.endsWith(".py");
            boolean bp = b.name.endsWith(".py");
            if (ap != bp) return ap ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    /** Like listChildrenOf but failures throw instead of reading
     *  as an empty folder (cut/paste must never delete the source
     *  after copying an apparently-empty tree). */
    public static List<Doc> listChildrenOfStrict(Context c, Uri treeUri,
                                                 String parentDocId)
            throws Exception {
        Uri children = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        };
        List<Doc> out = new ArrayList<>();
        try (Cursor cur = c.getContentResolver()
                .query(children, cols, null, null, null)) {
            if (cur == null) {
                throw new IllegalStateException("无法读取文件夹内容");
            }
            while (cur.moveToNext()) {
                String docId = cur.getString(0);
                String name = cur.getString(1);
                String mime = cur.getString(2);
                long size = cur.isNull(3) ? -1 : cur.getLong(3);
                long modified = cur.isNull(4) ? 0 : cur.getLong(4);
                if (docId == null || name == null) {
                    throw new IllegalStateException("文件夹内容不完整");
                }
                boolean isDir = DocumentsContract.Document
                        .MIME_TYPE_DIR.equals(mime);
                Uri uri = DocumentsContract
                        .buildDocumentUriUsingTree(treeUri, docId);
                out.add(new Doc(name, uri, docId, isDir, size,
                        mime, modified));
            }
        }
        return out;
    }

    /** True while the persistable SAF grant for this uri is still held. */
    public static boolean hasPersistedAccess(Context c, Uri uri) {
        try {
            for (android.content.UriPermission perm
                    : c.getContentResolver().getPersistedUriPermissions()) {
                if (!perm.isReadPermission()) continue;
                if (perm.getUri().equals(uri)) return true;
                // A tree grant also covers documents inside that tree.
                String granted = perm.getUri().toString();
                String target = uri.toString();
                if (target.startsWith(granted)) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Parent folder of a picked document as a tree uri, or null when
     * the provider's document id carries no path (e.g. Downloads
     * "msf:123"). The grant for the file alone does NOT cover the
     * folder: callers must still get the tree authorized (picker
     * opened at this folder) before listing siblings.
     */
    public static Uri parentTreeUri(Uri fileUri) {
        try {
            String docId = DocumentsContract.getDocumentId(fileUri);
            if (docId == null) return null;
            int slash = docId.lastIndexOf('/');
            String parentId;
            if (slash > 0) {
                parentId = docId.substring(0, slash);
            } else {
                int colon = docId.indexOf(':');
                if (colon < 0) return null;
                parentId = docId.substring(0, colon + 1);
            }
            if (parentId.isEmpty()) return null;
            return DocumentsContract.buildTreeDocumentUri(
                    fileUri.getAuthority(), parentId);
        } catch (Exception e) {
            return null;
        }
    }

    /** Real filesystem path for external-storage documents, or null.
     *  Lets a picked file open directly as a path project when the
     *  path is readable, with no second folder picker. */
    public static java.io.File realPathFor(Uri fileUri) {
        try {
            String docId = DocumentsContract.getDocumentId(fileUri);
            if (docId == null) return null;
            int colon = docId.indexOf(':');
            if (colon < 0) return null;
            String volume = docId.substring(0, colon);
            String rel = docId.substring(colon + 1);
            if (rel.isEmpty()) return null;
            String base = "primary".equals(volume)
                    ? "/storage/emulated/0" : "/storage/" + volume;
            java.io.File f = new java.io.File(base, rel);
            return f.isFile() && f.canRead() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Parent folder name inferred from the document id (project name
     *  when no folder grant exists; siblings just stay unlisted). */
    public static String inferredProjectName(Uri fileUri) {
        try {
            String docId = DocumentsContract.getDocumentId(fileUri);
            if (docId == null) return null;
            int slash = docId.lastIndexOf('/');
            if (slash <= 0) return null;
            String parent = docId.substring(0, slash);
            int s2 = parent.lastIndexOf('/');
            String name = s2 >= 0 ? parent.substring(s2 + 1) : parent;
            int colon = name.lastIndexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);
            return name.isEmpty() ? null : name;
        } catch (Exception e) {
            return null;
        }
    }

    /** True when treeUri is the file's folder or an ancestor of it. */
    public static boolean treeCoversFile(Uri treeUri, Uri fileUri) {
        try {
            if (treeUri == null || fileUri == null) return false;
            if (!String.valueOf(treeUri.getAuthority())
                    .equals(String.valueOf(fileUri.getAuthority()))) return false;
            String treeId = DocumentsContract.getTreeDocumentId(treeUri);
            String docId = DocumentsContract.getDocumentId(fileUri);
            return docId.equals(treeId) || docId.startsWith(treeId + "/")
                    || (treeId.endsWith(":") && docId.startsWith(treeId));
        } catch (Exception e) {
            return false;
        }
    }

    /** Already-authorized tree covering this file, or null. */
    public static Uri coveringTreeGrant(Context c, Uri fileUri) {
        try {
            for (android.content.UriPermission perm
                    : c.getContentResolver().getPersistedUriPermissions()) {
                if (!perm.isReadPermission()) continue;
                Uri granted = perm.getUri();
                if (granted.getPath() != null
                        && granted.getPath().startsWith("/tree/")
                        && treeCoversFile(granted, fileUri)) {
                    return granted;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Display name of a SAF tree root folder. */
    public static String treeDisplayName(Context c, Uri treeUri) {
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, DocumentsContract.getTreeDocumentId(treeUri));
            try (Cursor cur = c.getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null)) {
                if (cur != null && cur.moveToFirst() && cur.getString(0) != null) {
                    return cur.getString(0);
                }
            }
        } catch (Exception ignored) {}
        String seg = treeUri.getLastPathSegment();
        if (seg != null) {
            int slash = seg.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < seg.length()) return seg.substring(slash + 1);
            int colon = seg.lastIndexOf(':');
            if (colon >= 0 && colon + 1 < seg.length()) return seg.substring(colon + 1);
            if (!seg.isEmpty()) return seg;
        }
        return "外部项目";
    }

    // ---------- Shared directory state (drawer <-> full screen) ----------

    public static SharedPreferences fmPrefs(Context c) {
        return c.getSharedPreferences("yupy", Context.MODE_PRIVATE);
    }

    /** Persist the one directory state both file managers read. */
    public static void writeFmState(Context c, boolean external, String path,
                                    String tree, String doc, String project,
                                    String highlight, String trailIds,
                                    String trailNames, String scrollKey,
                                    int scrollY) {
        fmPrefs(c).edit()
                .putString("fm_state_mode", external ? "external" : "internal")
                .putString("fm_state_path", path != null ? path : "")
                .putString("fm_state_tree", tree != null ? tree : "")
                .putString("fm_state_doc", doc != null ? doc : "")
                .putString("fm_state_project", project != null ? project : "")
                .putString("fm_state_highlight",
                        highlight != null ? highlight : "")
                .putString("fm_state_trail_ids",
                        trailIds != null ? trailIds : "")
                .putString("fm_state_trail_names",
                        trailNames != null ? trailNames : "")
                .putString("fm_state_scroll_key",
                        scrollKey != null ? scrollKey : "")
                .putInt("fm_state_scroll_y", Math.max(0, scrollY))
                .putString("fm_last_path", path != null ? path : "")
                .apply();
    }

    /** Multi-select state shared drawer <-> full-screen: mode +
     *  selected keys (internal absolute paths / external docIds),
     *  newline-joined like the trail. Written on every sync so
     *  expanding or shrinking never drops the selection. */
    public static void writeFmSelection(Context c, boolean mode,
                                        java.util.Collection<String> keys) {
        StringBuilder sb = new StringBuilder();
        if (mode && keys != null) {
            for (String k : keys) {
                if (k == null || k.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(k.replace("\n", " "));
            }
        }
        fmPrefs(c).edit()
                .putBoolean("fm_state_select_mode", mode && sb.length() > 0)
                .putString("fm_state_selected", sb.toString())
                .apply();
    }

    public static String joinTrail(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(p != null ? p.replace("\n", " ") : "");
        }
        return sb.toString();
    }

    public static List<String> splitTrail(String joined) {
        List<String> out = new ArrayList<>();
        if (joined == null || joined.isEmpty()) return out;
        for (String p : joined.split("\n", -1)) out.add(p);
        return out;
    }

    // ---------- External-folder bookmarks (name/tree/doc/project) ----------

    public static final class ExtBookmark {
        public final String name;
        public final String treeUri;
        public final String docId;
        public final String project;

        ExtBookmark(String name, String treeUri, String docId,
                    String project) {
            this.name = name;
            this.treeUri = treeUri;
            this.docId = docId;
            this.project = project;
        }
    }

    public static List<ExtBookmark> extBookmarks(Context c) {
        List<ExtBookmark> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(
                    fmPrefs(c).getString("fm_ext_bookmarks", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String tree = o.optString("tree", "");
                if (tree.isEmpty()) continue;
                out.add(new ExtBookmark(o.optString("name", "外部文件夹"),
                        tree, o.optString("doc", ""),
                        o.optString("project", "")));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** @return true when newly added, false when already bookmarked. */
    public static boolean addExtBookmark(Context c, String name, String tree,
                                         String doc, String project) {
        for (ExtBookmark b : extBookmarks(c)) {
            if (b.treeUri.equals(tree) && b.docId.equals(doc)) return false;
        }
        try {
            JSONArray a = new JSONArray(
                    fmPrefs(c).getString("fm_ext_bookmarks", "[]"));
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("tree", tree);
            o.put("doc", doc);
            o.put("project", project != null ? project : "");
            a.put(o);
            fmPrefs(c).edit().putString("fm_ext_bookmarks", a.toString())
                    .apply();
        } catch (Exception ignored) {
        }
        return true;
    }

    public static void removeExtBookmark(Context c, String tree, String doc) {
        try {
            JSONArray a = new JSONArray();
            for (ExtBookmark b : extBookmarks(c)) {
                if (b.treeUri.equals(tree) && b.docId.equals(doc)) continue;
                JSONObject o = new JSONObject();
                o.put("name", b.name);
                o.put("tree", b.treeUri);
                o.put("doc", b.docId);
                o.put("project", b.project);
                a.put(o);
            }
            fmPrefs(c).edit().putString("fm_ext_bookmarks", a.toString())
                    .apply();
        } catch (Exception ignored) {
        }
    }

    // ---------- Shared internal clipboard (drawer <-> full screen) ----------

    public static void writeFmClipboard(Context c, List<File> files,
                                        boolean cut) {
        JSONArray a = new JSONArray();
        if (files != null) {
            for (File f : files) a.put(f.getAbsolutePath());
        }
        fmPrefs(c).edit()
                .putString("fm_clip_paths", a.toString())
                .putBoolean("fm_clip_cut", cut)
                .apply();
    }

    public static List<File> readFmClipboard(Context c) {
        List<File> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(
                    fmPrefs(c).getString("fm_clip_paths", "[]"));
            for (int i = 0; i < a.length(); i++) {
                File f = new File(a.optString(i, ""));
                if (f.exists()) out.add(f);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static boolean fmClipboardCut(Context c) {
        return fmPrefs(c).getBoolean("fm_clip_cut", false);
    }

    // ---------- Zip / unzip (real files, shared by both managers) ----------

    public static boolean isArchiveName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".zip") || n.endsWith(".rar")
                || n.endsWith(".7z") || n.endsWith(".tar")
                || n.endsWith(".gz") || n.endsWith(".tgz")
                || n.endsWith(".bz2") || n.endsWith(".xz");
    }

    public static boolean isZipName(String name) {
        return name != null
                && name.toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    public static String zipBaseName(String name) {
        if (isZipName(name)) return name.substring(0, name.length() - 4);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** First free "name", "name (1)", ... inside dir. */
    public static File uniqueChild(File dir, String name) {
        File target = new File(dir, name);
        if (!target.exists()) return target;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int n = 1; ; n++) {
            target = new File(dir, stem + " (" + n + ")" + ext);
            if (!target.exists()) return target;
        }
    }

    public static String uniqueEntryName(Set<String> used, String name) {
        if (used.add(name)) return name;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int n = 1; ; n++) {
            String candidate = stem + " (" + n + ")" + ext;
            if (used.add(candidate)) return candidate;
        }
    }

    /** Compress files/folders into destZip. Returns entry count. */
    public static int zipFiles(List<File> sources, File destZip)
            throws Exception {
        int[] count = {0};
        Set<String> used = new HashSet<>();
        String destCanon = destZip.getCanonicalPath();
        try (ZipOutputStream zos = new ZipOutputStream(
                new FileOutputStream(destZip))) {
            for (File src : sources) {
                if (!src.exists()) continue;
                if (src.getCanonicalPath().equals(destCanon)) continue;
                String entry = uniqueEntryName(used, src.getName()
                        + (src.isDirectory() ? "/" : ""));
                zipFileEntry(zos, src, entry, destCanon, count,
                        new HashSet<>());
            }
        }
        if (count[0] == 0) {
            destZip.delete();
            throw new IllegalStateException("没有可压缩的文件");
        }
        return count[0];
    }

    private static void zipFileEntry(ZipOutputStream zos, File src,
                                     String entry, String destCanon,
                                     int[] count, Set<String> visitedDirs)
            throws Exception {
        if (src.isDirectory()) {
            if (!visitedDirs.add(src.getCanonicalPath())) return;
            zos.putNextEntry(new ZipEntry(
                    entry.endsWith("/") ? entry : entry + "/"));
            zos.closeEntry();
            count[0]++;
            File[] kids = src.listFiles();
            if (kids == null) return;
            Arrays.sort(kids, (a, b) ->
                    a.getName().compareToIgnoreCase(b.getName()));
            String prefix = entry.endsWith("/") ? entry : entry + "/";
            for (File kid : kids) {
                if (kid.getCanonicalPath().equals(destCanon)) continue;
                zipFileEntry(zos, kid, prefix + kid.getName(), destCanon,
                        count, visitedDirs);
            }
        } else {
            zos.putNextEntry(new ZipEntry(entry));
            try (InputStream in = new FileInputStream(src)) {
                byte[] buf = new byte[65536];
                int len;
                while ((len = in.read(buf)) > 0) zos.write(buf, 0, len);
            }
            zos.closeEntry();
            count[0]++;
        }
    }

    /**
     * Extract zip into destDir. Zip-slip entries are rejected; an
     * existing file is never overwritten (a " (1)" copy is made).
     * Returns extracted file count.
     */
    public static int unzipFile(File zip, File destDir) throws Exception {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new IllegalStateException("创建解压目录失败");
        }
        String destCanon = destDir.getCanonicalPath();
        int count = 0;
        long totalBytes = 0;
        int entries = 0;
        try (ZipInputStream zis = new ZipInputStream(
                new FileInputStream(zip))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                if (++entries > 50000) {
                    throw new IllegalStateException(
                            "压缩包条目超过 50000，拒绝解压");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.isEmpty() || name.startsWith("/")) continue;
                File target = new File(destDir, name);
                String canon = target.getCanonicalPath();
                if (!canon.equals(destCanon)
                        && !canon.startsWith(destCanon + File.separator)) {
                    throw new IllegalStateException(
                            "压缩包含非法路径：" + name);
                }
                if (entry.isDirectory() || name.endsWith("/")) {
                    target.mkdirs();
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }
                    if (target.exists()) {
                        target = uniqueChild(parent, target.getName());
                    }
                    try (OutputStream out = new FileOutputStream(target)) {
                        int len;
                        while ((len = zis.read(buf)) > 0) {
                            totalBytes += len;
                            if (totalBytes > 4L * 1024 * 1024 * 1024) {
                                out.close();
                                target.delete();
                                throw new IllegalStateException(
                                        "解压总大小超过 4GB 上限"
                                                + "（疑似 zip 炸弹）");
                            }
                            out.write(buf, 0, len);
                        }
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        if (count == 0) throw new IllegalStateException("压缩包里没有文件");
        return count;
    }

    public static String mimeForName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".py") || n.endsWith(".pyw")) return "text/x-python";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".md") || n.endsWith(".txt") || n.endsWith(".toml")
                || n.endsWith(".cfg") || n.endsWith(".ini")
                || n.endsWith(".csv") || n.endsWith(".html")
                || n.endsWith(".css") || n.endsWith(".js")) {
            return "text/plain";
        }
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }

    /** Compress SAF documents into a new zip inside destParentDocId. */
    public static String zipExternal(Context c, Uri treeUri,
                                     List<Doc> sources,
                                     String destParentDocId, String zipName)
            throws Exception {
        Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, destParentDocId);
        Uri created = DocumentsContract.createDocument(
                c.getContentResolver(), parentUri, "application/zip",
                zipName);
        if (created == null) throw new IllegalStateException("创建压缩包失败");
        int[] count = {0};
        Set<String> used = new HashSet<>();
        try (OutputStream raw = c.getContentResolver()
                     .openOutputStream(created);
             ZipOutputStream zos = new ZipOutputStream(raw)) {
            if (raw == null) throw new IllegalStateException("无法写入压缩包");
            for (Doc src : sources) {
                String entry = uniqueEntryName(used,
                        src.name + (src.isDir ? "/" : ""));
                zipExternalEntry(c, treeUri, src, entry, zos, count,
                        new HashSet<>());
            }
        } catch (Exception e) {
            try {
                DocumentsContract.deleteDocument(c.getContentResolver(),
                        created);
            } catch (Exception ignored) {
            }
            throw e;
        }
        if (count[0] == 0) {
            try {
                DocumentsContract.deleteDocument(c.getContentResolver(),
                        created);
            } catch (Exception ignored) {
            }
            throw new IllegalStateException("没有可压缩的文件");
        }
        return zipName;
    }

    private static void zipExternalEntry(Context c, Uri treeUri, Doc src,
                                         String entry, ZipOutputStream zos,
                                         int[] count,
                                         Set<String> visitedDirs)
            throws Exception {
        if (src.isDir) {
            if (!visitedDirs.add(src.documentId)) return;
            zos.putNextEntry(new ZipEntry(
                    entry.endsWith("/") ? entry : entry + "/"));
            zos.closeEntry();
            count[0]++;
            String prefix = entry.endsWith("/") ? entry : entry + "/";
            for (Doc kid : listChildrenOfStrict(c, treeUri, src.documentId)) {
                zipExternalEntry(c, treeUri, kid, prefix + kid.name, zos,
                        count, visitedDirs);
            }
        } else {
            zos.putNextEntry(new ZipEntry(entry));
            try (InputStream in = c.getContentResolver()
                    .openInputStream(src.uri)) {
                if (in == null) {
                    throw new IllegalStateException("无法读取 " + src.name);
                }
                byte[] buf = new byte[65536];
                int len;
                while ((len = in.read(buf)) > 0) zos.write(buf, 0, len);
            }
            zos.closeEntry();
            count[0]++;
        }
    }

    /**
     * Extract a SAF zip into destParentDocId (or a new folder named
     * folderName inside it when folderName != null). Returns count.
     */
    public static int unzipExternal(Context c, Uri treeUri, Doc zip,
                                    String destParentDocId,
                                    String folderName) throws Exception {
        String destDocId = destParentDocId;
        if (folderName != null) {
            Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri, destParentDocId);
            Uri folder = DocumentsContract.createDocument(
                    c.getContentResolver(), parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR, folderName);
            if (folder == null) {
                throw new IllegalStateException("创建解压文件夹失败");
            }
            destDocId = DocumentsContract.getDocumentId(folder);
        }
        Map<String, String> dirIds = new HashMap<>();
        dirIds.put("", destDocId);
        int count = 0;
        long totalBytes = 0;
        int entries = 0;
        try (InputStream raw = c.getContentResolver()
                     .openInputStream(zip.uri);
             ZipInputStream zis = new ZipInputStream(raw)) {
            if (raw == null) throw new IllegalStateException("无法读取压缩包");
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                if (++entries > 50000) {
                    throw new IllegalStateException(
                            "压缩包条目超过 50000，拒绝解压");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.isEmpty() || name.startsWith("/")) continue;
                String[] parts = name.split("/");
                StringBuilder rel = new StringBuilder();
                boolean bad = false;
                for (String part : parts) {
                    if (part.isEmpty() || part.equals(".")) continue;
                    if (part.equals("..")) { bad = true; break; }
                    if (rel.length() > 0) rel.append('/');
                    rel.append(part);
                }
                if (bad) {
                    throw new IllegalStateException(
                            "压缩包含非法路径：" + name);
                }
                if (rel.length() == 0) continue;
                boolean isDir = entry.isDirectory() || name.endsWith("/");
                String[] segs = rel.toString().split("/");
                int dirSegs = isDir ? segs.length : segs.length - 1;
                String parentRel = "";
                for (int i = 0; i < dirSegs; i++) {
                    String nextRel = parentRel.isEmpty() ? segs[i]
                            : parentRel + "/" + segs[i];
                    if (!dirIds.containsKey(nextRel)) {
                        String parentId = dirIds.get(parentRel);
                        String existing = findChildDocId(c, treeUri,
                                parentId, segs[i], true);
                        if (existing != null) {
                            dirIds.put(nextRel, existing);
                        } else {
                            Uri parentUri = DocumentsContract
                                    .buildDocumentUriUsingTree(treeUri,
                                            parentId);
                            Uri made = DocumentsContract.createDocument(
                                    c.getContentResolver(), parentUri,
                                    DocumentsContract.Document.MIME_TYPE_DIR,
                                    segs[i]);
                            if (made == null) {
                                throw new IllegalStateException(
                                        "创建文件夹失败：" + segs[i]);
                            }
                            dirIds.put(nextRel,
                                    DocumentsContract.getDocumentId(made));
                        }
                    }
                    parentRel = nextRel;
                }
                if (!isDir) {
                    String parentId = dirIds.get(parentRel);
                    Uri parentUri = DocumentsContract
                            .buildDocumentUriUsingTree(treeUri, parentId);
                    String fileName = segs[segs.length - 1];
                    Uri made = DocumentsContract.createDocument(
                            c.getContentResolver(), parentUri,
                            mimeForName(fileName), fileName);
                    if (made == null) {
                        throw new IllegalStateException(
                                "创建文件失败：" + fileName);
                    }
                    try (OutputStream out = c.getContentResolver()
                            .openOutputStream(made)) {
                        if (out == null) {
                            throw new IllegalStateException(
                                    "无法写入 " + fileName);
                        }
                        int len;
                        while ((len = zis.read(buf)) > 0) {
                            totalBytes += len;
                            if (totalBytes > 4L * 1024 * 1024 * 1024) {
                                throw new IllegalStateException(
                                        "解压总大小超过 4GB 上限"
                                                + "（疑似 zip 炸弹）");
                            }
                            out.write(buf, 0, len);
                        }
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        if (count == 0) throw new IllegalStateException("压缩包里没有文件");
        return count;
    }

    public static String findChildDocId(Context c, Uri treeUri,
                                        String parentDocId, String name,
                                        boolean wantDir) {
        for (Doc d : listChildrenOf(c, treeUri, parentDocId)) {
            if (d.name.equals(name) && d.isDir == wantDir) {
                return d.documentId;
            }
        }
        return null;
    }

    // ---------- One flat file row (drawer + full screen, no cards) ----------

    /**
     * @param selected null = normal mode (no checkbox);
     *                 TRUE/FALSE = multi-select checkbox state
     */
    public static View fmRow(Context c, String name, String sub, boolean dir,
                             boolean highlighted, Boolean selected,
                             Runnable onClick, Runnable onLongClick) {
        return fmRow(c, name, sub, dir, highlighted, selected,
                onClick, onLongClick, null);
    }

    public static View fmRow(Context c, String name, String sub, boolean dir,
                             boolean highlighted, Boolean selected,
                             Runnable onClick, Runnable onLongClick,
                             File thumbFile) {
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(Ui.dp(c, 10), Ui.dp(c, 5), Ui.dp(c, 8), Ui.dp(c, 5));
        row.setMinimumHeight(Ui.dp(c, 50));
        row.setTag(R.id.fm_highlighted, highlighted);
        row.setBackgroundColor(fmRowBg(highlighted,
                Boolean.TRUE.equals(selected)));
        Ui.addRipple(row, 8);
        row.setClickable(true);
        if (selected != null) {
            ImageView box = new ImageView(c);
            box.setImageResource(selected ? R.drawable.ic_checkbox
                    : R.drawable.ic_square);
            box.setColorFilter(selected ? Ui.BLUE : Ui.FAINT);
            int bp = Ui.dp(c, 5);
            box.setPadding(bp, bp, bp, bp);
            box.setContentDescription(selected ? "已选" : "未选");
            box.setTag("fmCheck");
            row.addView(box, Ui.lp(Ui.dp(c, 32), Ui.dp(c, 32)));
        }
        ImageView icon = new ImageView(c);
        String lower = name.toLowerCase(Locale.ROOT);
        icon.setImageResource(dir ? R.drawable.ic_folder
                : lower.endsWith(".py") || lower.endsWith(".pyw")
                        || lower.endsWith(".java") || lower.endsWith(".js")
                        || lower.endsWith(".json") || lower.endsWith(".html")
                        || lower.endsWith(".css") || lower.endsWith(".xml")
                        || lower.endsWith(".sh")
                ? R.drawable.ic_code
                : lower.endsWith(".png") || lower.endsWith(".jpg")
                        || lower.endsWith(".jpeg") || lower.endsWith(".gif")
                        || lower.endsWith(".webp") || lower.endsWith(".bmp")
                        || lower.endsWith(".svg")
                ? R.drawable.ic_image
                : lower.endsWith(".md") || lower.endsWith(".txt")
                        || lower.endsWith(".log")
                ? R.drawable.ic_text
                : lower.endsWith(".pdf") || lower.endsWith(".epub")
                ? R.drawable.ic_book
                : lower.endsWith(".mp4") || lower.endsWith(".mkv")
                        || lower.endsWith(".mov") || lower.endsWith(".webm")
                        || lower.endsWith(".avi") || lower.endsWith(".3gp")
                ? R.drawable.ic_image
                : isArchiveName(name) ? R.drawable.ic_archive
                : R.drawable.ic_file);
        icon.setColorFilter(dir || highlighted ? Ui.BLUE_DARK : Ui.MUTED);
        int pad = Ui.dp(c, 6);
        icon.setPadding(pad, pad, pad, pad);
        row.addView(icon, Ui.lp(Ui.dp(c, 34), Ui.dp(c, 34)));
        if (thumbFile != null && !dir) loadThumb(icon, thumbFile);
        LinearLayout texts = Ui.col(c);
        texts.setPaddingRelative(Ui.dp(c, 6), 0, 0, 0);
        TextView label = Ui.rawText(c, name, 14,
                highlighted ? Ui.BLUE_DARK : Ui.TEXT, dir || highlighted);
        label.setMaxLines(2);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setContentDescription(name);
        texts.addView(label);
        if (sub != null && !sub.isEmpty()) {
            TextView meta = Ui.text(c, sub, 11, Ui.MUTED, false);
            meta.setSingleLine(true);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(meta);
        }
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (dir && selected == null && !"..".equals(name)) {
            ImageView chev = new ImageView(c);
            chev.setImageResource(R.drawable.ic_chevron);
            chev.setColorFilter(Ui.FAINT);
            int cp = Ui.dp(c, 5);
            chev.setPadding(cp, cp, cp, cp);
            row.addView(chev, Ui.lp(Ui.dp(c, 24), Ui.dp(c, 24)));
        }
        Ui.pressable(row);
        if (onClick != null) row.setOnClickListener(v -> onClick.run());
        if (onLongClick != null) {
            row.setOnLongClickListener(v -> {
                v.performHapticFeedback(
                        android.view.HapticFeedbackConstants.LONG_PRESS);
                onLongClick.run();
                return true;
            });
        }
        return row;
    }


    // Async thumbnails: image downsampled, video first frame,
    // LRU cache, corrupted keeps the default icon. Decode never
    // runs on the UI thread so scrolling stays smooth.
    private static final android.util.LruCache<String,
            android.graphics.Bitmap> THUMB_CACHE =
            new android.util.LruCache<>(96);
    private static final java.util.Set<String> THUMB_BAD =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());
    private static final java.util.concurrent.ExecutorService THUMB_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2);

    private static boolean isThumbName(String n) {
        return n.endsWith(".png") || n.endsWith(".jpg")
                || n.endsWith(".jpeg") || n.endsWith(".gif")
                || n.endsWith(".webp") || n.endsWith(".bmp")
                || n.endsWith(".mp4") || n.endsWith(".mkv")
                || n.endsWith(".mov") || n.endsWith(".webm")
                || n.endsWith(".avi") || n.endsWith(".3gp");
    }

    private static void loadThumb(ImageView icon, File f) {
        String lower = f.getName().toLowerCase(Locale.ROOT);
        if (!isThumbName(lower)) return;
        String key = f.getAbsolutePath() + "@" + f.lastModified();
        icon.setTag(R.id.fm_highlighted, key);
        android.graphics.Bitmap hit = THUMB_CACHE.get(key);
        if (hit != null) { applyThumb(icon, hit); return; }
        if (THUMB_BAD.contains(key)) return;
        THUMB_POOL.execute(() -> {
            android.graphics.Bitmap bmp = null;
            try {
                boolean video = lower.endsWith(".mp4")
                        || lower.endsWith(".mkv") || lower.endsWith(".mov")
                        || lower.endsWith(".webm") || lower.endsWith(".avi")
                        || lower.endsWith(".3gp");
                if (video) {
                    android.media.MediaMetadataRetriever mmr =
                            new android.media.MediaMetadataRetriever();
                    try {
                        mmr.setDataSource(f.getAbsolutePath());
                        bmp = mmr.getFrameAtTime(0,
                                android.media.MediaMetadataRetriever
                                        .OPTION_CLOSEST_SYNC);
                    } finally { mmr.release(); }
                } else {
                    android.graphics.BitmapFactory.Options o =
                            new android.graphics.BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeFile(
                            f.getAbsolutePath(), o);
                    if (o.outWidth > 0 && o.outHeight > 0) {
                        int sample = 1;
                        while (o.outWidth / (sample * 2) >= 96
                                && o.outHeight / (sample * 2) >= 96)
                            sample *= 2;
                        o.inJustDecodeBounds = false;
                        o.inSampleSize = sample;
                        bmp = android.graphics.BitmapFactory.decodeFile(
                                f.getAbsolutePath(), o);
                    }
                }
                if (bmp != null && (bmp.getWidth() > 160
                        || bmp.getHeight() > 160)) {
                    float scale = 160f / Math.max(bmp.getWidth(),
                            bmp.getHeight());
                    bmp = android.graphics.Bitmap.createScaledBitmap(bmp,
                            Math.max(1, (int) (bmp.getWidth() * scale)),
                            Math.max(1, (int) (bmp.getHeight() * scale)),
                            true);
                }
            } catch (Throwable ignored) { bmp = null; }
            if (bmp == null) { THUMB_BAD.add(key); return; }
            THUMB_CACHE.put(key, bmp);
            final android.graphics.Bitmap done = bmp;
            icon.post(() -> {
                if (key.equals(icon.getTag(R.id.fm_highlighted)))
                    applyThumb(icon, done);
            });
        });
    }

    private static void applyThumb(ImageView icon,
            android.graphics.Bitmap bmp) {
        icon.setColorFilter(null);
        icon.setPadding(0, 0, 0, 0);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setImageBitmap(bmp);
        Ui.addRipple(icon, 6);
    }

    /** Current file (warm gold tint) vs multi-selected (neutral
     *  grey) vs both (deeper gold): never the same colour, so the
     *  open file stays identifiable during multi-select. */
    public static int fmRowBg(boolean current, boolean selected) {
        if (current && selected) return Ui.dark ? 0xFF3A3524 : 0xFFEDE3C8;
        if (current) return Ui.dark ? 0xFF2E2B20 : 0xFFF3EFE0;
        if (selected) return Ui.TRACK;
        return 0;
    }

    /** In-place checkbox/background update: no list rebuild. */
    public static void updateFmRowSelection(View row, boolean selected) {
        if (!(row instanceof ViewGroup)) return;
        row.setBackgroundColor(fmRowBg(
                Boolean.TRUE.equals(row.getTag(R.id.fm_highlighted)), selected));
        ViewGroup g = (ViewGroup) row;
        for (int i = 0; i < g.getChildCount(); i++) {
            View ch = g.getChildAt(i);
            if ("fmCheck".equals(ch.getTag()) && ch instanceof ImageView) {
                ImageView box = (ImageView) ch;
                box.setImageResource(selected ? R.drawable.ic_checkbox
                        : R.drawable.ic_square);
                box.setColorFilter(selected ? Ui.BLUE : Ui.FAINT);
                box.setContentDescription(selected ? "已选" : "未选");
                box.animate().scaleX(1.15f).scaleY(1.15f).setDuration(70)
                        .withEndAction(() -> box.animate().scaleX(1f)
                                .scaleY(1f).setDuration(70).start()).start();
            }
        }
    }

    // One formatter per thread: fmMeta runs per row, and the
    // directory scan now computes meta strings off the UI
    // thread, where a shared SimpleDateFormat would race.
    private static final ThreadLocal<SimpleDateFormat> FM_META_FORMAT =
            new ThreadLocal<SimpleDateFormat>() {
                @Override protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat(
                            "yyyy-MM-dd HH:mm", Locale.CHINA);
                }
            };

    public static String fmMeta(long modified, boolean dir, long size,
                                int childCount) {
        StringBuilder sb = new StringBuilder();
        if (modified > 0) {
            sb.append(FM_META_FORMAT.get().format(new Date(modified)));
        }
        if (sb.length() > 0) sb.append(" · ");
        if (dir) {
            sb.append(childCount >= 0 ? "共" + childCount + "项" : "文件夹");
        } else {
            sb.append(Io.humanSize(size));
        }
        return sb.toString();
    }

    // ---------- Full-screen file manager instance ----------

    private Prefs prefs;
    private LinearLayout listBox;
    private LinearLayout footerBox;
    private ScrollView scrollView;
    private TextView titleView;
    private TextView pathView;
    private ImageView upBtn;
    private boolean reopenDrawer;
    private boolean resultLocked;

    private boolean external;
    private File dir;                       // internal current folder
    private String treeUriStr;              // external tree
    private String projectName;             // external root name
    private final List<String> trailIds = new ArrayList<>();
    private final List<String> trailNames = new ArrayList<>();
    private String query = "";
    private Runnable searchTask;
    private final android.os.Handler searchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean showBookmarks;
    private boolean selectMode;
    private final Set<String> selected = new LinkedHashSet<>();
    private String highlight = "";
    private final Map<String, Integer> scrollByDir = new HashMap<>();
    private int desiredScroll = -1;
    private boolean scrollToHighlight;
    private boolean firstRefresh = true;
    private View highlightRow;
    // Bumped on every renderList: background scans and pending
    // row batches from a superseded render drop themselves.
    private volatile int renderGen;
    private static final int ROW_BATCH_FIRST = 48;
    private static final int ROW_BATCH = 32;
    // Windowed building: rows past the first batch are built
    // only as the user scrolls near the bottom, so a folder
    // with thousands of files never builds thousands of rows
    // the user may never look at.
    private List<FmRowData> pendingRows;
    private List<FmRowData> lastRows;
    private int pendingFrom;
    private int pendingGen;
    private List<Doc> clipDocs;
    private boolean clipDocsCut;
    private String clipDocsTree;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        reopenDrawer = getIntent().getBooleanExtra("fm_reopen_drawer", false);
        initState();
        buildUi();
        refresh();
    }

    private void initState() {
        Intent in = getIntent();
        SharedPreferences sp = fmPrefs(this);
        String mode = in.getStringExtra("fm_mode");
        if (mode == null) mode = sp.getString("fm_state_mode", "internal");
        String path = in.getStringExtra("fm_path");
        if (path == null) path = sp.getString("fm_state_path", "");
        String tree = in.getStringExtra("fm_tree");
        if (tree == null) tree = sp.getString("fm_state_tree", "");
        String project = in.getStringExtra("fm_project");
        if (project == null) project = sp.getString("fm_state_project", "");
        highlight = in.getStringExtra("fm_highlight");
        if (highlight == null) {
            highlight = sp.getString("fm_state_highlight", "");
        }
        if (highlight == null) highlight = "";
        scrollToHighlight = !highlight.isEmpty();
        // Restore multi-select handed over from the drawer (extras
        // win; shared prefs are the fallback for process death).
        java.util.ArrayList<String> selExtra =
                in.getStringArrayListExtra("fm_selected");
        if (selExtra != null) {
            selected.addAll(selExtra);
            selectMode = in.getBooleanExtra("fm_select_mode", false)
                    && !selected.isEmpty();
        } else if (sp.getBoolean("fm_state_select_mode", false)) {
            String saved = sp.getString("fm_state_selected", "");
            if (saved != null) {
                for (String k : saved.split("\n")) {
                    if (!k.isEmpty()) selected.add(k);
                }
            }
            selectMode = !selected.isEmpty();
        }
        if (!selectMode) selected.clear();
        String ids = in.getStringExtra("fm_trail_ids");
        if (ids == null) ids = sp.getString("fm_state_trail_ids", "");
        String names = in.getStringExtra("fm_trail_names");
        if (names == null) names = sp.getString("fm_state_trail_names", "");
        String scrollKey = sp.getString("fm_state_scroll_key", "");
        if (scrollKey != null && !scrollKey.isEmpty()) {
            scrollByDir.put(scrollKey, sp.getInt("fm_state_scroll_y", 0));
        }
        if ("external".equals(mode) && tree != null && !tree.isEmpty()
                && hasPersistedAccess(this, Uri.parse(tree))) {
            external = true;
            treeUriStr = tree;
            projectName = project != null && !project.isEmpty() ? project
                    : treeDisplayName(this, Uri.parse(tree));
            trailIds.clear();
            trailNames.clear();
            trailIds.addAll(splitTrail(ids));
            trailNames.addAll(splitTrail(names));
            if (trailIds.isEmpty()) {
                trailIds.add(DocumentsContract.getTreeDocumentId(
                        Uri.parse(tree)));
                trailNames.add(projectName);
            }
            while (trailNames.size() < trailIds.size()) {
                trailNames.add(projectName);
            }
        } else {
            external = false;
            File start = path != null && !path.isEmpty()
                    ? new File(path) : null;
            // Current-tab highlight file wins: open in its folder
            // (incl. the private projects dir) and scroll to it.
            if (highlight != null && !highlight.isEmpty()) {
                File hlFile = new File(highlight);
                File hlParent = hlFile.getParentFile();
                if (hlFile.isFile() && hlParent != null
                        && hlParent.isDirectory()) {
                    start = hlParent;
                }
            }
            if (start != null && start.isFile()) {
                highlight = start.getAbsolutePath();
                start = start.getParentFile();
            }
            if (start == null || !start.isDirectory()) {
                String home = prefs.homeDir();
                if (home != null && new File(home).isDirectory()) {
                    start = new File(home);
                }
            }
            if (start == null || !start.isDirectory()) {
                start = new File(getFilesDir(), "projects");
            }
            if (!start.isDirectory()) {
                start = new File("/storage/emulated/0");
            }
            dir = start;
        }
    }

    private String currentDocId() {
        if (!trailIds.isEmpty()) return trailIds.get(trailIds.size() - 1);
        return DocumentsContract.getTreeDocumentId(Uri.parse(treeUriStr));
    }

    private String dirKey() {
        return external ? "ext:" + treeUriStr + ":" + currentDocId()
                : "int:" + dir.getAbsolutePath();
    }

    private String displayPath() {
        if (!external) return Io.displayPath(dir.getAbsolutePath());
        StringBuilder sb = new StringBuilder(
                projectName != null ? projectName : "外部文件夹");
        for (int i = 1; i < trailNames.size(); i++) {
            sb.append('/').append(trailNames.get(i));
        }
        return sb.toString();
    }

    private void saveScroll() {
        if (scrollView != null) {
            scrollByDir.put(dirKey(), scrollView.getScrollY());
        }
    }

    /** Write shared state + result extras after every navigation. */
    private void syncState() {
        // Callers saveScroll() before navigating; saving here would
        // stamp the old folder's scroll onto the new folder's key.
        int y = scrollByDir.containsKey(dirKey())
                ? scrollByDir.get(dirKey()) : 0;
        writeFmSelection(this, selectMode, selected);
        writeFmState(this, external,
                external ? "" : dir.getAbsolutePath(),
                external ? treeUriStr : "",
                external ? currentDocId() : "",
                external ? projectName : "", highlight,
                external ? joinTrail(trailIds) : "",
                external ? joinTrail(trailNames) : "", dirKey(), y);
        if (!resultLocked) {
            Intent out = new Intent();
            putStateExtras(out);
            setResult(RESULT_OK, out);
        }
    }

    private void putStateExtras(Intent out) {
        int y = scrollByDir.containsKey(dirKey())
                ? scrollByDir.get(dirKey()) : 0;
        out.putExtra("fm_mode", external ? "external" : "internal");
        out.putExtra("fm_path", external ? "" : dir.getAbsolutePath());
        out.putExtra("fm_tree", external ? treeUriStr : "");
        out.putExtra("fm_doc", external ? currentDocId() : "");
        out.putExtra("fm_project", external ? projectName : "");
        out.putExtra("fm_highlight", highlight);
        out.putExtra("fm_trail_ids", external ? joinTrail(trailIds) : "");
        out.putExtra("fm_trail_names",
                external ? joinTrail(trailNames) : "");
        out.putExtra("fm_scroll_key", dirKey());
        out.putExtra("fm_scroll_y", y);
        out.putExtra("fm_select_mode", selectMode && !selected.isEmpty());
        out.putStringArrayListExtra("fm_selected",
                new java.util.ArrayList<>(selected));
        if (reopenDrawer) out.putExtra("fm_reopen_drawer", true);
    }

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG); // same as status bar
        LinearLayout bar = Ui.row(this);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4),
                Ui.dp(this, 8), Ui.dp(this, 2));
        upBtn = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        upBtn.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        upBtn.setOnClickListener(v -> exitPage()); // top back exits page; .. goes up
        bar.addView(upBtn);
        titleView = Ui.text(this, "文件管理", 16, Ui.TEXT, true);
        titleView.setSingleLine(true);
        bar.addView(titleView, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView menuBtn = Ui.iconBtn(this, R.drawable.ic_dots, "菜单");
        menuBtn.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        menuBtn.setOnClickListener(this::fileMenu);
        bar.addView(menuBtn);
        root.addView(bar);
        // Accurate current path; tap to type a path and jump.
        pathView = Ui.text(this, "", 11.5f, Ui.MUTED, false);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setSingleLine(true);
        pathView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        pathView.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        pathView.setBackground(Ui.bg(Ui.TRACK, Ui.R_SELECT, this));
        pathView.setPadding(Ui.dp(this, 10), Ui.dp(this, 7),
                Ui.dp(this, 10), Ui.dp(this, 7));
        pathView.setMinHeight(Ui.dp(this, 44));
        pathView.setGravity(android.view.Gravity.CENTER_VERTICAL);
        pathView.setClickable(true);
        Ui.addRipple(pathView, 8);
        pathView.setContentDescription("当前路径，点击输入路径跳转");
        pathView.setOnClickListener(v -> promptPathJump());
        pathView.setOnLongClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(
                    android.content.ClipData.newPlainText("path", displayPath()));
            Ui.notice(this, "已复制路径");
            return true;
        });
        LinearLayout.LayoutParams pp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.setMarginStart(Ui.dp(this, 12));
        pp.setMarginEnd(Ui.dp(this, 12));
        pp.bottomMargin = Ui.dp(this, 8);
        root.addView(pathView, pp);
        root.addView(Ui.divider(this));
        scrollView = new ScrollView(this);
        scrollView.setOnScrollChangeListener(
                (v, x, y, ox, oy) -> maybeBuildMoreRows());
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setFillViewport(true);
        listBox = Ui.col(this);
        listBox.setPadding(Ui.dp(this, 4), Ui.dp(this, 2),
                Ui.dp(this, 4), Ui.dp(this, 16));
        scrollView.addView(listBox);
        root.addView(scrollView, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(Ui.divider(this));
        footerBox = Ui.col(this);
        root.addView(footerBox);
        Ui.safeBottom(root);
        setContentView(root);
    }

    private void refresh() {
        titleView.setText(selectMode ? "已选 " + selected.size()
                : showBookmarks ? "书签" : "文件管理");
        pathView.setText(showBookmarks ? "书签 · 点按打开，长按菜单"
                : displayPath());
        pathView.setContentDescription("当前路径 " + displayPath()
                + "，点击输入路径跳转");
        upBtn.setColorFilter(Ui.TEXT);
        // First entry always starts at the top; a scroll position
        // saved by an earlier session must not reopen the list
        // parked at the bottom. Within the session, returning to
        // a directory still restores its position.
        desiredScroll = firstRefresh && !scrollToHighlight ? 0
                : scrollByDir.containsKey(dirKey())
                        ? scrollByDir.get(dirKey()) : 0;
        firstRefresh = false;
        renderList();
        rebuildFooter();
        syncState();
    }

    private boolean matchesQuery(String name) {
        return matchesQuery(name, query.toLowerCase(Locale.ROOT));
    }

    private static boolean matchesQuery(String name, String lowerQuery) {
        return lowerQuery.isEmpty() || name.toLowerCase(Locale.ROOT)
                .contains(lowerQuery);
    }

    /** One scanned row: every stat/meta string is resolved during
     *  the background scan, so building the View is pure UI work. */
    private static final class FmRowData {
        final File file;        // internal rows
        final Doc doc;          // external rows
        final String name;
        final String sub;
        final boolean isDir;
        final String key;       // selection key + row tag
        final String hlKey;     // compared against highlight

        FmRowData(File file, Doc doc, String name, String sub,
                  boolean isDir, String key, String hlKey) {
            this.file = file;
            this.doc = doc;
            this.name = name;
            this.sub = sub;
            this.isDir = isDir;
            this.key = key;
            this.hlKey = hlKey;
        }
    }

    private static final class FmScan {
        final List<FmRowData> rows;
        final boolean showAuth;
        final String upSub;     // null = no ".." row

        FmScan(List<FmRowData> rows, boolean showAuth, String upSub) {
            this.rows = rows;
            this.showAuth = showAuth;
            this.upSub = upSub;
        }
    }

    private void renderList() {
        if (listBox == null) return;
        pendingRows = null;
        final int gen = ++renderGen;
        int keepY = desiredScroll >= 0 ? desiredScroll
                : scrollView != null ? scrollView.getScrollY() : 0;
        desiredScroll = -1;
        if (showBookmarks) {
            highlightRow = null;
            listBox.removeAllViews();
            renderBookmarks();
            postScrollRestore(gen, keepY);
            return;
        }
        // Scan off the UI thread (listFiles / SAF query, one stat
        // snapshot per child, subfolder child counts, sorting,
        // meta strings), then swap the list in one go and build
        // rows in batches. The old list stays visible until the
        // swap instead of freezing the UI on a big folder; a
        // newer render (navigation, search keystroke, selection)
        // supersedes this scan via the generation check.
        final boolean ext = external;
        final File scanDir = dir;
        final String tree = treeUriStr;
        final String docId = ext ? currentDocId() : null;
        final String q = query;
        final boolean selMode = selectMode;
        final int trailSize = trailIds.size();
        final boolean wantHighlight = scrollToHighlight;
        final String hl = highlight;
        Thread scanThread = new Thread(() -> {
            FmScan scan;
            try {
                scan = ext
                        ? scanExternal(tree, docId, q, selMode, trailSize)
                        : scanInternal(scanDir, q, selMode, gen);
            } catch (Exception e) {
                scan = new FmScan(new ArrayList<>(), false, null);
            }
            if (scan == null) return; // superseded mid-scan
            final FmScan result = scan;
            runOnUiThread(() -> {
                if (gen != renderGen || isFinishing() || isDestroyed()) {
                    return;
                }
                applyScan(result, gen, keepY, q, wantHighlight, hl);
            });
        });
        scanThread.setDaemon(true);
        scanThread.start();
    }

    private void postScrollRestore(int gen, int keepY) {
        // Instant restore, never a smooth slide back to the top.
        scrollView.post(() -> {
            if (gen != renderGen) return;
            if (scrollToHighlight && highlightRow != null) {
                scrollToHighlight = false;
                scrollView.scrollTo(0, Math.max(0,
                        highlightRow.getTop() - Ui.dp(this, 72)));
            } else {
                scrollView.scrollTo(0, keepY);
            }
            saveScroll();
        });
    }

    /** Swap in a finished scan: header rows + first row batch
     *  synchronously (small folders render exactly as before),
     *  the rest one batch per frame. */
    private void applyScan(FmScan scan, int gen, int keepY, String q,
                           boolean wantHighlight, String hl) {
        lastRows = scan.rows;
        highlightRow = null;
        listBox.removeAllViews();
        if (scan.showAuth) {
            addRow(fmRow(this, "授权「所有文件访问」显示全部文件",
                    "未授权时系统会隐藏 .py 等文件", false, false, null,
                    this::requestAllFilesAccess, null), false);
        }
        if (scan.upSub != null) {
            addRow(fmRow(this, "..", scan.upSub,
                    true, false, null, this::goUpOrExit, null), false);
        }
        if (scan.rows.isEmpty()) {
            listBox.addView(Ui.emptyState(this, R.drawable.ic_folder,
                    q.isEmpty() ? "无法读取或文件夹是空的（无权限时系统会隐藏文件，请授权所有文件访问）"
                            : "当前目录没有匹配「" + q + "」的文件",
                    q.isEmpty() ? "点右上角菜单新建文件"
                            : "搜索只查当前目录，不含子文件夹"));
            postScrollRestore(gen, keepY);
            return;
        }
        // The first batch must cover the restored scroll position
        // (or the highlighted row), otherwise scrollTo would
        // clamp against a still-short list. Rows are at least
        // 50dp tall, so keepY/50dp overestimates the count.
        int first = ROW_BATCH_FIRST;
        if (wantHighlight) {
            for (int i = 0; i < scan.rows.size(); i++) {
                if (scan.rows.get(i).hlKey.equals(hl)) {
                    first = Math.max(first, i + 24);
                    break;
                }
            }
        } else if (keepY > 0) {
            first = Math.max(first,
                    keepY / Math.max(1, Ui.dp(this, 50)) + 24);
        }
        first = Math.min(first, scan.rows.size());
        buildRows(scan.rows, 0, first);
        postScrollRestore(gen, keepY);
        if (first < scan.rows.size()) {
            postRowBatch(scan.rows, first, gen);
        }
    }

    private void buildRows(List<FmRowData> rows, int from, int to) {
        for (int i = from; i < to; i++) {
            FmRowData r = rows.get(i);
            boolean hl = r.hlKey.equals(highlight);
            addRow(fmRow(this, r.name, r.sub, r.isDir, hl,
                    selectMode ? selected.contains(r.key) : null,
                    r.file != null
                            ? () -> onInternalClick(r.file)
                            : () -> onExternalClick(r.doc),
                    () -> onLongPress(r.key), r.file), hl, r.key);
        }
    }

    private void postRowBatch(List<FmRowData> rows, int from, int gen) {
        pendingRows = rows;
        pendingFrom = from;
        pendingGen = gen;
        // If the first batch does not fill the screen (short
        // rows / tall display), keep building until it does.
        listBox.post(this::maybeBuildMoreRows);
    }

    private void maybeBuildMoreRows() {
        if (pendingRows == null || pendingGen != renderGen
                || isFinishing() || isDestroyed()
                || scrollView == null || listBox == null) return;
        int viewport = scrollView.getHeight();
        if (viewport <= 0) return;
        int remaining = listBox.getHeight()
                - (scrollView.getScrollY() + viewport);
        if (remaining > viewport * 2) return;
        int to = Math.min(pendingRows.size(), pendingFrom + ROW_BATCH);
        buildRows(pendingRows, pendingFrom, to);
        pendingFrom = to;
        if (pendingFrom >= pendingRows.size()) {
            pendingRows = null;
        } else {
            // Still near the bottom after layout: build more.
            listBox.post(this::maybeBuildMoreRows);
        }
    }

    private void addRow(View row, boolean highlighted) {
        listBox.addView(row);
        if (highlighted) highlightRow = row;
        View line = Ui.divider(this);
        LinearLayout.LayoutParams lp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1,
                        Ui.dp(this, 1) / 2));
        lp.setMarginStart(Ui.dp(this, 52));
        line.setLayoutParams(lp);
        listBox.addView(line);
    }

    private void addRow(View row, boolean hl, String key) {
        row.setTag(key);
        addRow(row, hl);
    }

    /** Background scan of an internal folder. One stat snapshot
     *  per child (the old sort comparator re-statted isDirectory
     *  on every comparison, and each subfolder was re-listed on
     *  the UI thread just for its child count). Returns null
     *  when superseded mid-scan. */
    private FmScan scanInternal(File scanDir, String q,
                                boolean selMode, int gen) {
        boolean auth = needsAllFilesAccess(scanDir);
        // ".." at the top goes up (projects root -> internal
        // storage); at the storage root it stays, as 返回.
        // Same row as the drawer file manager.
        String upSub = null;
        if (!selMode && q.isEmpty()) {
            boolean atRoot = "/storage/emulated/0".equals(
                    scanDir.getAbsolutePath());
            upSub = atRoot ? "返回"
                    : isProjectsRoot(scanDir)
                            || isProjectsAncestor(scanDir)
                            ? "返回内部存储" : "返回上一级";
        }
        String lowerQ = q.toLowerCase(Locale.ROOT);
        File[] kids = scanDir.listFiles();
        List<FmRowData> rows = new ArrayList<>(
                kids == null ? 0 : kids.length);
        if (kids != null) {
            int seen = 0;
            for (File kid : kids) {
                if ((++seen & 63) == 0 && gen != renderGen) return null;
                String n = kid.getName();
                if (n.equals(".git") || n.equals("__pycache__")
                        || n.equals(".external")) continue;
                if (!matchesQuery(n, lowerQ)) continue;
                boolean isDir = kid.isDirectory();
                // fmMeta ignores size for folders and childCount
                // for files, so stat only what the row shows.
                String sub;
                if (isDir) {
                    String[] names = kid.list();
                    sub = fmMeta(kid.lastModified(), true, 0,
                            names != null ? names.length : -1);
                } else {
                    sub = fmMeta(kid.lastModified(), false,
                            kid.length(), -1);
                }
                String key = kid.getAbsolutePath();
                rows.add(new FmRowData(kid, null, n, sub, isDir,
                        key, key));
            }
        }
        rows.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return new FmScan(rows, auth, upSub);
    }

    /** Background scan of a SAF folder (the provider query used
     *  to block the UI thread). */
    private FmScan scanExternal(String tree, String docId, String q,
                                boolean selMode, int trailSize) {
        String upSub = !selMode && q.isEmpty()
                ? trailSize > 1 ? "返回上一级" : "返回" : null;
        List<Doc> docs = listChildrenOf(this, Uri.parse(tree), docId);
        docs.sort((a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        String lowerQ = q.toLowerCase(Locale.ROOT);
        List<FmRowData> rows = new ArrayList<>(docs.size());
        for (Doc d : docs) {
            if (d.name.equals(".git") || d.name.equals("__pycache__")) {
                continue;
            }
            if (!matchesQuery(d.name, lowerQ)) continue;
            rows.add(new FmRowData(null, d, d.name,
                    fmMeta(d.lastModified, d.isDir, d.size, -1),
                    d.isDir, d.documentId, d.uri.toString()));
        }
        return new FmScan(rows, false, upSub);
    }

    private void onInternalClick(File kid) {
        if (selectMode) {
            toggleSelected(kid.getAbsolutePath());
            return;
        }
        if (kid.isDirectory()) {
            enterInternal(kid);
        } else if (isZipName(kid.getName())) {
            highlight = kid.getAbsolutePath();
            renderList();
            promptUnzipInternal(Arrays.asList(kid));
        } else {
            saveScroll();
            highlight = kid.getAbsolutePath();
            syncState();
            Intent out = new Intent();
            putStateExtras(out);
            out.putExtra("action", "openProjectPath");
            out.putExtra("path", kid.getAbsolutePath());
            File parent = kid.getParentFile();
            out.putExtra("projectDir",
                    parent != null ? parent.getAbsolutePath() : "");
            resultLocked = true;
            setResult(RESULT_OK, out);
            finish();
        }
    }

    private void onExternalClick(Doc d) {
        if (selectMode) {
            toggleSelected(d.documentId);
            return;
        }
        if (d.isDir) {
            saveScroll();
            trailIds.add(d.documentId);
            trailNames.add(d.name);
            query = "";
            highlight = "";
            clearSelection();
            refresh();
        } else if (isZipName(d.name)) {
            highlight = d.uri.toString();
            renderList();
            promptUnzipExternal(Arrays.asList(d));
        } else {
            saveScroll();
            highlight = d.uri.toString();
            syncState();
            Intent out = new Intent();
            putStateExtras(out);
            out.putExtra("action", "openProjectFile");
            out.putExtra("treeUri", treeUriStr);
            out.putExtra("uri", d.uri.toString());
            out.putExtra("name", d.name);
            out.putExtra("projectName", projectName);
            resultLocked = true;
            setResult(RESULT_OK, out);
            finish();
        }
    }


    private static String canonPath(File f) {
        try { return f.getCanonicalPath(); }
        catch (Exception e) { return f.getAbsolutePath(); }
    }

    /** App-private projects root (/data/user/0/<pkg>/files/projects):
     *  reachable, but its plumbing ancestors are not levels. */
    private boolean isProjectsRoot(File f) {
        return f != null && canonPath(f).equals(
                canonPath(prefs.projectsDir()));
    }

    private boolean isProjectsAncestor(File f) {
        if (f == null) return false;
        return canonPath(prefs.projectsDir()).startsWith(
                canonPath(f) + File.separator);
    }

    /** File manager must not leave /storage/emulated/0 upward
     *  (Yue), except the app-private projects dir which is
     *  reachable; ancestors of either root clamp back to
     *  /storage/emulated/0. */
    private File clampStorageRoot(File target) {
        if (target == null) return new File("/storage/emulated/0");
        String path = target.getAbsolutePath();
        if ("/storage".equals(path) || "/storage/emulated".equals(path)
                || "/".equals(path) || isProjectsAncestor(target)) {
            return new File("/storage/emulated/0");
        }
        return target;
    }

    private void enterInternal(File target) {
        target = clampStorageRoot(target);
        saveScroll();
        external = false;
        dir = target;
        query = "";
        highlight = "";
        showBookmarks = false;
        clearSelection();
        refresh();
    }

    private void enterExternal(String tree, String project, String docId,
                               String name) {
        if (!hasPersistedAccess(this, Uri.parse(tree))) {
            Ui.notice(this, "文件夹授权已失效，请在书签菜单重新选择文件夹");
            return;
        }
        saveScroll();
        external = true;
        treeUriStr = tree;
        projectName = project != null && !project.isEmpty() ? project
                : treeDisplayName(this, Uri.parse(tree));
        trailIds.clear();
        trailNames.clear();
        String rootId = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        trailIds.add(rootId);
        trailNames.add(projectName);
        if (docId != null && !docId.isEmpty() && !docId.equals(rootId)) {
            trailIds.add(docId);
            trailNames.add(name != null && !name.isEmpty() ? name
                    : projectName);
        }
        query = "";
        highlight = "";
        showBookmarks = false;
        clearSelection();
        prefs.addExternalProject(projectName, tree);
        refresh();
    }

    /** Top-bar back exits the page outright (.. row goes up). */
    private void exitPage() {
        saveScroll();
        syncState();
        finish();
    }

    private void goUpOrExit() {
        if (selectMode) {
            clearSelection();
            refresh();
            return;
        }
        if (showBookmarks) {
            showBookmarks = false;
            refresh();
            return;
        }
        if (external) {
            if (trailIds.size() > 1) {
                saveScroll();
                trailIds.remove(trailIds.size() - 1);
                trailNames.remove(trailNames.size() - 1);
                query = "";
                highlight = "";
                clearSelection();
                refresh();
                return;
            }
        } else if (!"/storage/emulated/0".equals(
                dir.getAbsolutePath())) {
            // From the private projects root (or a plumbing
            // ancestor of it) back goes straight to internal
            // storage, never through files/ -> <pkg>/ -> /data.
            if (isProjectsRoot(dir) || isProjectsAncestor(dir)) {
                enterInternal(new File("/storage/emulated/0"));
                return;
            }
            File parent = dir.getParentFile();
            if (parent != null) {
                enterInternal(parent);
                return;
            }
        }
        saveScroll();
        syncState();
        finish();
    }

    @Override
    public void onBackPressed() {
        goUpOrExit();
    }

    // ---------- Path jump (tap path bar, type, validate, highlight) ----------

    private void promptPathJump() {
        if (showBookmarks) {
            showBookmarks = false;
            refresh();
            return;
        }
        Ui.showInputDialog(this, "输入路径跳转",
                external ? "文件夹内相对路径，或内部存储绝对路径"
                        : "目录或文件完整路径",
                displayPath(), "跳转", value -> {
                    String raw = value != null ? value.trim() : "";
                    if (raw.isEmpty()) return;
                    if (raw.equals("~") || raw.startsWith("~/")) {
                        raw = "/storage/emulated/0" + raw.substring(1);
                    }
                    File asFile = new File(raw);
                    if (asFile.isDirectory()) {
                        enterInternal(asFile);
                        return;
                    }
                    if (asFile.isFile()) {
                        File parent = asFile.getParentFile();
                        if (parent != null) {
                            saveScroll();
                            external = false;
                            dir = parent;
                            query = "";
                            highlight = asFile.getAbsolutePath();
                            showBookmarks = false;
                            clearSelection();
                            scrollToHighlight = true;
                            refresh();
                            Ui.notice(this, "已定位 " + asFile.getName());
                            return;
                        }
                    }
                    if (!external && !raw.startsWith("/")) {
                        File rel = new File(dir, raw);
                        if (rel.isDirectory()) {
                            enterInternal(rel);
                            return;
                        }
                        if (rel.isFile()) {
                            File parent = rel.getParentFile();
                            saveScroll();
                            dir = parent != null ? parent : dir;
                            query = "";
                            highlight = rel.getAbsolutePath();
                            clearSelection();
                            scrollToHighlight = true;
                            refresh();
                            Ui.notice(this, "已定位 " + rel.getName());
                            return;
                        }
                    }
                    if (external && jumpExternalPath(raw)) return;
                    Ui.notice(this, "路径不存在：" + raw);
                });
    }

    /** Walk "a/b/c" (optionally project-prefixed) inside the tree. */
    private boolean jumpExternalPath(String raw) {
        String rel = raw;
        if (projectName != null && rel.startsWith(projectName + "/")) {
            rel = rel.substring(projectName.length() + 1);
        }
        if (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty() || rel.equals(projectName)) {
            enterExternal(treeUriStr, projectName, null, null);
            return true;
        }
        Uri tree = Uri.parse(treeUriStr);
        String parentId = DocumentsContract.getTreeDocumentId(tree);
        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(parentId);
        names.add(projectName);
        String[] parts = rel.split("/");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty() || part.equals(".")) continue;
            Doc found = null;
            for (Doc d : listChildrenOf(this, tree, parentId)) {
                if (d.name.equals(part)) { found = d; break; }
            }
            if (found == null) return false;
            boolean last = i == parts.length - 1;
            if (found.isDir) {
                ids.add(found.documentId);
                names.add(found.name);
                parentId = found.documentId;
                if (last) {
                    saveScroll();
                    trailIds.clear();
                    trailIds.addAll(ids);
                    trailNames.clear();
                    trailNames.addAll(names);
                    query = "";
                    highlight = "";
                    clearSelection();
                    refresh();
                    return true;
                }
            } else if (last) {
                saveScroll();
                trailIds.clear();
                trailIds.addAll(ids);
                trailNames.clear();
                trailNames.addAll(names);
                query = "";
                highlight = found.uri.toString();
                clearSelection();
                scrollToHighlight = true;
                refresh();
                Ui.notice(this, "已定位 " + found.name);
                return true;
            } else {
                return false;
            }
        }
        return false;
    }

    // ---------- Top menu: 新建文件 / 新建文件夹 / 加入书签 ----------

    private void fileMenu(View anchor) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_plus, "新建文件",
                () -> {
                    if (external) {
                        promptCreateExternal(currentDocId(), false);
                    } else {
                        promptCreateInternal(dir, false);
                    }
                }));
        items.add(new Ui.MenuItem(R.drawable.ic_folder_plus, "新建文件夹",
                () -> {
                    if (external) {
                        promptCreateExternal(currentDocId(), true);
                    } else {
                        promptCreateInternal(dir, true);
                    }
                }));
        items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                this::addCurrentBookmark));
        Ui.showMenu(this, anchor, null, items, false);
    }

    private void addCurrentBookmark() {
        if (external) {
            String name = trailNames.isEmpty() ? projectName
                    : trailNames.get(trailNames.size() - 1);
            boolean added = addExtBookmark(this, name, treeUriStr,
                    currentDocId(), projectName);
            Ui.notice(this, added ? "已加入书签" : "已在书签中");
        } else {
            String path = dir.getAbsolutePath();
            if (prefs.bookmarks().contains(path)) {
                Ui.notice(this, "已在书签中");
            } else {
                prefs.addBookmark(path);
                Ui.notice(this, "已加入书签");
            }
        }
    }

    // ---------- Bookmarks: menu first, manage list second ----------

    private void bookmarkMenu(View anchor) {
        List<Ui.MenuItem> items = new ArrayList<>();
        if (showBookmarks) {
            items.add(new Ui.MenuItem(R.drawable.ic_folder, "返回文件管理",
                    () -> {
                        showBookmarks = false;
                        refresh();
                    }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_folder, "内部存储",
                "/storage/emulated/0",
                () -> enterInternal(new File("/storage/emulated/0"))));
        File download = new File("/storage/emulated/0/Download");
        if (download.isDirectory()) {
            items.add(new Ui.MenuItem(R.drawable.ic_download, "Download",
                    "内部存储 / Download",
                    () -> enterInternal(download)));
        }
        File projects = new File(getFilesDir(), "projects");
        items.add(new Ui.MenuItem(R.drawable.ic_folder, "项目目录",
                "App 私有目录", () -> {
                    if (!projects.exists()) projects.mkdirs();
                    enterInternal(projects);
                }));
        for (Prefs.ExternalProject e : prefs.externalProjects()) {
            items.add(new Ui.MenuItem(R.drawable.ic_folder, e.name,
                    "外部文件夹", () -> enterExternal(e.treeUri, e.name,
                            null, null)));
        }
        for (ExtBookmark b : extBookmarks(this)) {
            items.add(new Ui.MenuItem(R.drawable.ic_star, b.name,
                    "书签 · " + (b.project != null ? b.project : ""),
                    () -> enterExternal(b.treeUri, b.project, b.docId,
                            b.name)));
        }
        int shown = 0;
        for (String mark : prefs.bookmarks()) {
            if (shown++ >= 20) break;
            File f = new File(mark);
            items.add(new Ui.MenuItem(R.drawable.ic_star, f.getName(),
                    mark, () -> {
                        if (f.isDirectory()) enterInternal(f);
                        else Ui.notice(this, "路径不存在：" + mark);
                    }));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_edit, "管理书签…",
                () -> {
                    showBookmarks = true;
                    clearSelection();
                    refresh();
                }));
        items.add(new Ui.MenuItem(R.drawable.ic_open, "系统选择文件",
                this::pickFile));
        items.add(new Ui.MenuItem(R.drawable.ic_plus, "选择文件夹授权",
                "打开文件夹，其子文件即项目", this::pickTree));
        Ui.showMenu(this, anchor, "书签", items, false);
    }

    private void renderBookmarks() {
        TextView common = Ui.sectionTitle(this, "常用路径");
        listBox.addView(common);
        String[][] rows = {
                {"内部存储", "/storage/emulated/0"},
                {"Download", "/storage/emulated/0/Download"},
                {"项目目录", new File(getFilesDir(), "projects")
                        .getAbsolutePath()},
        };
        for (String[] row : rows) {
            if (!matchesQuery(row[0]) && !matchesQuery(row[1])) continue;
            File f = new File(row[1]);
            if (!f.isDirectory()) continue;
            addRow(fmRow(this, row[0], row[1], true, false, null,
                    () -> enterInternal(f),
                    () -> bookmarkRowMenu(row[0], row[1], null, null)),
                    false);
        }
        List<Prefs.ExternalProject> externals = prefs.externalProjects();
        if (!externals.isEmpty()) {
            listBox.addView(Ui.sectionTitle(this, "外部文件夹"));
            for (Prefs.ExternalProject e : externals) {
                if (!matchesQuery(e.name)) continue;
                addRow(fmRow(this, e.name, "外部文件夹 · 长按菜单", true,
                        false, null,
                        () -> enterExternal(e.treeUri, e.name, null, null),
                        () -> Ui.showMenu(this, null, e.name, Arrays.asList(
                                new Ui.MenuItem(R.drawable.ic_open, "打开",
                                        () -> enterExternal(e.treeUri,
                                                e.name, null, null)),
                                new Ui.MenuItem(R.drawable.ic_trash,
                                        "移除记录", true, () -> {
                                            prefs.removeExternalProject(
                                                    e.treeUri);
                                            renderList();
                                        })), false)), false);
            }
        }
        listBox.addView(Ui.sectionTitle(this, "我的书签"));
        List<ExtBookmark> extMarks = extBookmarks(this);
        List<String> marks = prefs.bookmarks();
        if (extMarks.isEmpty() && marks.isEmpty()) {
            TextView empty = Ui.text(this,
                    "暂无书签，点右上角菜单「加入书签」", 12, Ui.MUTED, false);
            empty.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                    Ui.dp(this, 10), Ui.dp(this, 6));
            listBox.addView(empty);
        }
        for (ExtBookmark b : extMarks) {
            if (!matchesQuery(b.name)) continue;
            addRow(fmRow(this, b.name,
                    "外部文件夹 · " + (b.project != null ? b.project : ""),
                    true, false, null,
                    () -> enterExternal(b.treeUri, b.project, b.docId,
                            b.name),
                    () -> Ui.showMenu(this, null, b.name, Arrays.asList(
                            new Ui.MenuItem(R.drawable.ic_open, "打开",
                                    () -> enterExternal(b.treeUri,
                                            b.project, b.docId, b.name)),
                            new Ui.MenuItem(R.drawable.ic_trash, "删除书签",
                                    true, () -> {
                                        removeExtBookmark(this, b.treeUri,
                                                b.docId);
                                        Ui.notice(this, "已删除书签");
                                        renderList();
                                    })), false)), false);
        }
        for (String mark : marks) {
            if (!matchesQuery(mark)) continue;
            File f = new File(mark);
            addRow(fmRow(this, f.getName(), mark, true, false, null,
                    () -> {
                        if (f.isDirectory()) enterInternal(f);
                        else Ui.notice(this, "路径不存在：" + mark);
                    },
                    () -> bookmarkRowMenu(f.getName(), mark, mark, null)),
                    false);
        }
    }

    private void bookmarkRowMenu(String label, String path,
                                 String removablePath, Runnable unused) {
        List<Ui.MenuItem> items = new ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_open, "打开", () -> {
            File f = new File(path);
            if (f.isDirectory()) enterInternal(f);
            else Ui.notice(this, "路径不存在：" + path);
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制路径",
                () -> copyText(path)));
        if (removablePath != null) {
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除书签",
                    true, () -> {
                        prefs.removeBookmark(removablePath);
                        Ui.notice(this, "已删除书签");
                        renderList();
                    }));
        }
        Ui.showMenu(this, null, label, items, false);
    }

    private void copyText(String text) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                        getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData
                    .newPlainText("path", text));
            Ui.notice(this, "已复制路径");
        }
    }

    // ---------- Footer: search (current dir only) / selection bar ----------

    private void rebuildFooter() {
        footerBox.removeAllViews();
        if (selectMode) {
            footerBox.addView(selectionBar());
            return;
        }
        LinearLayout footer = Ui.row(this);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 8), Ui.dp(this, 10));
        EditText search = new EditText(this);
        search.setHint("搜索当前目录");
        search.setText(query);
        search.setTextSize(13);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.FAINT);
        search.setSingleLine(true);
        search.setBackground(Ui.bgStroke(Ui.BG, Ui.BORDER, 10, this));
        search.setMinHeight(Ui.dp(this, 44));
        search.setPadding(Ui.dp(this, 12), Ui.dp(this, 8),
                Ui.dp(this, 12), Ui.dp(this, 8));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void afterTextChanged(
                    android.text.Editable s) {
                // Debounce: each keystroke used to launch a full
                // directory/SAF rescan immediately.
                String next = s.toString().trim();
                searchHandler.removeCallbacks(searchTask);
                searchTask = () -> {
                    if (!next.equals(query)) {
                        query = next;
                        renderList();
                    }
                };
                searchHandler.postDelayed(searchTask, 150);
            }
        });
        footer.addView(search, Ui.lp(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (hasClipboard()) {
            ImageView paste = Ui.iconBtn(this, R.drawable.ic_paste,
                    "粘贴到当前目录");
            paste.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            paste.setOnClickListener(v -> pasteHere());
            footer.addView(paste);
        }
        ImageView star = Ui.iconBtn(this, R.drawable.ic_bookmark, "书签菜单");
        star.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        star.setColorFilter(showBookmarks ? Ui.BLUE : Ui.MUTED);
        star.setOnClickListener(this::bookmarkMenu);
        footer.addView(star);
        footerBox.addView(footer);
    }

    private boolean hasClipboard() {
        if (external) {
            return clipDocs != null && !clipDocs.isEmpty()
                    && treeUriStr != null && treeUriStr.equals(clipDocsTree);
        }
        return !readFmClipboard(this).isEmpty();
    }

    private View selectionBar() {
        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPaddingRelative(Ui.dp(this, 12), Ui.dp(this, 6),
                Ui.dp(this, 6), Ui.dp(this, 18));
        TextView count = Ui.text(this, "已选 " + selected.size(), 13,
                Ui.TEXT, true);
        count.setSingleLine(true);
        count.setMinWidth(Ui.dp(this, 52));
        bar.addView(count, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // Weight columns, not fixed 48dp x6: at 320dp the count
        // was left 14dp and wrapped one character per line.
        bar.addView(selIcon(R.drawable.ic_select_all, "全选", this::selectAllVisible),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(selIcon(R.drawable.ic_invert, "反选", this::invertVisible),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(selIcon(R.drawable.ic_archive, "压缩", this::compressSelected),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(selIcon(R.drawable.ic_unarchive, "解压", this::unzipSelected),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(selIconView(R.drawable.ic_dots, "更多", this::selectionMoreMenu),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(selIcon(R.drawable.ic_close, "取消", () -> {
            clearSelection();
            refresh();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return bar;
    }

    private View selIconView(int icon, String desc,
                             java.util.function.Consumer<View> action) {
        View[] ref = new View[1];
        View v = selIcon(icon, desc, () -> action.accept(ref[0]));
        ref[0] = v;
        return v;
    }

    private View selIcon(int icon, String desc, Runnable action) {
        // Icon + small label: bare icons were unreadable (Yue).
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        col.setMinimumWidth(Ui.dp(this, 40));
        col.setMinimumHeight(Ui.dp(this, 48));
        col.setContentDescription(desc);
        ImageView b = Ui.iconBtn(this, icon, desc);
        // iconBtn pads 11dp for 44dp targets; at 24dp that
        // squeezes the glyph to nothing (Yue screenshot).
        int ip = Ui.dp(this, 2);
        b.setPadding(ip, ip, ip, ip);
        b.setLayoutParams(Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24)));
        col.addView(b);
        TextView label = Ui.text(this, desc, 11, Ui.MUTED, false);
        label.setGravity(Gravity.CENTER);
        col.addView(label);
        col.setClickable(true);
        Ui.addRipple(col, 8);
        Ui.pressable(col);
        col.setOnClickListener(v -> action.run());
        return col;
    }

    private void invertVisible() {
        if (lastRows != null) {
            for (FmRowData r : lastRows) {
                if (!selected.remove(r.key)) selected.add(r.key);
            }
        }
        selectMode = !selected.isEmpty();
        refreshSelectionInPlace();
        rebuildFooter();
        titleView.setText(selectMode ? "已选 " + selected.size() : "文件管理");
        syncState();
    }

    private void refreshSelectionInPlace() {
        if (!selectMode || lastRows == null || listBox == null) {
            renderList();
            return;
        }
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View row = listBox.getChildAt(i);
            Object tag = row.getTag();
            if (tag instanceof String) {
                updateFmRowSelection(row, selected.contains(tag));
            }
        }
    }

    private TextView selBtn(String label, Runnable action) {
        TextView b = Ui.text(this, label, 13, Ui.BLUE_DARK, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(this, 9), Ui.dp(this, 9),
                Ui.dp(this, 9), Ui.dp(this, 9));
        b.setMinHeight(Ui.dp(this, 44));
        b.setMinWidth(Ui.dp(this, 44));
        b.setClickable(true);
        Ui.addRipple(b, 8);
        Ui.pressable(b);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void clearSelection() {
        selectMode = false;
        selected.clear();
    }

    private void onLongPress(String key) {
        if (showBookmarks) return;
        if (!selectMode) {
            selectMode = true;
            selected.clear();
            selected.add(key);
        } else if (!selected.remove(key)) {
            selected.add(key);
        }
        if (selected.isEmpty()) selectMode = false;
        renderList();
        rebuildFooter();
        titleView.setText(selectMode ? "已选 " + selected.size() : "文件管理");
        syncState();
    }

    private void toggleSelected(String key) {
        if (!selected.remove(key)) selected.add(key);
        if (selected.isEmpty()) {
            selectMode = false;
            renderList();
        } else {
            for (int i = 0; i < listBox.getChildCount(); i++) {
                View row = listBox.getChildAt(i);
                if (key.equals(row.getTag())) {
                    updateFmRowSelection(row, selected.contains(key));
                    break;
                }
            }
        }
        rebuildFooter();
        titleView.setText(selectMode ? "已选 " + selected.size() : "文件管理");
        syncState();
    }

    private void selectAllVisible() {
        selected.clear();
        if (lastRows != null) {
            for (FmRowData r : lastRows) selected.add(r.key);
        }
        selectMode = !selected.isEmpty();
        refreshSelectionInPlace();
        rebuildFooter();
        titleView.setText(selectMode ? "已选 " + selected.size() : "文件管理");
        syncState();
    }

    private List<File> selectedFiles() {
        List<File> out = new ArrayList<>();
        for (String p : selected) {
            File f = new File(p);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    private List<Doc> selectedDocs() {
        List<Doc> out = new ArrayList<>();
        for (Doc d : listChildrenOf(this, Uri.parse(treeUriStr),
                currentDocId())) {
            if (selected.contains(d.documentId)) out.add(d);
        }
        return out;
    }

    // ---------- Selection actions: compress / unzip / more ----------

    private void compressSelected() {
        if (external) {
            List<Doc> docs = selectedDocs();
            if (docs.isEmpty()) { Ui.notice(this, "先选择文件"); return; }
            String def = docs.size() == 1
                    ? zipBaseName(docs.get(0).name) + ".zip" : "压缩包.zip";
            Ui.showInputDialog(this, "压缩为", "压缩包文件名", def, "压缩",
                    value -> {
                        String name = Io.sanitizeName(
                                value != null ? value.trim() : "", def);
                        if (!isZipName(name)) name += ".zip";
                        final String zipName = name;
                        final String parentId = currentDocId();
                        final String tree = treeUriStr;
                        Ui.notice(this, "正在压缩…");
                        new Thread(() -> {
                            try {
                                zipExternal(this, Uri.parse(tree), docs,
                                        parentId, zipName);
                                runOnUiThread(() -> {
                                    clearSelection();
                                    refresh();
                                    Ui.notice(this, "已压缩为 " + zipName);
                                });
                            } catch (Exception e) {
                                runOnUiThread(() -> Ui.notice(this,
                                        "压缩失败：" + e.getMessage()));
                            }
                        }).start();
                    });
            return;
        }
        List<File> files = selectedFiles();
        if (files.isEmpty()) { Ui.notice(this, "先选择文件"); return; }
        String def = files.size() == 1
                ? zipBaseName(files.get(0).getName()) + ".zip" : "压缩包.zip";
        Ui.showInputDialog(this, "压缩为", "压缩包文件名", def, "压缩",
                value -> {
                    String name = Io.sanitizeName(
                            value != null ? value.trim() : "", def);
                    if (!isZipName(name)) name += ".zip";
                    File dest = uniqueChild(dir, name);
                    Ui.notice(this, "正在压缩…");
                    new Thread(() -> {
                        try {
                            int n = zipFiles(files, dest);
                            runOnUiThread(() -> {
                                clearSelection();
                                highlight = dest.getAbsolutePath();
                                refresh();
                                Ui.notice(this, "已压缩 " + n + " 项为 "
                                        + dest.getName());
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> Ui.notice(this,
                                    "压缩失败：" + e.getMessage()));
                        }
                    }).start();
                });
    }

    private void unzipSelected() {
        if (external) {
            List<Doc> zips = new ArrayList<>();
            for (Doc d : selectedDocs()) {
                if (!d.isDir && isZipName(d.name)) zips.add(d);
            }
            if (zips.isEmpty()) {
                Ui.notice(this, "先选择 .zip 压缩包");
                return;
            }
            promptUnzipExternal(zips);
        } else {
            List<File> zips = new ArrayList<>();
            for (File f : selectedFiles()) {
                if (f.isFile() && isZipName(f.getName())) zips.add(f);
            }
            if (zips.isEmpty()) {
                Ui.notice(this, "先选择 .zip 压缩包");
                return;
            }
            promptUnzipInternal(zips);
        }
    }

    private void promptUnzipInternal(List<File> zips) {
        String label = zips.size() == 1 ? zips.get(0).getName()
                : zips.size() + " 个压缩包";
        Ui.showDialog(this, "解压 " + label,
                "解压到当前目录，或每个压缩包一个同名文件夹。同名文件不覆盖，自动改名。",
                null, new String[]{"取消", "当前目录", "同名文件夹"}, null,
                new Ui.DialogButton[]{null,
                        () -> runUnzipInternal(zips, false),
                        () -> runUnzipInternal(zips, true)});
    }

    private void runUnzipInternal(List<File> zips, boolean toFolder) {
        Ui.notice(this, "正在解压…");
        File destBase = dir;
        new Thread(() -> {
            try {
                int total = 0;
                File firstDest = null;
                for (File zip : zips) {
                    File dest = toFolder
                            ? uniqueChild(destBase, zipBaseName(zip.getName()))
                            : destBase;
                    if (firstDest == null) firstDest = dest;
                    total += unzipFile(zip, dest);
                }
                final int done = total;
                final File hl = toFolder ? firstDest : null;
                runOnUiThread(() -> {
                    clearSelection();
                    if (hl != null) highlight = hl.getAbsolutePath();
                    refresh();
                    Ui.notice(this, "已解压 " + done + " 个文件");
                });
            } catch (Exception e) {
                runOnUiThread(() -> Ui.notice(this,
                        "解压失败：" + e.getMessage()));
            }
        }).start();
    }

    private void promptUnzipExternal(List<Doc> zips) {
        String label = zips.size() == 1 ? zips.get(0).name
                : zips.size() + " 个压缩包";
        Ui.showDialog(this, "解压 " + label,
                "解压到当前目录，或每个压缩包一个同名文件夹。",
                null, new String[]{"取消", "当前目录", "同名文件夹"}, null,
                new Ui.DialogButton[]{null,
                        () -> runUnzipExternal(zips, false),
                        () -> runUnzipExternal(zips, true)});
    }

    private void runUnzipExternal(List<Doc> zips, boolean toFolder) {
        Ui.notice(this, "正在解压…");
        final String parentId = currentDocId();
        final String tree = treeUriStr;
        new Thread(() -> {
            try {
                int total = 0;
                for (Doc zip : zips) {
                    total += unzipExternal(this, Uri.parse(tree), zip,
                            parentId,
                            toFolder ? zipBaseName(zip.name) : null);
                }
                final int done = total;
                runOnUiThread(() -> {
                    clearSelection();
                    refresh();
                    Ui.notice(this, "已解压 " + done + " 个文件");
                });
            } catch (Exception e) {
                runOnUiThread(() -> Ui.notice(this,
                        "解压失败：" + e.getMessage()));
            }
        }).start();
    }

    private void selectionMoreMenu(View anchor) {
        if (external) {
            List<Doc> docs = selectedDocs();
            if (docs.isEmpty()) return;
            List<Ui.MenuItem> items = new ArrayList<>();
            if (docs.size() == 1) {
                Doc d = docs.get(0);
                items.add(new Ui.MenuItem(
                        d.isDir ? R.drawable.ic_folder : R.drawable.ic_open,
                        d.isDir ? "进入文件夹" : "打开", () -> {
                            clearSelection();
                            onExternalClick(d);
                        }));
                if (d.isDir) {
                    items.add(new Ui.MenuItem(R.drawable.ic_plus,
                            "在此新建文件",
                            () -> promptCreateExternal(d.documentId, false)));
                    items.add(new Ui.MenuItem(R.drawable.ic_folder_plus,
                            "在此新建文件夹",
                            () -> promptCreateExternal(d.documentId, true)));
                    items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                            () -> {
                                boolean added = addExtBookmark(this, d.name,
                                        treeUriStr, d.documentId, projectName);
                                Ui.notice(this,
                                        added ? "已加入书签" : "已在书签中");
                            }));
                    if (hasClipboard()) {
                        items.add(new Ui.MenuItem(R.drawable.ic_paste,
                                "粘贴到此", () -> pasteExternal(d.documentId)));
                    }
                }
                items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                        () -> promptRenameExternal(d)));
            }
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制", () -> {
                clipDocs = docs;
                clipDocsCut = false;
                clipDocsTree = treeUriStr;
                clearSelection();
                refresh();
                Ui.notice(this, "已复制 " + docs.size() + " 项");
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_cut, "剪切", () -> {
                clipDocs = docs;
                clipDocsCut = true;
                clipDocsTree = treeUriStr;
                clearSelection();
                refresh();
                Ui.notice(this, "已剪切 " + docs.size() + " 项");
            }));
            items.add(new Ui.MenuItem(R.drawable.ic_archive, "压缩",
                    this::compressSelected));
            items.add(new Ui.MenuItem(R.drawable.ic_unarchive, "解压",
                    this::unzipSelected));
            items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true,
                    () -> confirmDeleteExternal(docs)));
            Ui.showMenu(this, anchor,
                    docs.size() == 1 ? docs.get(0).name
                            : "已选 " + docs.size() + " 项", items, false);
            return;
        }
        List<File> files = selectedFiles();
        if (files.isEmpty()) return;
        List<Ui.MenuItem> items = new ArrayList<>();
        if (files.size() == 1) {
            File f = files.get(0);
            items.add(new Ui.MenuItem(
                    f.isDirectory() ? R.drawable.ic_folder
                            : R.drawable.ic_open,
                    f.isDirectory() ? "进入文件夹" : "打开", () -> {
                        clearSelection();
                        onInternalClick(f);
                    }));
            if (f.isDirectory()) {
                items.add(new Ui.MenuItem(R.drawable.ic_plus, "在此新建文件",
                        () -> promptCreateInternal(f, false)));
                items.add(new Ui.MenuItem(R.drawable.ic_folder_plus,
                        "在此新建文件夹",
                        () -> promptCreateInternal(f, true)));
                items.add(new Ui.MenuItem(R.drawable.ic_bookmark, "加入书签",
                        () -> {
                            String p = f.getAbsolutePath();
                            if (prefs.bookmarks().contains(p)) {
                                Ui.notice(this, "已在书签中");
                            } else {
                                prefs.addBookmark(p);
                                Ui.notice(this, "已加入书签");
                            }
                        }));
                if (hasClipboard()) {
                    items.add(new Ui.MenuItem(R.drawable.ic_paste, "粘贴到此",
                            () -> pasteInternal(f)));
                }
            }
            items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制路径",
                    () -> copyText(f.getAbsolutePath())));
            items.add(new Ui.MenuItem(R.drawable.ic_edit, "重命名",
                    () -> promptRenameInternal(f)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "复制", () -> {
            writeFmClipboard(this, files, false);
            clearSelection();
            refresh();
            Ui.notice(this, "已复制 " + files.size() + " 项");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_cut, "剪切", () -> {
            writeFmClipboard(this, files, true);
            clearSelection();
            refresh();
            Ui.notice(this, "已剪切 " + files.size() + " 项");
        }));
        items.add(new Ui.MenuItem(R.drawable.ic_archive, "压缩",
                this::compressSelected));
        items.add(new Ui.MenuItem(R.drawable.ic_unarchive, "解压",
                this::unzipSelected));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "删除", true,
                () -> confirmDeleteInternal(files)));
        Ui.showMenu(this, anchor,
                files.size() == 1 ? files.get(0).getName()
                        : "已选 " + files.size() + " 项", items, false);
    }

    private void confirmDeleteInternal(List<File> files) {
        Ui.showDialog(this, "删除 " + files.size() + " 项？",
                "文件和文件夹及里面全部内容都会删除，不可恢复。",
                null, new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    // Big folders deleted on the UI thread froze
                    // the page (ANR); compress/paste already run
                    // in background, delete now does too.
                    Ui.notice(this, "正在删除…");
                    new Thread(() -> {
                        boolean ok = true;
                        for (File f : files) {
                            if (!Io.deleteRecursive(f)) ok = false;
                            prefs.removeRecent(f.getAbsolutePath());
                        }
                        final boolean done = ok;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            clearSelection();
                            refresh();
                            Ui.notice(this, done ? "已删除" : "部分删除失败");
                        });
                    }).start();
                }});
    }

    private void confirmDeleteExternal(List<Doc> docs) {
        Ui.showDialog(this, "删除 " + docs.size() + " 项？",
                "文件和文件夹及里面全部内容都会删除，不可恢复。",
                null, new String[]{"取消", "删除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    Ui.notice(this, "正在删除…");
                    new Thread(() -> {
                        boolean ok = true;
                        for (Doc d : docs) {
                            try {
                                if (!DocumentsContract.deleteDocument(
                                        getContentResolver(), d.uri)) ok = false;
                            } catch (Exception e) {
                                ok = false;
                            }
                        }
                        final boolean done = ok;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            clearSelection();
                            refresh();
                            Ui.notice(this, done ? "已删除" : "部分删除失败");
                        });
                    }).start();
                }});
    }

    // ---------- Create / rename / paste ----------

    private void promptCreateInternal(File parent, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py（可带子目录/）",
                "", "创建", value -> {
                    String raw = value != null ? value.trim() : "";
                    if (raw.isEmpty()) return;
                    File target = parent;
                    for (String part : raw.split("/")) {
                        if (part.trim().isEmpty()) continue;
                        target = new File(target,
                                Io.sanitizeName(part, "file"));
                    }
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + target.getName());
                        return;
                    }
                    try {
                        if (folder) {
                            if (!target.mkdirs()) {
                                throw new IllegalStateException("创建失败");
                            }
                            clearSelection();
                            query = "";
                            if (parent.equals(dir)) {
                                highlight = target.getAbsolutePath();
                                refresh();
                            } else {
                                enterInternal(parent);
                                highlight = target.getAbsolutePath();
                                refresh();
                            }
                            Ui.notice(this, "已创建文件夹 " + target.getName());
                        } else {
                            Io.write(target, target.getName().endsWith(".py")
                                    ? "# " + target.getName() + "\n" : "");
                            File p = target.getParentFile();
                            if (p != null) dir = p;
                            external = false;
                            highlight = target.getAbsolutePath();
                            clearSelection();
                            saveScroll();
                            syncState();
                            Intent out = new Intent();
                            putStateExtras(out);
                            out.putExtra("action", "openProjectPath");
                            out.putExtra("path", target.getAbsolutePath());
                            out.putExtra("projectDir",
                                    p != null ? p.getAbsolutePath() : "");
                            resultLocked = true;
                            setResult(RESULT_OK, out);
                            finish();
                        }
                    } catch (Exception e) {
                        Ui.notice(this, "创建失败：" + e.getMessage());
                    }
                });
    }

    private void promptCreateExternal(String parentDocId, boolean folder) {
        Ui.showInputDialog(this, folder ? "新建文件夹" : "新建文件",
                folder ? "文件夹名" : "文件名，如 helper.py",
                "", "创建", value -> {
                    String raw = value != null ? value.trim() : "";
                    if (raw.isEmpty() || raw.equals(".")
                            || raw.equals("..")) {
                        Ui.notice(this, "名字不合法");
                        return;
                    }
                    String name = Io.sanitizeName(raw, "helper.py");
                    try {
                        Uri parentUri = DocumentsContract
                                .buildDocumentUriUsingTree(
                                        Uri.parse(treeUriStr), parentDocId);
                        Uri created = DocumentsContract.createDocument(
                                getContentResolver(), parentUri,
                                folder ? DocumentsContract.Document
                                        .MIME_TYPE_DIR
                                        : mimeForName(name), name);
                        if (created == null) {
                            throw new IllegalStateException("创建失败");
                        }
                        if (folder) {
                            clearSelection();
                            refresh();
                            Ui.notice(this, "已创建文件夹 " + name);
                        } else {
                            highlight = created.toString();
                            clearSelection();
                            saveScroll();
                            syncState();
                            Intent out = new Intent();
                            putStateExtras(out);
                            out.putExtra("action", "openProjectFile");
                            out.putExtra("treeUri", treeUriStr);
                            out.putExtra("uri", created.toString());
                            out.putExtra("name", name);
                            out.putExtra("projectName", projectName);
                            resultLocked = true;
                            setResult(RESULT_OK, out);
                            finish();
                        }
                    } catch (Exception e) {
                        Ui.notice(this, "创建失败：" + e.getMessage());
                    }
                });
    }

    private void promptRenameInternal(File f) {
        Ui.showInputDialog(this, "重命名", "新名字", f.getName(), "重命名",
                value -> {
                    String name = Io.sanitizeName(
                            value != null ? value.trim() : "", f.getName());
                    if (name.equals(f.getName())) return;
                    File target = new File(f.getParentFile(), name);
                    if (target.exists()) {
                        Ui.notice(this, "已存在：" + name);
                        return;
                    }
                    if (!f.renameTo(target)) {
                        Ui.notice(this, "重命名失败");
                        return;
                    }
                    if (highlight.equals(f.getAbsolutePath())) {
                        highlight = target.getAbsolutePath();
                    }
                    clearSelection();
                    refresh();
                    Ui.notice(this, "已重命名为 " + name);
                });
    }

    private void promptRenameExternal(Doc d) {
        Ui.showInputDialog(this, "重命名", "新名字", d.name, "重命名",
                value -> {
                    String name = Io.sanitizeName(
                            value != null ? value.trim() : "", d.name);
                    if (name.equals(d.name)) return;
                    try {
                        Uri renamed = DocumentsContract.renameDocument(
                                getContentResolver(), d.uri, name);
                        if (renamed == null) {
                            Ui.notice(this, "重命名失败");
                            return;
                        }
                        clearSelection();
                        refresh();
                        Ui.notice(this, "已重命名为 " + name);
                    } catch (Exception e) {
                        Ui.notice(this, "重命名失败：" + e.getMessage());
                    }
                });
    }

    private void pasteHere() {
        if (external) pasteExternal(currentDocId());
        else pasteInternal(dir);
    }

    private void pasteInternal(File destDir) {
        List<File> sources = readFmClipboard(this);
        boolean cut = fmClipboardCut(this);
        if (sources.isEmpty()) {
            Ui.notice(this, "剪贴板是空的");
            return;
        }
        Ui.notice(this, "正在粘贴…");
        new Thread(() -> {
            try {
                File last = null;
                for (File src : sources) {
                    String srcCanon = src.getCanonicalPath();
                    String destCanon = destDir.getCanonicalPath();
                    if (src.isDirectory() && (destCanon.equals(srcCanon)
                            || destCanon.startsWith(
                                    srcCanon + File.separator))) {
                        throw new IllegalStateException(
                                "不能粘贴到自己或自己的子目录");
                    }
                    File target = uniqueChild(destDir, src.getName());
                    copyRecursive(src, target, new HashSet<>());
                    last = target;
                    if (cut && !Io.deleteRecursive(src)) {
                        throw new IllegalStateException(
                                "已复制，但原文件删除失败");
                    }
                }
                if (cut) writeFmClipboard(this, null, false);
                final File hl = last;
                runOnUiThread(() -> {
                    clearSelection();
                    if (hl != null && destDir.equals(dir)) {
                        highlight = hl.getAbsolutePath();
                    }
                    refresh();
                    Ui.notice(this, "已粘贴 " + sources.size() + " 项");
                });
            } catch (Exception e) {
                runOnUiThread(() -> Ui.notice(this,
                        "粘贴失败：" + e.getMessage()));
            }
        }).start();
    }

    private void copyRecursive(File src, File target,
                               Set<String> visitedDirs) throws Exception {
        if (src.isDirectory()) {
            if (!visitedDirs.add(src.getCanonicalPath())) {
                throw new IllegalStateException(
                        "文件夹含循环链接：" + src.getName());
            }
            if (!target.mkdirs() && !target.isDirectory()) {
                throw new IllegalStateException("创建文件夹失败");
            }
            File[] kids = src.listFiles();
            if (kids == null) {
                throw new IllegalStateException(
                        "无法读取文件夹：" + src.getName());
            }
            for (File kid : new ArrayList<>(Arrays.asList(kids))) {
                copyRecursive(kid, new File(target, kid.getName()),
                        visitedDirs);
            }
        } else {
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[65536];
                int len;
                while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
            }
        }
    }

    private void pasteExternal(String destDocId) {
        if (clipDocs == null || clipDocs.isEmpty()) return;
        List<Doc> sources = new ArrayList<>(clipDocs);
        boolean cut = clipDocsCut;
        String tree = treeUriStr;
        Ui.notice(this, "正在粘贴…");
        new Thread(() -> {
            try {
                for (Doc src : sources) {
                    if (src.isDir && (destDocId.equals(src.documentId)
                            || destDocId.startsWith(src.documentId + "/"))) {
                        throw new IllegalStateException(
                                "不能粘贴到自己或自己的子目录");
                    }
                    copyExternalDoc(src, destDocId, tree, new HashSet<>());
                    if (cut && !DocumentsContract.deleteDocument(
                            getContentResolver(), src.uri)) {
                        throw new IllegalStateException(
                                "已复制，但原文件删除失败");
                    }
                }
                if (cut) {
                    clipDocs = null;
                    clipDocsCut = false;
                }
                runOnUiThread(() -> {
                    clearSelection();
                    refresh();
                    Ui.notice(this, "已粘贴 " + sources.size() + " 项");
                });
            } catch (Exception e) {
                runOnUiThread(() -> Ui.notice(this,
                        "粘贴失败：" + e.getMessage()));
            }
        }).start();
    }

    private void copyExternalDoc(Doc src, String parentDocId, String tree,
                                 Set<String> visitedDirs) throws Exception {
        Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(
                Uri.parse(tree), parentDocId);
        String mime = src.isDir
                ? DocumentsContract.Document.MIME_TYPE_DIR
                : src.mime != null && !src.mime.isEmpty() ? src.mime
                : mimeForName(src.name);
        Uri created = DocumentsContract.createDocument(
                getContentResolver(), parentUri, mime, src.name);
        if (created == null) throw new IllegalStateException("创建失败");
        try {
            if (src.isDir) {
                if (!visitedDirs.add(src.documentId)) {
                    throw new IllegalStateException(
                            "文件夹含循环链接：" + src.name);
                }
                String newId = DocumentsContract.getDocumentId(created);
                for (Doc kid : listChildrenOfStrict(this, Uri.parse(tree),
                        src.documentId)) {
                    copyExternalDoc(kid, newId, tree, visitedDirs);
                }
            } else {
                try (InputStream in = getContentResolver()
                             .openInputStream(src.uri);
                     OutputStream out = getContentResolver()
                             .openOutputStream(created)) {
                    if (in == null || out == null) {
                        throw new IllegalStateException(
                                "无法打开文件：" + src.name);
                    }
                    byte[] buf = new byte[65536];
                    int len;
                    while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                }
            }
        } catch (Exception e) {
            try {
                DocumentsContract.deleteDocument(getContentResolver(),
                        created);
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    // ---------- All-files access / system pickers ----------

    private boolean needsAllFilesAccess(File target) {
        if (android.os.Build.VERSION.SDK_INT < 30) return false;
        if (Environment.isExternalStorageManager()) return false;
        String path = target.getAbsolutePath();
        return !path.startsWith(getFilesDir().getAbsolutePath())
                && !path.startsWith(getCacheDir().getAbsolutePath());
    }

    private void requestAllFilesAccess() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Intent intent = new Intent(android.provider.Settings
                        .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                Ui.notice(this, "授权后回来即可看到全部文件");
                return;
            } catch (Exception ignored) {
            }
        }
        Ui.notice(this, "无法浏览内部存储，可用系统选择文件");
    }

    private void pickTree() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_TREE);
        } catch (Exception e) {
            Ui.notice(this, "没有可用的文件选择器");
        }
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_FILE);
        } catch (Exception e) {
            Ui.notice(this, "没有可用的文件选择器");
        }
    }

    private void takePersistable(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored2) {
            }
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null,
                null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.getString(idx) != null) {
                    return c.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return "外部文件.py";
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_TREE) {
            Uri tree = data.getData();
            if (tree == null) return;
            takePersistable(tree);
            String name = treeDisplayName(this, tree);
            prefs.addExternalProject(name, tree.toString());
            // Opening a folder = entering it; its children are the
            // project. No separate project page, no tab dump.
            enterExternal(tree.toString(), name, null, null);
        } else if (requestCode == REQ_FILE) {
            Uri uri = data.getData();
            if (uri == null) return;
            takePersistable(uri);
            String name = queryDisplayName(uri);
            Uri covering = coveringTreeGrant(this, uri);
            Intent out = new Intent();
            putStateExtras(out);
            if (covering != null) {
                String proj = treeDisplayName(this, covering);
                prefs.addExternalProject(proj, covering.toString());
                out.putExtra("action", "openProjectFile");
                out.putExtra("treeUri", covering.toString());
                out.putExtra("uri", uri.toString());
                out.putExtra("name", name);
                out.putExtra("projectName", proj);
            } else {
                File real = realPathFor(uri);
                if (real != null) {
                    out.putExtra("action", "openProjectPath");
                    out.putExtra("path", real.getAbsolutePath());
                    File parent = real.getParentFile();
                    out.putExtra("projectDir",
                            parent != null ? parent.getAbsolutePath() : "");
                } else {
                    out.putExtra("action", "openUri");
                    out.putExtra("uri", uri.toString());
                    out.putExtra("name", name);
                    String proj = inferredProjectName(uri);
                    if (proj != null) out.putExtra("projectName", proj);
                }
            }
            resultLocked = true;
            setResult(RESULT_OK, out);
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveScroll();
        syncState();
    }
}
