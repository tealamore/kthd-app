# KTHD

KTHD is an Android app built for a research study. Participants use it to start a work session, called a *task*, for something they want to get done. If they then spend a long stretch in one other app, KTHD may send a short, gentle check-in. A learning algorithm (a *bandit*) decides whether to send each check-in, and it learns over time when a check-in helps people get back to what they meant to do.

This README covers the study first: what participants see, what data is collected and where it goes, how consent and withdrawal work, and how the check-in decision is made. The technical details for building and testing the app come after that.

The app works with the KTHD server ([tealamore/kthd-server](https://github.com/tealamore/kthd-server)), which makes most decisions and keeps the study log.

## Contents

- [The study](#the-study)
- [What participants see](#what-participants-see)
- [Data](#data)
- [Consent and withdrawal](#consent-and-withdrawal)
- [Storage, security and access](#storage-security-and-access)
- [How the check-in decision is made](#how-the-check-in-decision-is-made)
- [Resilient Bandits](#resilient-bandits)
- [Technical details](#technical-details)

## The study

The study tests a just-in-time check-in. While a participant is working on a task they started in KTHD, the app watches only one thing: which app is in front, and whether the screen is on or locked. When the participant has stayed in one app (other than KTHD) for 5 minutes in a row, that moment is an *intervention opportunity*. For each opportunity the bandit decides whether to show the check-in or not, then the app measures what the participant did over the next 5 minutes.

The study learns two things from this:

- **Whether a check-in helps.** Every opportunity is logged with the decision, the exact probability it was made with, and what happened next. Because both choices are always possible (see [the 10% and 90% limits](#how-the-check-in-decision-is-made)), the effect of a check-in can be estimated from the log.
- **When it helps.** The bandit takes into account the kind of app being used and whether the participant marked the task as a *focused* task, so it can learn, for example, that check-ins help during games but not during video apps.

## What participants see

1. **Consent.** The first time the app opens, it shows the informed consent form. The participant taps **Agree & Continue** to take part, or **Decline & Exit** to close the app. Nothing is collected before they agree.
2. **Permissions.** The app asks for *Usage Access*, which Android requires before an app can see which app is in front. On Android 13 and later it also asks to show notifications.
3. **Tasks.** From the home screen the participant starts a task by giving it a name and choosing whether it is a **Focused Task**. They end it with **Complete Task**. Completed tasks are listed in the app.
4. **During a task.** Android requires an ongoing notification while the app is tracking. It reads **Work session active**.
5. **The check-in.** When the bandit decides to check in, the participant gets one notification:
   > **Quick check-in**
   > You've been here a little while. Is this still what you want to be doing?

   These are the only two notifications the app shows. Tapping either one opens KTHD, which goes straight to the current task. The check-in is only a notification; there is no check-in screen.
6. **Settings.** Settings shows the participant ID and the **Delete My Data** button (see [Consent and withdrawal](#consent-and-withdrawal)).

### When a check-in can happen

- Only during an active task, and only after 5 minutes of continuous use of one app other than KTHD.
- Breaks of 10 seconds or less don't end the stretch, so moving between screens inside an app, or a quick glance at another app, still counts as one stretch. A longer break starts the count again from zero.
- The home screen never counts as an app, so leaving the phone on the home screen never triggers anything.
- If the participant stays in the same app, the bandit is asked again 5 minutes after the previous 5-minute measuring window ends. So in one long stretch, decisions come at about 5, 15 and 25 minutes, and so on.

## Data

Data is collected only after consent, and only while a task is active. The one exception: if a task ends while a 5-minute measuring window is still running, the app finishes that window afterwards from Android's usage history.

### Sent to the study server

| What | Details |
| :--- | :--- |
| Participant ID | Android's ID for this app on this phone (`ANDROID_ID`), shown to the participant in Settings. It is the only identifier. |
| Consent | That the participant agreed, and when. |
| Each intervention opportunity | A random ID for the opportunity, the task's number on the phone (not its name), the **category** of the app in use, how long the stretch had lasted, whether the task is a focused task, how many times a different app came to the front during the task, and the time. |
| Each decision | Whether to check in, the probability the decision was made with, whether the server or the phone made it, the bandit settings and versions used, and whether Android actually showed the notification. |
| Each completed task | The task's name exactly as the participant typed it (cut to 500 characters), whether it was a focused task, when it started and ended, and how many seconds each app **category** was on screen during it. KTHD itself and the home screen are not counted. A task that is never ended is not sent. |
| What happened in the next 5 minutes | Whether the screen was locked or turned off, whether the participant left the app, how many seconds that took, when the window started, and whether part of the window had to be rebuilt from Android's usage history (for example after a phone restart). |
| The phone's copy of the bandit | The bandit's numbers (see [Resilient Bandits](#resilient-bandits)), so the server can check the phone's arithmetic. |
| Error reports | When the server rejects a request, the app reports the failed request, including its body, along with the server's reply, so problems can be fixed. The body holds only the fields listed above. |

The app category is one of Android's own app categories: game, audio, video, image, social, news, maps, productivity, accessibility, or undefined (apps that declare no category, and all apps on phones older than Android 8).

### Kept on the phone only

- The name of the app the participant was using when an opportunity came up. The phone needs it to tell when the participant leaves that app, but it is never sent; only the app's category is.
- A local copy of each opportunity, kept for 7 days after the server has it.

### Not collected

- Names, email addresses, or any other contact details.
- Which individual apps were used during a task: only their categories are sent.
- What happens inside other apps: no messages, screens, typing, websites or content.
- Location, contacts, photos, microphone or camera.
- Anything before consent, or while no task is active (apart from finishing a measuring window, as above).

## Consent and withdrawal

- **Consent** is recorded on the server with the participant ID and the time. If the phone is offline, the consent is saved and sent once it's back online.
- **Withdrawing with Delete My Data.** In Settings, **Delete My Data** asks for confirmation, then:
  - withdraws consent and stops data collection at once,
  - erases all study data on the phone, including tasks, the local study log, the phone's copy of the bandit and anything waiting to be sent,
  - sends a deletion request to the server, which deletes that participant's study log, consent record, error reports and personal bandit. If the phone is offline, the request is sent as soon as it's back online, before anything else.

  The participant can keep using the app only by consenting again, and they then start fresh with none of their earlier data.
- **What deletion can't undo.**
  - The shared bandit, which learns from all participants, keeps what it learned from the participant's earlier data. It holds only combined numbers, not any record that can be traced to them.
  - Copies of the server database that the research team has already downloaded as backups are not changed by a deletion. They still contain the participant's data until the team deletes or replaces them.
  - The hosting provider's automatic disk snapshots (taken daily and, by default, kept for 5 days) still contain the data until they expire.
- **Uninstalling** the app stops collection and removes the data on the phone, but it does **not** delete the participant's data on the server. To remove that, the participant should use Delete My Data before uninstalling.

## Storage, security and access

- **On the phone,** study data is in the app's private storage, which other apps can't read. It is excluded from Google's cloud backups and from phone-to-phone transfers, so it never leaves the phone that way.
- **In transit,** release builds can only talk to the server over HTTPS.
- **On the server,** data is kept in a SQLite database on a [Fly.io](https://fly.io) volume, which is encrypted at rest.
- **Who can see it.** The study log can be read only by people with access to the hosting account, or with the server's admin key, which allows downloading a backup of the database.
- **The app's key.** Every request carries a shared key built into the app. It lets the app send data but not read the study log. Because it is inside the app, a determined person could extract it and send made-up data, so it is a barrier against casual misuse rather than a strong secret.

## How the check-in decision is made

The decision uses a *contextual bandit*: a program that repeatedly picks between options, sees how each pick turns out, and gradually favours the option that works better in each situation. Here the two options are *check in* or *don't check in*, and the situation is the app's category plus whether the task is focused.

1. **Score what happened.** After every decision, whether or not a check-in was shown, the app watches the next 5 minutes and gives a score from 0 to 1:
   - a third for locking the phone (or turning the screen off),
   - a third for leaving the app,
   - a third for how quickly they left (full marks for leaving at once, nothing for staying all 5 minutes).

   Opening another app, KTHD included (for example by tapping the check-in), counts as leaving the app. So does locking the phone, so locking it quickly scores close to 1, and staying in the app the whole time scores 0. The equal thirds are a placeholder that may change.
2. **Learn from the score.** The bandit is a Bayesian linear regression: for each situation, it keeps a best guess of how much a check-in changes the score, and how sure it is of that guess. Each new score sharpens the guess for that situation.
3. **Decide.** The bandit works out how likely it is, given everything it has seen, that checking in leads to a better score, and checks in with that probability (*Thompson sampling*). At the start it knows nothing, so it checks in half the time.
4. **Shared and personal learning.** There is one shared bandit that learns from all participants, and one personal bandit per participant. Each decision weighs the two equally, so a participant benefits from what works for everyone while their own pattern still counts.
5. **Always keep both options open.** The probability of checking in never goes below 10% or above 90%. This keeps the bandit trying both options, so it can notice if it was wrong, and it lets the analysis weight each decision by the known probability it was made with.

The full maths, settings and worked example are in [CONTRACT.md](CONTRACT.md#bandit-model).

## Resilient Bandits

The server normally makes each decision. If it can't be reached, or doesn't answer within 3 seconds, the phone makes the same kind of decision itself from cached copies of the shared bandit and the participant's personal bandit. We call this design **Resilient Bandits**.

- The phone keeps its cached copies up to date every time it syncs with the server.
- While offline, the phone keeps learning from scores on its own copies, and it saves every decision and score.
- Once it's back online, it uploads everything it handled offline, and the server adds it to the study log and the bandits. Each score is counted only once, however many times it is delivered.
- The 5-minute measuring window survives the app being closed or the phone restarting. When the app runs again, it fills in what it missed from Android's usage history, and the score is flagged as partly rebuilt.

So the study keeps running, and nothing is lost from the study log, when the network or the server is down. Every decision records whether the server or the phone made it.

---

## Technical details

### Related documents

- [CONTRACT.md](CONTRACT.md): the API between the app and the server, the exact bandit maths, and the study log's fields. The app and the server must both follow it.
- [TESTING.md](TESTING.md): the testing policy, how to run the tests, and the database checklist before releasing to participants.
- [tealamore/kthd-server](https://github.com/tealamore/kthd-server): the server.

### Requirements

- JDK 17 (Gradle selects it through a Java toolchain).
- The Android SDK. The app supports Android 7.0 (API 24) and later, and targets API 35.

### Configuration

The app needs the server's address and the shared API key at build time. Put them in `local.properties` in the project root, which is not committed:

```properties
kthd.apiBaseUrl=https://your-app.fly.dev/
kthd.apiKey=the-key-set-as-JITAI_API_KEY-on-the-server
```

Or pass them to Gradle with `-Pkthd.apiBaseUrl=...` and `-Pkthd.apiKey=...`.

The build stops if `kthd.apiBaseUrl` is missing. A release build also stops unless the address starts with `https://` and the key is set.

### Building

```bash
./gradlew assembleDebug     # debug build
./gradlew assembleRelease   # release build for participants (sign it with your release key)
```

### Testing

```bash
./gradlew app:testDebugUnitTest            # unit and integration tests
./gradlew createDebugUnitTestCoverageReport  # the same, with a line coverage report
```

GitHub Actions runs the tests and the coverage report on every push and pull request (`.github/workflows/android_tests.yml`), and a pull request fails if it lowers coverage. See [TESTING.md](TESTING.md) for the testing policy.

### Code map

All code is under `app/src/main/java/com/tealamore/kthd/`.

| Area | Files |
| :--- | :--- |
| Screens | `ConsentFragment`, `PermissionFragment`, `HomeFragment`, `CreateTaskFragment`, `ActiveTaskFragment`, `CompletedTasksFragment`, `SettingsFragment`, `MainActivity` |
| Tracking during a task | `TaskForegroundService` (the ongoing notification, the 20-second usage check, the check-in), `ContinuousUsageTracker` (the 5-minute trigger and 10-second break rule), `RewardEvaluator` (the 5-minute score) |
| Task records | `TaskRecord` (seconds per app category from usage history, queued when a task ends) |
| Bandit | `bandit/ResilientBandit` (server first, phone as fallback), `bandit/BanditMath` (Thompson sampling and updates), `bandit/LocalBandits`, `bandit/AppCategory`, `bandit/RewardWindowRecovery` and `bandit/RewardWindowWorker` (finishing windows after a restart), `bandit/BanditSyncWorker` |
| Consent and deletion | `ConsentManager`, `ParticipantDataDeletion` |
| Storage | `data/` (Room database: tasks, observations, bandit copies, queued requests) |
| Network | `network/` (Retrofit API, the queue for consent, task records, deletion and error requests) |

### Database

Database version 8 is the first released to participants, and updates must never wipe it. Every schema change needs a version bump and a migration. See *Before releasing to participants* in [TESTING.md](TESTING.md).

### License

[CC0 1.0 Universal](LICENSE).
