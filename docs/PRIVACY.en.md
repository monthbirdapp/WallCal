# Monthbird privacy policy

> This file mirrors the in-app policy (`res/raw/privacy.txt`), which is the
> authoritative text users see. Google Play also requires a **public URL** for
> the privacy policy; host this page at https://monthbird.com/privacy/
> (source in `MonthbirdSite/public/`) before submitting, and put the URL into the Play listing and the
> "Privacy policy" row of the store page. The app itself works offline and
> does not fetch this page.

Monthbird privacy policy
Last updated: 2026-12-02

Monthbird is a local-first wall calendar. It has no account, no ads, and no analytics or tracking SDKs. This page explains every case in which data leaves the device.

1. Calendar subscriptions
Monthbird downloads the ICS/iCal links you add, directly from the address you entered. Those addresses are usually private: anyone with the link can read the calendar, so keep it secret. The downloaded calendar is stored in the app's private storage on the device. Monthbird does not send calendar contents anywhere else.

2. Weather (optional)
If you choose a city, Monthbird sends the city name to Open-Meteo's free geocoding service (geocoding-api.open-meteo.com) and the resulting coordinates to its forecast service (api.open-meteo.com) to get current conditions. No device identifier or account is sent. If you leave the city empty, no weather request is made.

3. Phone controller on your local network
In wall mode, Monthbird runs a small HTTP server on your local network (port 8734) so the phone controller can read settings and send commands. It has no password: anyone who can reach your network and that port can control the wall. Use it only on a network you trust. The server advertises itself via mDNS on the same network. The feeds list, settings, and notes you send are visible to the controller.

4. Photos for the screensaver
Photos you pick are copied into Monthbird's private storage so the slideshow keeps working if the original is moved. They are not uploaded.

5. Notifications and reminders
Reminders are scheduled locally from the alarm fields in your calendar files. No push service is involved.

6. Crash reports
If the app crashes, a short report is written to the app's private storage (the newest five are kept) and shown under Settings > Diagnostics. Nothing is uploaded automatically. You can copy or delete it.

7. Feedback email
"Send feedback" opens your email app with a draft that includes basic diagnostics (app version, Android version, device model, role, feed count, last sync time, display settings). Calendar titles, events, feed URLs, and notes are not included. The draft is only sent if you press send.

8. Data control
Uninstalling Monthbird removes its private storage, including subscriptions, downloaded calendars, photos, notes, and crash reports. Inside the app you can delete subscriptions, photos, and notes individually.

9. Children
Monthbird is a general-purpose calendar and is not directed at children.

10. Changes and contact
If this policy changes, the "last updated" date changes with the app release. Questions or feedback: support@monthbird.com
