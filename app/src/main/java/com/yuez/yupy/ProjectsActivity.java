package com.yuez.yupy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * The project page is gone: a project is just a folder, and opening
 * the folder lists its children in the file manager. This class only
 * remains so old entry points (manifest, AI navigation) land in the
 * full-screen file manager instead of a separate project list.
 */
public class ProjectsActivity extends Activity {
    private static final int REQ_DIRECTORY = 31;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(this, DirectoryActivity.class);
        if (getIntent() != null && getIntent().getExtras() != null) {
            i.putExtras(getIntent().getExtras());
        }
        startActivityForResult(i, REQ_DIRECTORY);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (data != null) setResult(resultCode, data);
        else setResult(resultCode);
        finish();
    }
}
