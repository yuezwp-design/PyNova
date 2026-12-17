package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Directory-style open page: pick a storage location, add a folder as a
 * project (SAF tree, persistable), or open a single file.
 *
 * Result protocol (shared with ProjectsActivity, consumed by MainActivity):
 *   action=openTree, treeUri, name        folder project to open
 *   action=openUri,  uri, name            single external file
 *   action=open|run, path                 internal file
 *   action=open|run, uri, treeUri, name, projectName   external project file
 */
public class DirectoryActivity extends Activity {
    private static final int REQ_TREE = 21;
    private static final int REQ_FILE = 22;
    private static final int REQ_PROJECTS = 23;

    private Prefs prefs;
    private LinearLayout list;
    private TextView titleView;
    private TextView subtitleView;
    private File browseDir; // non-null while browsing the app home directory

    /** One child document of a SAF tree. */
    public static final class Doc {
        public final String name;
        public final Uri uri;
        public final String documentId;
        public final boolean isDir;
        public final long size;

        Doc(String name, Uri uri, String documentId, boolean isDir, long size) {
            this.name = name;
            this.uri = uri;
            this.documentId = documentId;
            this.isDir = isDir;
            this.size = size;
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
        };
        try (Cursor cur = c.getContentResolver().query(children, cols, null, null, null)) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    String docId = cur.getString(0);
                    String name = cur.getString(1);
                    String mime = cur.getString(2);
                    long size = cur.isNull(3) ? -1 : cur.getLong(3);
                    if (docId == null || name == null) continue;
                    boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                    Uri uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    out.add(new Doc(name, uri, docId, isDir, size));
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

    private static final String KEY_LAST_PATH = "fm_last_path";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        prefs = new Prefs(this);
        buildUi();
        File last = lastBrowseDir();
        if (last != null) browse(last);
        else showDirectory();
    }

    private File lastBrowseDir() {
        String path = getSharedPreferences("yupy", MODE_PRIVATE)
                .getString(KEY_LAST_PATH, "");
        if (path == null || path.isEmpty()) return null;
        File dir = new File(path);
        return dir.isDirectory() && dir.canRead() ? dir : null;
    }

    private void rememberPath(File dir) {
        if (dir == null) return;
        getSharedPreferences("yupy", MODE_PRIVATE).edit()
                .putString(KEY_LAST_PATH, dir.getAbsolutePath()).apply();
    }

    private void buildUi() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout bar = Ui.row(this);
        bar.setBackgroundColor(Ui.CARD);
        bar.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        android.widget.ImageView back = Ui.iconBtn(this, R.drawable.ic_back, "返回");
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);
        LinearLayout titles = Ui.col(this);
        titleView = Ui.text(this, "打开", 17, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(titleView);
        subtitleView = Ui.text(this, "选择 .py 文件，所在文件夹就是项目", 12, Ui.MUTED, false);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 2);
        titles.addView(subtitleView, sp);
                // Full title/subtitle always in content descriptions,
        // however often the text changes (ellipsis + tap = full).
        android.text.TextWatcher descSync = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void onTextChanged(CharSequence c, int s2, int n2, int a2) {}
            @Override public void afterTextChanged(android.text.Editable e) {
                titleView.setContentDescription(titleView.getText());
                subtitleView.setContentDescription(subtitleView.getText());
            }
        };
        titleView.addTextChangedListener(descSync);
        subtitleView.addTextChangedListener(descSync);
        titleView.setContentDescription(titleView.getText());
        subtitleView.setContentDescription(subtitleView.getText());
        titles.setMinimumHeight(Ui.dp(this, 44));
        titles.setGravity(android.view.Gravity.CENTER_VERTICAL);
        titles.setClickable(true);
        titles.setOnClickListener(v -> Ui.showInfoDialog(this, "完整标题",
                titleView.getText() + "\n" + subtitleView.getText()));
        bar.addView(titles, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(bar, Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(Ui.divider(this));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Ui.safeBottom(root);
        setContentView(root);
    }

    private void showDirectory() {
        browseDir = null;
        titleView.setText("打开");
        subtitleView.setText("内置文件管理器 · 记住上次打开路径");
        list.removeAllViews();

        File storage = new File("/storage/emulated/0");
        list.addView(Ui.sectionTitle(this, "内置文件管理器"));
        list.addView(Ui.listRow(this, R.drawable.ic_folder, "内部存储",
                needsAllFilesAccess(storage)
                        ? "需要「所有文件访问」授权，否则 .py 文件会被系统隐藏"
                        : "/storage/emulated/0",
                () -> {
                    if (needsAllFilesAccess(storage)) requestAllFilesAccess();
                    else browse(storage);
                }, null));
        File download = new File(storage, "Download");
        if (download.isDirectory()) {
            list.addView(Ui.listRow(this, R.drawable.ic_download, "Download",
                    download.getAbsolutePath(),
                    () -> {
                        if (needsAllFilesAccess(download)) requestAllFilesAccess();
                        else browse(download);
                    }, null));
        }
        File appProjects = new File(getFilesDir(), "projects");
        list.addView(Ui.listRow(this, R.drawable.ic_layers, "应用项目目录",
                "PyNova 内部项目 · 卸载应用后删除",
                () -> {
                    if (appProjects.isDirectory()) browse(appProjects);
                    else Ui.notice(this, "还没有应用内项目");
                }, null));

        list.addView(Ui.sectionTitle(this, "其他打开方式"));
        list.addView(Ui.listRow(this, R.drawable.ic_open, "系统选择 .py 文件",
                "支持 MT管理器、两仪、Termux 等文档提供方",
                this::pickFile, null));
        list.addView(Ui.listRow(this, R.drawable.ic_plus, "选择文件夹加为项目",
                "直接授权整个文件夹",
                this::pickTree, null));

        List<Prefs.ExternalProject> external = prefs.externalProjects();
        List<String> recent = new ArrayList<>();
        for (String path : prefs.recentFiles()) {
            if (new File(path).isFile()) recent.add(path);
        }
        if (!external.isEmpty() || !recent.isEmpty()) {
            list.addView(Ui.sectionTitle(this, "最近"));
            for (Prefs.ExternalProject e : external) {
                list.addView(Ui.listRow(this, R.drawable.ic_folder, e.name,
                        "外部项目 · 长按移除记录",
                        () -> returnTree(Uri.parse(e.treeUri), e.name),
                        () -> externalMenu(e)));
            }
            int shown = 0;
            for (String path : recent) {
                if (shown++ >= 8) break;
                File f = new File(path);
                File parent = f.getParentFile();
                list.addView(Ui.listRow(this, R.drawable.ic_code, f.getName(),
                        parent != null ? parent.getAbsolutePath() : "最近文件",
                        () -> returnProjectPath(f), null));
            }
        }
        Ui.enterChildren(list, 10);
    }

    /** Without all-files access Android 11+ shows folders in shared
     *  storage but hides non-media files such as .py, so a folder
     *  looks like it contains only subfolders. */
    private boolean needsAllFilesAccess(File dir) {
        if (android.os.Build.VERSION.SDK_INT < 30) return false;
        if (Environment.isExternalStorageManager()) return false;
        String path = dir.getAbsolutePath();
        String own = getFilesDir().getAbsolutePath();
        String cache = getCacheDir().getAbsolutePath();
        return !path.startsWith(own) && !path.startsWith(cache);
    }

    private void requestAllFilesAccess() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Intent intent = new Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                Ui.notice(this, "授权后回来点内部存储");
                return;
            } catch (Exception ignored) {
            }
        }
        Ui.notice(this, "无法浏览内部存储，可用系统选择文件");
    }

    private void browse(File dir) {
        browseDir = dir;
        rememberPath(dir);
        titleView.setText(dir.getName().isEmpty() ? "文件管理器" : dir.getName());
        subtitleView.setText(dir.getAbsolutePath());
        renderBrowse();
    }

    private void renderBrowse() {
        if (browseDir == null) return;
        list.removeAllViews();
        File parent = browseDir.getParentFile();
        if (parent != null && parent.canRead()) {
            list.addView(Ui.listRowNoChevron(this, R.drawable.ic_back, "上一级",
                    parent.getAbsolutePath(), () -> browse(parent), null));
        }
        if (needsAllFilesAccess(browseDir)) {
            list.addView(Ui.listRow(this, R.drawable.ic_lock,
                    "授权「所有文件访问」显示 .py 文件",
                    "未授权时系统只显示文件夹，.py 等文件会被隐藏",
                    this::requestAllFilesAccess, null));
        }
        File[] children = browseDir.listFiles();
        List<File> dirs = new ArrayList<>();
        List<File> files = new ArrayList<>();
        if (children != null) {
            for (File child : children) {
                if (child.getName().startsWith(".")) continue;
                if (child.isDirectory()) dirs.add(child);
                else files.add(child);
            }
        }
        java.util.Comparator<File> byName = (a, b) ->
                a.getName().compareToIgnoreCase(b.getName());
        dirs.sort(byName);
        files.sort((a, b) -> {
            boolean ap = a.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".py");
            boolean bp = b.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".py");
            if (ap != bp) return ap ? -1 : 1;
            return byName.compare(a, b);
        });
        if (dirs.isEmpty() && files.isEmpty()) {
            list.addView(Ui.emptyState(this, R.drawable.ic_folder,
                    "这个文件夹是空的",
"换个文件夹看看"));
        }
        for (File dir : dirs) {
            list.addView(Ui.listRow(this, R.drawable.ic_folder, dir.getName(),
                    "文件夹", () -> browse(dir), null));
        }
        for (File file : files) {
            boolean isPy = file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".py");
            String sub = (isPy ? "Python 文件 · " : "")
                    + formatSize(file.length());
            View row = Ui.listRow(this,
                    isPy ? R.drawable.ic_code : R.drawable.ic_file,
                    file.getName(), sub,
                    () -> {
                        rememberPath(file.getParentFile());
                        returnProjectPath(file);
                    }, null);
            list.addView(row);
        }
        Ui.enterChildren(list, 10);
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(java.util.Locale.US, "%.1f MB",
                bytes / 1024f / 1024f);
    }


    private void externalMenu(Prefs.ExternalProject e) {
        Ui.showMenu(this, null, e.name, Arrays.asList(
                new Ui.MenuItem(R.drawable.ic_open, "打开项目",
                        () -> returnTree(Uri.parse(e.treeUri), e.name)),
                new Ui.MenuItem(R.drawable.ic_trash, "移除记录", true,
                        () -> confirmRemoveExternal(e))
        ), false);
    }

    private void confirmRemoveExternal(Prefs.ExternalProject e) {
        Ui.showDialog(this, "移除「" + e.name + "」？",
                "只移除 PyNova 里的项目记录，不会删除文件夹和里面的任何文件。",
                null,
                new String[]{"取消", "移除"},
                new boolean[]{false, true},
                new Ui.DialogButton[]{null, () -> {
                    prefs.removeExternalProject(e.treeUri);
                    showDirectory();
                }});
    }

    // ---------- Pickers / results ----------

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
        // No MIME filter: document providers label .py differently.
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

    private void returnSingleFile(Uri uri, String name) {
        Intent out = new Intent();
        out.putExtra("action", "openUri");
        out.putExtra("uri", uri.toString());
        out.putExtra("name", name);
        String proj = inferredProjectName(uri);
        if (proj != null) out.putExtra("projectName", proj);
        setResult(RESULT_OK, out);
        finish();
    }

    private void returnProjectFile(Uri treeUri, Uri fileUri, String name) {
        String projName = treeDisplayName(this, treeUri);
        prefs.addExternalProject(projName, treeUri.toString());
        Intent out = new Intent();
        out.putExtra("action", "openProjectFile");
        out.putExtra("treeUri", treeUri.toString());
        out.putExtra("uri", fileUri.toString());
        out.putExtra("name", name);
        out.putExtra("projectName", projName);
        setResult(RESULT_OK, out);
        finish();
    }

    private void returnProjectPath(File f) {
        Intent data = new Intent();
        data.putExtra("action", "openProjectPath");
        data.putExtra("path", f.getAbsolutePath());
        File parent = f.getParentFile();
        data.putExtra("projectDir",
                parent != null ? parent.getAbsolutePath() : "");
        setResult(RESULT_OK, data);
        finish();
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
            } catch (Exception ignored2) {}
        }
    }

    private void returnTree(Uri treeUri, String name) {
        Intent data = new Intent();
        data.putExtra("action", "openTree");
        data.putExtra("treeUri", treeUri.toString());
        data.putExtra("name", name);
        setResult(RESULT_OK, data);
        finish();
    }

    private void returnPath(String action, File f) {
        Intent data = new Intent();
        data.putExtra("action", action);
        data.putExtra("path", f.getAbsolutePath());
        setResult(RESULT_OK, data);
        finish();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.getString(idx) != null) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        return "外部文件.py";
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_TREE) {
            Uri treeUri = data.getData();
            if (treeUri == null) return;
            takePersistable(treeUri);
            String name = treeDisplayName(this, treeUri);
            prefs.addExternalProject(name, treeUri.toString());
            returnTree(treeUri, name);
        } else if (requestCode == REQ_FILE) {
            Uri uri = data.getData();
            if (uri == null) return;
            takePersistable(uri);
            String name = queryDisplayName(uri);
            Uri covering = coveringTreeGrant(this, uri);
            if (covering != null) {
                returnProjectFile(covering, uri, name);
                return;
            }
            java.io.File real = realPathFor(uri);
            if (real != null) {
                returnProjectPath(real);
                return;
            }
            // No folder grant and no readable path: open the file
            // directly, project name inferred. Never a second picker.
            returnSingleFile(uri, name);
        } else if (requestCode == REQ_PROJECTS) {
            // Forward the ProjectsActivity result protocol unchanged.
            setResult(RESULT_OK, data);
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        if (browseDir != null) {
            File parent = browseDir.getParentFile();
            if (parent != null && parent.canRead()
                    && !"/storage/emulated".equals(browseDir.getAbsolutePath())) {
                browse(parent);
                return;
            }
            showDirectory();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
        if (browseDir != null) renderBrowse();
        else if (list != null && list.getChildCount() > 0) showDirectory();
    }
}
