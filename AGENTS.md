# AGENTS.md

This file holds what the code does not show you: rules that nothing enforces, traps that look like something else, and settings that live outside the repository.

Before you add a line, check that no reader could learn it from the code, a script or a check. If a check can enforce it, write the check and let its error name the fix. Write rules in English, as they stand today, without dates, pull request numbers or how they came about. `git log` keeps the history.

## What the app may claim

- Devices observe each other and sign what they observed. That does not show that a person was there. This holds for screens, store pages, docs and names in the code. `DESIGN.md` lists the words that are forbidden in user-facing copy.
- A change in how a key is made, stored or chosen needs the maintainer's approval before it merges. The owner key links a person's records across events, and nothing carries an old one over to a new one.
- `DECISIONS.md`, which code and docs cite, is a private record outside this repository. If you need an entry, ask the maintainer.

## KMP shared/native development contract

Before you move behavior into `shared/`, read [`docs/kmp-shared-foundation.md`](docs/kmp-shared-foundation.md) and follow its steps in order.

### Ownership boundary

- Ask whether it would be a bug if iPhone and Android gave different answers. If so, the decision belongs in `shared/`, and both apps call it. If Swift and Kotlin still have a branch each for the same outcome, the decision has not moved.
- The apps keep the effects: screens and wording, Bluetooth, permissions, keys and signing, file writes.
- A decision gets the time and any random value as an input, so the same input gives the same answer on both.
- Looking up an event in the registry and sending a report are part of `shared/`, including their requests. Only the HTTP client differs, in `iosMain` and `androidMain`.
- KMP-001: both apps build `shared/` from the same checkout. It is never published, so there is no version to match.
- KMP-002: Barnard stays native and owns the radio, its keys and its messages. `shared/` may check that a value is present and has the right length, but not repeat Barnard's own checks. That would be a second implementation of them.
- KMP-003: how nearby events are ranked can be shared. Which one is chosen, and joining it, stays native.

### Both-OS feature rule

A pull request that adds or moves a feature changes both apps, or its description says why one of them stays as it is. Passing tests in `shared/` do not show that an app uses the shared answer. Start at the value the screen shows and follow it back: every input that does not come from `shared/`, where it is set and where it is cleared. That is where the two apps drift apart. [`docs/checkpoints/README.md`](docs/checkpoints/README.md) has a worked example.

### Swift Export package names are API

- The Kotlin package decides the Swift name. Moving a declaration breaks its Swift callers.
- For packages below `org.levarac.beid.shared`, write `BeidSharedKit.<package>.<Type>`. For all others, such as `parallax`, write the full path: `ExportedKotlinPackages.org.levarac.parallax.<package>.<Type>`.
- A `private typealias` for one type that repeats is fine if its right side has the full name. Do not alias a package: a reader can then no longer see which module decides.
- A Kotlin enum becomes a Swift class with static members, so Swift does not report a missing case. After you add a value, look at every place in Swift that compares it.

## Building and testing

- Run every Gradle task from `android/`, including the tests of `shared/` for iOS targets.
- Get the JDK, 17 or 21, from `scripts/resolve_kmp_java_home.sh`. Java 25 breaks the build, and the error differs from machine to machine.
- After a change to `ios/project.yml`, run `scripts/xcodegen_generate_checked.sh`, not `xcodegen`. An XcodeGen that lacks its `SettingPresets` folder writes a broken project and still exits 0.
- If `simctl` or `xcodebuild` is missing, set `DEVELOPER_DIR` for your command. Do not run `sudo xcode-select -s`: it changes every other checkout and session on the machine.
- A new worktree has no `android/local.properties`. If Gradle stops with `SDK location not found`, set `ANDROID_HOME` for your command.
- Name a simulator by its UDID; `scripts/run_local_tests.py` asks for one. Several can share a name, and a generic destination can also build for x86_64 and then fail at the link step.
- Run every test class that covers a file you changed. Choose single tests only for code you did not touch.
- `scripts/run_local_tests.py` runs the tests and shows only what matters. Exit 0 together with a warning, such as `NO-SOURCE` or no tests, is not a pass.
- After the last test, `xcodebuild` can wait ten minutes for diagnostics from the simulator. It is not stuck, and `-collect-test-diagnostics never` skips the wait.
- Before you explain a failure on a simulator, repeat it with `--erase-simulator`. Data from earlier runs causes failures that repeat and look like bugs.
- In a test, write the expected value as a literal. A test that compares against the production constant stays green when that constant changes. `scripts/mutation_check.py` finds rules that no test protects; CI does not run it.

## Devices

- The iOS Simulator has no Bluetooth. Debug builds play a scripted demo there, so a run on it cannot show whether detection works.
- A phone joins an event and senses other phones only if the event is in the registry. With a made-up code nothing is detected, however many phones you use. Ask the maintainer for a registered test event.
- On iOS sensing can go on in the background. How well locked phones detect each other has not been measured. Android has no foreground service, so keep the app in front during a test.
- Before you install a new build on a phone that still has observations to send, copy the app's data. After some errors the app never tries an observation again, and only the copy shows how it was before.
- When you have no spare phone, a Mac can take the place of the one that broadcasts the event: `tools/beid-lab-cli`, command `venue`. Its first start needs the desktop of that Mac, directly or through screen sharing but not over ssh, because macOS asks there for Bluetooth.
- UI automation on an iPad needs a permission that the iPad asks for once, at the first attempt, with its passcode. Someone has to be there.

## Pull requests and CI

- A green `iOS simulator` check can mean that the tests ran, that the app was only built, or that nothing ran. The summary of the run says which. Only the first one is a test result. [`docs/delivery-ci.md`](docs/delivery-ci.md) has the rules.
- A green check says that the selected tests met their expected outcomes, not that the behavior is right. If you add a guard, also add a test that fails when the guard fires where it should not.
- Changes reach `main` through the merge queue, as merge commits. The label `ci:full-ui` requests the full iOS run before that.
- `Closes #N`, in the description or in a commit message, closes the issue when the change reaches `main`, and not when it reaches another branch. For another base, link the issue in its Development sidebar, and close it by hand with the evidence after the merge. Before a merge, read `closingIssuesReferences` and the commit messages: a mention is not a link, and a link added after the merge closes nothing.
- Write issues, pull requests, commits and new docs in English.

## Where to read on

- [`ios/README.md`](ios/README.md), [`android/README.md`](android/README.md): build, run and check each app.
- [`DESIGN.md`](DESIGN.md): before you change a screen or its wording.
- [`docs/coding-lessons.md`](docs/coding-lessons.md): before you write or review a change to code or tests.
- [`docs/localization-process.md`](docs/localization-process.md): before you add or change a string.
- [`docs/delivery-ci.md`](docs/delivery-ci.md): before you change a workflow, a version or a delivery file.
- [`docs/field-test-procedure.md`](docs/field-test-procedure.md): before a test with several phones.
