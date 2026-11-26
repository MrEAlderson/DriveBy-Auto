package de.marcely.carstub;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** Opens this app's car screen in TestAuto, then gets out of the way. */
public class LaunchActivity extends Activity {
    private static final String HOST = "de.marcely.testauto";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(getPackageName(), PackageManager.GET_META_DATA);
            String target = ai.metaData.getString("de.marcely.carstub.TARGET");
            Intent i = new Intent("de.marcely.testauto.OPEN_CAR", Uri.parse(target))
                    .setPackage(HOST)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (PackageManager.NameNotFoundException | ActivityNotFoundException | NullPointerException e) {
            Toast.makeText(this, "Car Media (TestAuto) is not installed.", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
