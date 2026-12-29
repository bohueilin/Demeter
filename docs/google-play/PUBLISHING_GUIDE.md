# Publishing Demeter on Google Play

Updated 2026-12-28 for v2.4.0. Plan on about four weeks, most of it Google's 14-day test.
Google's rules change: when this guide and Play Console disagree, follow Play Console.

## 1. Open a developer account
1. Go to <https://play.google.com/console/signup> and choose **Personal** (or **Organization** if you
   have a registered business; that skips the 12-tester test but needs a D-U-N-S number).
2. Pay the one-time fee (reported as US$25) and complete identity, contact and device checks.

## 2. Create the signing key (once, on your Mac)
Every update must be signed with this key. Type the password yourself, and never share it.

```sh
mkdir -p ~/Documents/GitHub/Demeter/apps/android/keystore
/opt/homebrew/opt/openjdk@17/bin/keytool -genkeypair -v -keystore ~/Documents/GitHub/Demeter/apps/android/keystore/upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

Then create `apps/android/keystore.properties` in a text editor:

```
storeFile=keystore/upload.jks
storePassword=YOUR_PASSWORD
keyAlias=upload
keyPassword=YOUR_PASSWORD
```

Both files are ignored by git. **Back up `upload.jks` and the password in a password manager.**

## 3. Before building
- [ ] Decide on provider logos. Plain lettered badges are the safer choice for a public app.
- [ ] Decide on the Perplexity rule: it is always last and unranked for everyone (`isRanked` in `Common.kt`).
- [ ] Walk through the release build on a phone (`docs/RELEASE_CHECKLIST.md`, step 3.4).

## 4. Build the file Google wants

```sh
cd ~/Documents/GitHub/Demeter/apps/android && JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:bundleRelease
```

Result: `app/build/outputs/bundle/release/app-release.aab`. Raise `versionCode` before every upload.

## 5. Create the app in Play Console
**Create app**: name *Demeter: AI Usage Reminder*, English (US), App, Free. The package name
`com.demeter.app` becomes permanent with the first upload; if it is taken, change `applicationId`.

## 6. Fill in "App content"
| Section | Answer |
|---|---|
| Privacy policy | <https://github.com/bohueilin/Demeter/blob/main/docs/PRIVACY_POLICY.md> (shows your email publicly) |
| App access | All functionality available without special access |
| Ads | No |
| Content rating | Utility; "No" to the sensitive-content questions |
| Target audience | 18 and over |
| Financial features | None |
| Health | No health features |
| Advertising ID, if asked | No |
| Data safety | No data collected, no data shared; details in `DATA_SAFETY_MAPPING.md` |

## 7. Store listing
Copy the title and descriptions from `STORE_LISTING.md`. Upload `play_icon_512.png`, then
`store/feature_graphic.png` and the six pictures `store/1_…` to `store/6_…`, in order. Category: Productivity.

## 8. Test
1. **Internal testing**: upload the `.aab`, accept Play App Signing, add your own email, install
   from the link. Your phone has a developer build signed with a different key: it must be uninstalled first, which
   **erases its Demeter data**. Use another phone or an emulator if you want to keep it.
2. **Closed testing**: personal accounts need at least 12 testers opted in for 14 days in a row.
   Invite 15 or more, since anyone who leaves stops counting.

## 9. Go live
1. When the 14 days are done, choose **Apply for production** and answer how testing went.
2. After approval, create a **Production** release and start at 10-20% of users.
3. Watch **Android vitals** for crashes for a few days, then raise it to 100%.

Sources: [testing requirement](https://support.google.com/googleplay/android-developer/answer/14151465),
[Android version requirement](https://support.google.com/googleplay/android-developer/answer/11926878),
[listing images](https://support.google.com/googleplay/android-developer/answer/9866151).
