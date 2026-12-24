import fs from 'node:fs';
import path from 'node:path';

const androidRoot = path.resolve(process.cwd(), 'android');
const appSrcMain = path.join(androidRoot, 'app', 'src', 'main');
const pkgDir = path.join(appSrcMain, 'java', 'com', 'miskatwire', 'chat');
const manifestPath = path.join(appSrcMain, 'AndroidManifest.xml');
const mainActivityPath = path.join(pkgDir, 'MainActivity.java');
const rootGradlePath = path.join(androidRoot, 'build.gradle');
const appGradlePath = path.join(androidRoot, 'app', 'build.gradle');
const googleServicesPath = path.join(androidRoot, 'app', 'google-services.json');

if (!fs.existsSync(androidRoot)) {
  console.error('android/ folder not found. Run `npx cap add android` first.');
  process.exit(1);
}

// 1. Copy MiskatCallForegroundService.java
const serviceSrc = path.resolve(process.cwd(), 'apk-build', 'android-native', 'MiskatCallForegroundService.java');
if (fs.existsSync(serviceSrc)) {
  fs.mkdirSync(pkgDir, { recursive: true });
  fs.copyFileSync(serviceSrc, path.join(pkgDir, 'MiskatCallForegroundService.java'));
  console.log('Copied MiskatCallForegroundService.java');
}

// 2. Patch AndroidManifest.xml (permissions, PiP, lock-screen call wake, foreground service)
if (fs.existsSync(manifestPath)) {
  let xml = fs.readFileSync(manifestPath, 'utf8');
  const permissions = [
    'android.permission.INTERNET',
    'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.CHANGE_NETWORK_STATE',
    'android.permission.CAMERA',
    'android.permission.RECORD_AUDIO',
    'android.permission.MODIFY_AUDIO_SETTINGS',
    'android.permission.BLUETOOTH',
    'android.permission.BLUETOOTH_CONNECT',
    'android.permission.VIBRATE',
    'android.permission.WAKE_LOCK',
    'android.permission.POST_NOTIFICATIONS',
    'android.permission.USE_FULL_SCREEN_INTENT',
    'android.permission.RECEIVE_BOOT_COMPLETED',
    'android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS',
    'android.permission.FOREGROUND_SERVICE',
    'android.permission.FOREGROUND_SERVICE_MICROPHONE',
    'android.permission.FOREGROUND_SERVICE_CAMERA',
    'android.permission.FOREGROUND_SERVICE_PHONE_CALL',
  ];
  const permLines = permissions
    .filter((p) => !xml.includes(`"${p}"`))
    .map((p) => `    <uses-permission android:name="${p}" />`)
    .join('\n');
  if (permLines) {
    xml = xml.replace('<application', `${permLines}\n\n    <application`);
  }

  // Enable PiP, lock-screen display, singleTask & non-restarting configChanges on MainActivity
  // Guard each attribute individually so Capacitor's existing attributes are never duplicated.
  const mainActivityAttrs = [
    ['android:launchMode=', 'android:launchMode="singleTask"'],
    ['android:supportsPictureInPicture=', 'android:supportsPictureInPicture="true"'],
    ['android:resizeableActivity=', 'android:resizeableActivity="true"'],
    ['android:showWhenLocked=', 'android:showWhenLocked="true"'],
    ['android:turnScreenOn=', 'android:turnScreenOn="true"'],
    [
      'android:configChanges=',
      'android:configChanges="orientation|keyboardHidden|keyboard|screenSize|locale|smallestScreenSize|screenLayout|uiMode"',
    ],
  ];
  const extraAttrs = mainActivityAttrs
    .filter(([key]) => !xml.includes(key))
    .map(([, attr]) => `            ${attr}`)
    .join('\n');
  if (extraAttrs) {
    xml = xml.replace(
      /android:name="\.MainActivity"/,
      `android:name=".MainActivity"\n${extraAttrs}`,
    );
  }

  // Register MiskatCallForegroundService
  if (!xml.includes('MiskatCallForegroundService')) {
    const serviceBlock = `        <service
            android:name=".MiskatCallForegroundService"
            android:enabled="true"
            android:exported="false"
            android:foregroundServiceType="phoneCall|microphone|camera" />
`;
    xml = xml.replace('</application>', `${serviceBlock}\n    </application>`);
  }

  // Add default FCM notification channel metadata
  if (!xml.includes('com.google.firebase.messaging.default_notification_channel_id')) {
    const metaBlock = `        <meta-data
            android:name="com.google.firebase.messaging.default_notification_channel_id"
            android:value="mw_messages" />
`;
    xml = xml.replace('</application>', `${metaBlock}\n    </application>`);
  }

  fs.writeFileSync(manifestPath, xml, 'utf8');
  console.log('Patched AndroidManifest.xml');
}

// 3. Copy standalone MainActivity.java (notification channels, auto-PiP, lock-screen wake, MiskatNative bridge)
// Kept as a standalone .java file so Java string escapes (like \" in HTML onclick) are never stripped by JS template literals.
const mainActivitySrc = path.resolve(process.cwd(), 'apk-build', 'android-native', 'MainActivity.java');
if (!fs.existsSync(mainActivitySrc)) {
  console.error('Missing apk-build/android-native/MainActivity.java');
  process.exit(1);
}
fs.mkdirSync(pkgDir, { recursive: true });
fs.copyFileSync(mainActivitySrc, mainActivityPath);
console.log('Copied MainActivity.java with channels, auto-PiP, lock-screen wake & MiskatNative bridge');

// 4. Conditionally apply Google Services plugin only if google-services.json exists AND is valid JSON
let hasValidGoogleServices = false;
if (fs.existsSync(googleServicesPath)) {
  try {
    const parsed = JSON.parse(fs.readFileSync(googleServicesPath, 'utf8'));
    hasValidGoogleServices = Boolean(parsed && parsed.project_info && Array.isArray(parsed.client));
  } catch {
    console.warn('google-services.json is not valid JSON; skipping Google Services plugin so APK still builds.');
  }
}

if (hasValidGoogleServices) {
  if (fs.existsSync(rootGradlePath)) {
    let rootGradle = fs.readFileSync(rootGradlePath, 'utf8');
    if (!rootGradle.includes('com.google.gms:google-services')) {
      rootGradle = rootGradle.replace(
        /dependencies\s*\{/,
        "dependencies {\n        classpath 'com.google.gms:google-services:4.4.2'",
      );
      fs.writeFileSync(rootGradlePath, rootGradle, 'utf8');
    }
  }
  if (fs.existsSync(appGradlePath)) {
    let appGradle = fs.readFileSync(appGradlePath, 'utf8');
    if (!appGradle.includes('com.google.gms.google-services')) {
      appGradle += "\napply plugin: 'com.google.gms.google-services'\n";
      fs.writeFileSync(appGradlePath, appGradle, 'utf8');
    }
  }
  console.log('Enabled Google Services Gradle plugin (FCM active)');
} else {
  console.log('No valid google-services.json found; skipping Google Services plugin so build stays green');
}

// 5. Bump Android versionCode & versionName to Version 3.0 (always strictly higher than v2)
if (fs.existsSync(appGradlePath)) {
  const runNum = Math.max(1, Number(process.env.GITHUB_RUN_NUMBER || process.env.BUILD_NUMBER || 1));
  const versionCode = 300 + runNum;
  const versionName = '3.0';
  let appGradle = fs.readFileSync(appGradlePath, 'utf8');
  appGradle = appGradle.replace(/versionCode\s+\d+/, `versionCode ${versionCode}`);
  appGradle = appGradle.replace(/versionName\s+"[^"]+"/, `versionName "${versionName}"`);
  fs.writeFileSync(appGradlePath, appGradle, 'utf8');
  console.log(`Updated Android version to ${versionName} (versionCode ${versionCode})`);
}
