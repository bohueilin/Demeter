# Publishing Demeter on the App Store

Facts checked on Apple's pages on 2026-12-28. Steps marked **You** need your identity, your payment or your
password.

## Before the first upload

1. **You:** join the Apple Developer Program (99 USD a year, <https://developer.apple.com/programs/enroll/>).
   As an individual, your legal name is shown as the seller.
2. Install Xcode 27.x. This Mac runs macOS 27, which Xcode 26 does not support. Keep about 40 GB free for
   Xcode and one iOS simulator.
3. **You:** open `apps/ios/Demeter.xcodeproj`, sign in under Xcode > Settings > Accounts, and choose your
   team for the `Demeter`, `DemeterWidget` and `DemeterShare` targets.
4. If Apple says the bundle ID `com.demeter.app` or the group `group.com.demeter.app` is taken, change it in
   all three targets, the three `.entitlements` files and `Shared/SharedStore.swift`.
5. Run it on your own iPhone. Check: choosing a screenshot, sharing one, a reminder, both widgets, the
   Shortcuts action, large text and VoiceOver.

## Upload

1. Merge to `main`, then open the privacy policy link and check that it shows the newest text.
2. In App Store Connect create the app and paste the texts from [STORE_LISTING.md](STORE_LISTING.md).
3. In Xcode: Product > Archive, then Distribute App > App Store Connect.
4. Test through TestFlight, on an iPad too: Apple may review an iPhone app on one. Your own devices need no review. No rule like Google's "12 testers for 14
   days" was found in Apple's pages.
5. Add the pictures in [screenshots](screenshots) (6.9-inch iPhone), answer the questions in the listing's table, and submit. On that day run
   `python3 docs/app-store/make_review_sample.py` and attach `review-sample.png` to the review notes: its reset
   date must still be ahead when Apple looks. Fill in that date in step 4 of the notes, choose the picture in
   Demeter once yourself, and make a new one for every resubmission.

## Rules that shaped the app

- No other company's product name in the app name, icon, subtitle, keywords or Siri phrases (4.1(c), 2.3.7,
  2.5.11). Lettered badges stand in for logos (5.2.1). Names appear in the app only to label what you track.
- The privacy policy must be linked in App Store Connect and in the app. It is in Settings.
- `PrivacyInfo.xcprivacy` declares the one API that needs a reason: `UserDefaults`, for the app's own settings
  (CA92.1). Adding file dates or disk space checks means declaring them too, or the upload is refused.
- If Apple asks whether you may show other companies' limits (5.2.2): the names only label numbers the person
  supplies, there are no logos, and the app never connects to those services. Don't claim a permission.
- Screenshots: 1 to 10, no transparency. Make both a 6.3-inch (1206 × 2622) and a 6.9-inch (1320 × 2868) set.

## Coming up

- 12 January 2027: every app must have answered the new age-rating questions.
- April 2027: uploads need the iOS 27 SDK, and iPhone Duo screenshots (outer 1398 × 2034, inner 2007 × 2853).
