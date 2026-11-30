package gamecenter.app;

import android.os.Bundle;

/** Loaded-code identity, not PackageManager's installed APK metadata. */
final class CoreIdentity {
    static final int PROTOCOL=2;
    static void put(Bundle b){
        b.putInt("protocolVersion",PROTOCOL);
        b.putInt("coreVersionCode",BuildConfig.VERSION_CODE);
        b.putString("coreVersion",BuildConfig.VERSION_NAME);
        b.putString("buildCommit",BuildConfig.BUILD_COMMIT);
    }
    static boolean matches(Bundle b){
        return b!=null&&!b.containsKey("error")&&b.getInt("protocolVersion",-1)==PROTOCOL
            &&b.getInt("coreVersionCode",-1)==BuildConfig.VERSION_CODE
            &&BuildConfig.BUILD_COMMIT.equals(b.getString("buildCommit"));
    }
}
