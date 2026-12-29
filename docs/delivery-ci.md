# Delivery / CI contract (GitHub Actions + Xcode Cloud)

The platform delivery docs are `docs/xcode-cloud.md` for iOS and
`docs/google-play.md` for Android (canonical, each carries verification
dates). The contract every agent must know before touching delivery files:

## PR CI

### Temporary simulator test hold on main

Simulator tests cannot finish on hosted image `20261216.0451.1` because of
[runner-images #15553](https://github.com/actions/runner-images/issues/15553).
For pull requests into `main`, the `main` merge queue and pushes to `main`, the
build job reads the image version (`scripts/ios_simulator_hold.py`). On exactly
that version it builds the test bundles and skips every simulator test. The
`iOS simulator` check then passes on the build alone. That green check is not a
test result, and its summary says so. On any other version, or when the version
cannot be read, all selected tests run, so a newer image needs no change here.
The nightly run of `main` reads the version with the same script. On exactly that
version it neither builds nor tests, and it ends as HELD (see "Nightly main iOS
tests").

Where this file calls a queue pass full-suite evidence, a pass on
that image is the exception.

While the hold is in place, a pull request into `main` starts no Mac job of its
own, because hosted Macs are scarce and its run would only repeat the build of
the merge queue. The planner decides this with `queue_only` in the same script.
`iOS simulator` then passes without a build, and its summary says so. The queue
builds the merged result, and nothing enters `main` without that build. A
deletion or rename counts as an iOS change and is left to the queue too. The pull
request still builds when it changes iOS inputs and has the label `ci:full-ui`,
when its base is another branch, when the run is a re-run, or when the
classification failed or the event data cannot be read. A pull request without
iOS changes, or with a verified earlier run, reports that reason as before. A
pass without a build is never credited to another run.
`beid-lab-cli build and test` follows the same rule: if its inputs changed, it is
skipped on the pull request and runs in the queue. Its workflow does not start
when a label is added, so for this job `ci:full-ui` counts from the next push,
reopening or ready-for-review.

The planner runs on Ubuntu and cannot read the Mac image. This part therefore
does not end by itself with a newer image. Both parts end together: with the
script and its uses, or with an empty `HELD_IMAGE` in it, and with their tests in
the same change. An open pull request that still carries the old script follows
after its next update from `main`.

Before such a pull request enters the queue, record a local run on the PR: all
unit tests, the 17 release UI tests and all changed test classes. The merge of
1.1 into `main` needs the complete UI suite. Include base and head SHAs, Xcode
and OS versions, commands, counts, results and the xcresult location. Run the
complete unit and UI suites before the next TestFlight build.

The hold never waives a failed build, a review or another required check. It
does not look at other runs: a test that failed for the same commit, on GitHub
or locally, must be fixed or explained before the merge. A re-run cannot pass
on the build alone, because an earlier attempt may have failed tests. Start a
new run instead: push, reopen the pull request, or add it to the queue again. A
held run is never credited as test evidence. Manual runs are not held. Remove
the script and its uses when the fixed image is in service.

Pull requests into `release/1.1.0` that need a fresh iOS run still fail
planning, as before.

### Normal routing

All pull-request jobs use literal GitHub-hosted labels: `ubuntu-24.04-arm`
for classification, sanity and SwiftLint, `ubuntu-24.04` for Android,
`macos-26` for the lab CLI (Xcode 26.5), and `xcode-27` for iOS simulator
builds and tests (Xcode 27.2). No pull-request workflow receives secrets, including same-repository PRs.
Removing persistent runner access before public cutover is a separate operator
step; workflow edits alone cannot prevent a modified fork workflow from
requesting a runner that remains registered. All Actions references use reviewed full commit SHA pins with tag comments.
XcodeGen downloads verify `ios/ci_scripts/XCODEGEN_SHA256` before extraction.
See [CI dependency pins](ci-dependency-pins.md) for provenance.

- **この subsection が repository の PR CI lane 分担の正本。** 実行定義は
  `.github/workflows/pr-ci.yml` にある。現在の `pr-ci` はすべての PR と
  `main` への push、および `merge_group` の `checks_requested` で、
  変更パス判定、Android build、SwiftLint、Repository sanity の4ジョブを
  GitHub-hosted の Ubuntu で実行する。iOS シミュレータと lab CLI のビルド・テストは、
  それぞれ別の workflow が macOS で実行する。
  All three PR build workflows accept `merge_group` without workflow-level
  path filters. In `pr-ci.yml`, Determine changed paths compares the event's
  `merge_group.base_sha...head_sha` using the existing compare/classifier path.
  Android build and SwiftLint may skip only when successful classification
  proves them unaffected; Repository sanity always runs. Missing SHAs, API
  failures, truncated lists and classifier failures run all three gates. This
  is the smallest extension of the existing pinned comparison, and keeps the
  required Determine changed paths context reporting on the merge result.
  - Android build: `:shared:testAndroidHostTest`、
    `:app:testDebugUnitTest`、`:app:assembleDebug`、
    `:app:compileDebugAndroidTestKotlin` (instrumented test source を
    **compile だけする** 別 step。emulator は使わず実行もしない。
    `androidTest` source set は `assembleDebug` でも `testDebugUnitTest` でも
    compile されないため、この step が無いと device-lab の instrumented test が
    engine API の変更で壊れても CI が緑のままになる)、`:app:dependencyInsight`
    (`org.levarac:barnard` の `debugRuntimeClasspath` resolution を build と
    test の step とは別の `./gradlew` 呼び出しとして追加実行し、その出力を
    `scripts/check_barnard_dependency_provenance.py` で検証する。resolved
    version が `android/app/build.gradle.kts` の宣言と一致すること、
    force override / project・composite-build substitution /
    `mavenLocal()` による差し替えが無いことを確認し、published dependency
    が実際に何へ resolve したかを CI log に machine-checkable な証拠として
    残す — gh#110)。Private upstream comparison is explicitly **SKIPPED** in this workflow;
    this is not a passing comparison. `trusted-parallax-comparison.yml` runs
    `scripts/clone_parallax_pinned.sh`, the shared host suite, and
    `scripts/check_parallax_comparison_ran.py` only on trusted main push/manual
    events behind the `parallax-comparison` environment. Its token must be an
    environment secret; missing credentials fail the trusted lane.
    New main revisions supersede older comparison runs, including approval
    waiters; the replacement still requires environment approval. The
    concurrency group is per ref, so a manual dispatch from another branch
    does not cancel the main comparison. Re-running an older main comparison
    joins the same group and cancels a newer pending one, so re-run the
    latest instead.
    Android unit-test resource roots include `shared/src/commonTest/fixtures/`
    and `ios/BeidTests/Fixtures/venue-bundle-conformance/`. Non-documentation
    changes under either root run Android checks, including on merge groups;
    the iOS fixture root also continues to run iOS and SwiftLint checks.
    A separate `actions/cache` restores only the two Robolectric SDK jars in
    Gradle's dependency cache before the build and saves after successful jobs,
    including PRs. Its key and paths derive from `robolectricSdkVersions`;
    setup-gradle's PR cache remains read-only. Only `org.robolectric:android-all-instrumented`
    resolves from Google's Maven Central mirror first, then Central when absent.

  - SwiftLint runs `scripts/lint.sh` and `scripts/check_lint_fixtures.py` in
    the digest-pinned SwiftLint 0.65.0 image with its Linux SourceKit runtime.
    The same hosted job proves both lint fixtures: SwiftLint must exit 2,
    every fail marker must match its line and rule exactly, and the pass fixture
    and application must have zero violations. The checker itself exits 0
    only for that expected negative result; other exits or report drift fail.
  - repository sanity: the XcodeGen YAML, the JSON and structure of the
    TestFlight notes, and the contract tests of `scripts/`
    (`python3 -m unittest discover -s scripts/tests -t .`).

  - **`.github/workflows/pr-ci-lab-cli.yml`** — `beid-lab-cli build and test`
    runs `swift build -c release` and `swift test` on standard `macos-26`
    with Xcode 26.5. The job is created on every PR, including drafts, so its
    required context always reports. A small `Classify paths for lab CLI lane`
    job runs the same collection step and `scripts/ci_change_filter.py` as
    `Determine changed paths`, and the lane has a job-level `if:` on its
    output. On pull requests and on `merge_group` it is skipped (reported as
    skipped) only when classification succeeded with `labcli=false` and
    `error=false`, and temporarily on pull requests into `main` that leave the
    build to the queue (see "Temporary simulator test hold on main").
    App and shared source code and documentation therefore ask
    for no Mac, because the package builds only from its own files and Barnard.
    Build inputs such as `ios/project.yml`, `Package.resolved`, Gradle files,
    workflows and scripts, every file of the package except its `README.md`, and
    unknown paths report `labcli`. The three files in
    `LAB_CLI_INDEPENDENT_FILES` of the classifier are the exception:
    `lint/baseline.template.json`, `scripts/ios-ui-durations.json` and
    `scripts/ios-ui-iphone-skips.txt` select every other lane, but the package,
    this workflow and its two checks do not read them. A classification job
    that failed, was cancelled or was skipped, or a missing output, runs the
    lane. Main pushes
    retain the lab path filter and always build; manual dispatch always
    builds. Repository sanity checks the Barnard pin and the rule that
    `observe` never connects on every PR and merge group. Hosted Macs are
    scarce (actions/runner-images#15291), and this rule saves one of them in
    most merge groups. This standalone package has its own lane so its result
    does not wait for the simulator suite.

  - **`.github/workflows/pr-ci-ios-macos.yml`** — `iOS simulator` is the
    hosted iOS PR gate. `pull_request` includes `opened`, `synchronize`,
    `reopened`, `ready_for_review`, `labeled`, and `closed`, with no
    path filter or draft guard.
    Adding `ci:full-ui` requests full coverage, and on `release/1.1.0` PRs
    `ci:gate-ui` requests the release gate. Other label additions run only
    an Ubuntu summary step in an isolated group, even when the PR already has
    `ci:full-ui`. Closing or merging a PR cancels its outstanding iOS run by
    entering the same PR-number concurrency group. Both inactive event types
    expand a single matrix row named `iOS simulator (inactive)`. Only active
    events expand a row named `iOS simulator`. The inactive row has no checkout,
    test or artifact step.
    A `Classify paths for iOS lane` job runs the same collection step and
    `scripts/ci_change_filter.py` as `Determine changed paths`; the lane has a
    job-level `if:` driven by an independent `ios` output. Documentation-only
    PRs and PRs limited to Android app sources/resources skip macOS work;
    `iOS simulator` is a successful aggregate with an explicit classifier-skip
    summary only when classification succeeded with `ios=false,error=false`. The only
    non-documentation exclusions are `android/app/src/**` (after build-input
    rules) and the standalone `tools/beid-lab-cli/**`.
    On a PR update, classification compares the event's base and head. A PR
    that only edits `docs/delivery-ci.md` skips the iOS build and still runs
    Repository sanity. If the PR also changes
    UI tests, a final commit that only edits this document still requires iOS
    evidence. On a synchronize event the planner can carry an earlier execution
    under the rules below. Otherwise it builds and tests the new head.
    `android/settings.gradle.kts` includes only `:app` and `:shared`, with the
    latter mapped to `../shared`; `shared/build.gradle.kts` has no dependency
    on `:app`. `ios/project.yml` invokes only the shared Swift Export task,
    while `android/app/build.gradle.kts` depends on shared in the other
    direction. Gradle configures app even for that shared-only task, so app
    build inputs still run iOS: build/settings scripts, `gradle.properties`,
    `proguard-rules.pro`, other configuration inputs, any `*.gradle(.kts)` and
    `buildSrc`/`build-logic` paths. App paths outside `src/**` run conservatively.
    No app source/resource is currently read by the build scripts during
    configuration; adding such a read must also add a build-input rule before
    the source/resource exemption.
    There are no other Android-only modules or version catalogs today.
    New Android modules and catalogs are unclassified and run iOS.

    iOS-affecting inputs include `ios/**`, `shared/**`,
    `android/build.gradle.kts`, `android/settings.gradle.kts`,
    `android/gradle.properties`, `android/gradlew`, `android/gradle/wrapper/**`,
    and any version catalog (including `android/gradle/libs.versions.toml`).
    Workflow and script changes run conservatively, including the iOS workflow,
    classifier, JDK resolver, XcodeGen downloader/generation guard and simulator
    helper. Documentation retains the shared classifier's existing definition
    (`docs/**`, `.md`, `.mdx`, after force-all build-input rules; in
    `tools/beid-lab-cli/` only its `README.md`).
    Unknown or malformed paths, empty lists, renames, deletions, missing or
    unrecognized API file metadata, truncated comparisons and API errors run
    iOS. Compare pagination is by commit; file metadata is validated only on
    the first page, which contains all changed files (up to the 300-file cap).
    Later pages without a files array do not force iOS to run. A missing,
    malformed or empty first-page file list and the 300-file cap still run iOS.
    Rename and deletion metadata forces only iOS to run. The lab CLI lane
    classifies both the current and the previous path of a file. Failed classification or a missing iOS output also runs iOS.
    The lane uses `!cancelled()` so a superseded run does not start a macOS job.
    Main pushes retain their iOS/build-input path filter (including catalogs,
    classifier and generation guard). A matching push reports the full iOS result
    and can credit a preceding merge-queue run on the identical commit. Manual
    dispatch executes the full suite. The nightly run of main has its own workflow. All three workflows' concurrency groups include event name
    and ref (or PR number). A queue ref identifies its entry, so queue runs,
    PR synchronizations, main pushes, nightly and dispatch runs cannot cancel
    each other; same-event/ref superseded runs still cancel.
    The two classification jobs have their own names, distinct from
    `Determine changed paths`, because required contexts are keyed by job name;
    do not add them to the required list.
    All PR build lanes check out `github.event.pull_request.head.sha`
    explicitly; other events check out `github.sha`. On `merge_group`,
    GitHub defines `github.sha` as the merge-group head SHA and `github.ref`
    as its ref, so the existing checkout expression builds the merge result
    rather than a PR head. See [GitHub's event reference](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#merge_group).

    The `xcode-27` image uses `/Applications/Xcode_27.2.app` and
    requires the iOS 27.2 runtime. `scripts/ci_simulator.py` creates a new
    simulator for each job and returns its UDID. The build job targets that
    UDID and defers boot until the build succeeds. It waits for boot to finish
    before enumerating tests. Cleanup targets only the owned device, even on
    failure. Build-for-testing keeps Swift in
    Debug with `SWIFT_OPTIMIZATION_LEVEL=-O` and selects Release Kotlin/Native
    with `BEID_KMP_BUILD_TYPE=Release` for the Beid target's Gradle invocation.
    Smoke runs the checked-in UI list and `BeidTests` minus the three deferred suites in `scripts/ios_ui_smoke.py`; full runs all unit tests and the selected UI inventory.
    Deferred coverage paths, uncertain classifications, and the `ci:full-ui` label
    select full mode. Merge groups, main pushes, nightly and manual events
    also select full mode. On release/1.1.0 pull requests in full mode and its
    merge groups, the UI shards run the methods in
    `ios/ci/release-ui-gate.json`. All unit tests run. The full compiled UI
    inventory stays in the manifest and the aggregate verifies exact shard
    membership against the checked-in gate. Add `ci:gate-ui` to a release PR
    to request the 17 UI tests and all unit tests even on smoke or independent
    paths. Gate runs use two UI shards and one unit job after the build.
    On the first workflow attempt of a release/1.1.0 pull request running
    the 17-test gate, a Class A failure can repeat its original lane once on a
    new simulator in the same job. Class A means an app launch or termination
    failure reported by the runner, a simulator boot failure with an explicit
    boot diagnostic, or a test host stall reported before any test body
    starts. Before the retry, the job uploads the original summary, test tree,
    boot log and classification as `ios-original-<attempt>-<lane>`, writes an
    `Original XCTest failure` warning and lists the first failures in the job
    summary. The retry step accepts only a lane whose every failure is Class A;
    the retry must pass with no failure diagnostics. The aggregate rechecks the
    original classification, the new simulator, the run, the head and both
    case inventories, and names recovered lanes in its message. A recovery
    still counts as a first failure.

    Assertion failures (`XCTAssert*`, `XCTUnwrap`, `XCTFail`), expectation
    waits, test or step timeouts, hangs, Class B XCTest diagnostics, unknown
    diagnostics and incomplete evidence never retry and fail the gate. Merge
    groups, explicit full runs, main, nightly, manual and pre-TestFlight runs,
    and every later workflow attempt fail on the first failure. There is no
    Class B retry and no quarantine list.

    An explicit `ci:full-ui` label (including when both labels are present),
    main queue, nightly or manual full run covers the complete UI inventory. On `merge_group`, the optional
    classifier is skipped and the required iOS job always executes, including
    documentation-only changes. This reuses the existing non-PR condition and
    guarantees full-suite evidence for the merge result. The existing run-name
    expression also displays full because only PR events can select smoke.
    Mode is selected once from the event and its SHA-pinned changed paths.
    The summary records the selected mode, per-bundle counts and
    summed xcresult Test Case durations (numeric `durationInSeconds` or the
    human-readable `duration`, excluding suite totals, not elapsed wall time).
    Missing duration evidence fails verification rather than reporting zero.
    The list stays outside all XcodeGen source roots, rejects empty/duplicate
    entries, and repository sanity checks every method against its Swift class.
    Smoke selection includes `-only-testing:BeidTests` and one exact UI method
    argument per entry. The structured xcresult summary must contain nonzero
    tests, consistent counts and a passing result. The execution ledger must
    match the selected unit and UI case IDs and their expected skips.

    Job graph: the optional classifier feeds `Plan iOS test jobs` (Ubuntu),
    then `Build iOS test bundles` (`xcode-27`). Smoke builds and runs its tests
    in that one macOS job. Full builds both bundles once, enumerates them with
    `xcodebuild -enumerate-tests`, then transfers a tar containing `Build/Products`
    and its `.xctestrun` to a matrix: one `unit` job and `ui-1` through `ui-N`.
    Each matrix job owns a fresh simulator, DerivedData and result bundle, uses
    `-xctestrun` without a project/package resolution, and disables Xcode's own
    parallel testing. Tar preserves executable permissions and symlinks. Before
    extraction, SHA, full Xcode version/build, SDK and architecture must match;
    absolute DerivedData/checkout references in `.xctestrun` are relocated.
    The matrix starts only after build finishes, has `fail-fast: false` and
    `max-parallel: 6`, and the iOS macOS jobs use the `xcode-27` label.
    Both macOS jobs (build and test lanes) turn off Spotlight indexing with
    `sudo -n mdutil -a -i off` as their first step and print `mdutil -a -s`;
    the step takes no pull request input and only warns if it cannot run.
    The full UI suite defaults to five UI jobs and one unit job on every
    event. With five macOS runners, one of the six jobs waits for a slot.
    Only manual dispatch can select four UI jobs via `ui_shards` for a
    same-revision comparison. The planner accepts only four or five as
    inputs. The release gate still uses two UI jobs.

    The shared manifest generator, `scripts/ios_ui_smoke.py shards`, accepts
    counts from 2 through 5. The single-runner nightly uses `--count 2`
    to build its full-suite manifest. The generator balances methods longest-first using
    `scripts/ios-ui-durations.json`. The weights use the inclusive 75th
    percentile of passing hosted iPhone case durations in `test-tree.json`
    to account for slower runs. The table records the sample runs, skip
    weights and estimates for consolidated cases. A new or changed test may use a projected
    weight until a hosted run measures it.
    Methods missing from the table get a 20-second weight. Identifier ordering
    and the lowest shard index break ties, so every new
    test is assigned exactly once. Runtime UI enumeration must also equal the
    current Swift source inventory. The twenty-eight iPhone exclusions (portrait and
    landscape Records navigation, the open-row mark in Records, the seven tests of the
    newest record that opens beside the Records list, the three checks of Now's centered group,
    the three large Sensing panel tests, which need 744 points,
    the three wide-window tests of the Welcome and Bluetooth denied buttons,
    the five full-screen venue broadcast tests,
    the landscape primary flow, system window resizing, and
    the Sensing side-by-side layout and system rotation tests, which need a window at
    least 600 points wide) in
    `scripts/ios-ui-iphone-skips.txt` remain selected and must have result nodes;
    they must report their deliberate iPhone Skipped status. An unexecuted
    excluded case may omit duration (counted as zero); passed cases require it.
    Debug Simulator unit exclusions are listed with reasons in
    `scripts/ios-unit-debug-simulator-skips.txt`: guestFirst onboarding, the
    Release-only demo-mode assertion, and the opt-in local reference-operator
    integration (not configured in CI). Both modes keep these tests selected;
    each must exist and report Skipped. A listed test that passes fails as stale.

    The exact required name `iOS simulator` belongs to the Ubuntu
    aggregate. Full requires successful plan/build/matrix jobs, every expected
    shard artifact, and no repeated or unassigned UI case. Every enumerated test
    is checked; anything not on the per-environment skip list must pass. Missing, failed,
    cancelled or unexpectedly skipped jobs/cases fail the aggregate. Smoke
    requires build/test success in its one job and its exact execution ledger.
    On ready-for-review the workflow waits behind any active execution and can
    report a completed result from the same PR, head and mode. A recorded
    failure still fails the check. After a carried failure, select **Re-run all
    jobs** to run planning again and execute the tests. Retrying only the
    aggregate keeps the original plan and reports the same failure. Adding
    `ci:full-ui` requests a fresh run;
    later pushes with that label also require fresh full execution.

    The iOS classifier and planner check out the event's base SHA. Only the
    trusted base supplies the receipt lookup, path policy and mode checks.
    Pull-request changes to those tools or the iOS workflow require fresh
    execution. The aggregate validates carried evidence with the same base
    code. Fresh builds and tests still use the PR head.

    On synchronize, the planner looks up this workflow's original run and jobs
    through the read-only Actions API. Both revisions must belong to the same
    repository, PR and branch. The source plan must record the same base SHA,
    its tested head, requested mode and GitHub's synthetic PR merge SHA.
    The planner checks the parents of both synthetic commits and requires the
    workflow file to have the same Git blob at both revisions. The first attempt must have completed
    its build, tests and successful execution ledger. A previous inherited result
    cannot serve as evidence. The comparison from the tested SHA to the new head
    must prove direct ancestry and contain fewer than 300 files, all added or
    modified. Allowed changes are independent documentation, Android app sources
    or standalone lab CLI inputs, subject to the iOS build-input checks. PRs
    changing build inputs or CI code use fresh execution. The cumulative PR
    may change Swift app/test sources, shared Kotlin sources and independent
    paths. Forks, incomplete metadata and lookup
    failures and base revisions without the lookup helper fall back to fresh
    execution. The check name for unrelated labels and closed events is selected
    solely from the webhook payload, independently of skipped jobs. The check summary names the current
    head, tested SHA, run, attempt and mode. An explicit classifier skip remains
    a separate outcome. Merge groups and manual runs always execute.
    A source run from before base provenance was recorded
    can only satisfy an identical-head ready check.

    On the first attempt of an ordinary push to `main`, the planner looks up the
    latest run of this iOS workflow for the same commit on the repository's main
    merge queue. It must have succeeded before the push run was created. The
    successful queue attempt's job list must show a passing build-for-testing,
    unit lane, every UI shard and the aggregate's execution-ledger check.
    When GitHub re-runs failed jobs, it lists retained successes with new job
    IDs and the new attempt number. The queue aggregate never combines those
    retained lanes with re-run lanes, so such an attempt does not pass and the
    push executes the suite itself. The push aggregate links to the successful
    queue attempt and the push starts no macOS jobs. An unsuccessful
    queue run, a different SHA, an older serial workflow, incomplete evidence
    or an unavailable API causes fresh execution. **Re-run all jobs** on the
    push also executes the suite. This takes effect on main after the release
    workflow merges into main.

    Both modes upload `ios-evidence-<attempt>-<lane>` artifacts: enumeration,
    manifest, xcresult tree/schema/summary, per-case durations, and build logs/
    phase timing JSONL where applicable (14 days). Full product tar is a
    separate `ios-products-<attempt>` artifact (3 days), never a cache. A shard
    retry uses the artifact name reported by its build job. The aggregate uses
    the most recent evidence for each lane within the same run. It requires
    evidence from the actual build attempt and rejects lanes older than that
    build.
    A failed full-mode UI test or result check also uploads
    `ios-xcresult-<attempt>-<shard>` for seven days when Xcode has written a
    bundle and its compressed archive fits within 250 MiB. A test step reaching
    its time limit can leave a partial bundle. Runner loss or expiration of the
    whole job can prevent upload. The aggregate reads only structured evidence.
    After a full build, **Compare proposed UI test selection** publishes
    `ios-ui-selection-<attempt>` for 14 days. The report records the proposed
    screen and test-file matches, additional estimated seconds above smoke,
    the final candidate IDs, and any observed failures outside either set.
    The hand-written `VIEWS` and `TEST_FILES` tables match changed screen and
    UI test sources. Unmapped iOS inputs (including shared helpers), missing
    or malformed changed-path data, renames/deletions flagged by the collector,
    or an estimate over 25 additional minutes expand the final proposal to the
    full UI inventory. The report retains the original matches so a fallback
    can be distinguished from what the mapping itself covered. Expected iPhone
    skips remain listed at zero cost. Missing shard results are marked as
    incomplete evidence and do not alter the proposal. This Linux job runs
    after the full test jobs when the full build succeeded, including when
    tests failed. Smoke runs skip it. It has its own check result and the
    required iOS check has no dependency on it.
    Use “Re-run all jobs” to recreate expired artifacts.
    `scripts/ios_ci_timing.py` timestamps SPM resolution,
    KMP script start/end, and the observed Swift compile window. That window
    includes overlapping/link work; `-showBuildTimingSummary` in `build.log`
    gives actual task durations. Job timeouts are 50 minutes for build/smoke and
    55 per full test job, including diagnostic upload and cleanup. A release gate pull request's first attempt allows 115 minutes as containment for one Class A retry; the boot step has a 10-minute limit and structured result collection 5 minutes, so a stalled boot or collection ends early. Its p90 is not yet measured. The 35-minute build budget is split between pinned Swift package resolution
    (7 minutes) and build-for-testing (28 minutes). The wrapper stops its own
    process group one minute before each step limit, records the phase and
    elapsed time with exit 124 and keeps the log lines that it has read so far. A failed or cancelled step triggers an immediate upload of
    available logs and timings to `ios-build-diagnostics-<attempt>` before
    simulator cleanup. An unresponsive or lost runner may prevent any upload.
    The limits contain stalls. They do not establish why resolution stopped.
    The other step limits are 10 minutes for smoke tests,
    and 40 for the full-mode unit lane. PR #967's four UI shards each planned
    about 28 minutes of test-case time. The 45-minute UI step limit is timeout
    containment for slow hosted `xcode-27` runs like #965 ui-3 and #967 ui-4,
    which hit 40 minutes on 2026-11-27, and leaves time for evidence and cleanup.
    On 2026-11-25 single tests stalled for 2 to 5 minutes on hosted runners,
    exhausting a 30-minute shard limit after two stalls. Hosted full and smoke
    timing and artifact portability still need measurement on the final SHA.

    ### Hosted UI query timeouts

    [Issue #949](https://github.com/levarac/beid/issues/949) tracks
    `Failed to get matching snapshot: Timed out while evaluating UI query.`
    and the equivalent message with `snapshots`. Named XCTest activities
    mark the demo advances, screen transitions and assertions in the reported
    test paths. Open the original result's activity log to identify the last
    started operation and record the query or screen in the issue.

    The aggregate accepts evidence from exactly one workflow attempt. Every
    lane, including the build, must come from the attempt being checked, so
    **Re-run job** or **Re-run failed jobs** on one UI lane leaves the check
    red. Before running the workflow again, retain the first failing job link,
    manifest, structured result and raw `.xcresult` and save a copy with their
    SHA-256 digests. Then select **Re-run all jobs**. Record a query timeout
    that passes on the next attempt as a recovery in #949 and leave it out of
    the consecutive clean-run count. Assertion failures, launch or termination
    errors, and missing evidence follow the normal failure investigation.

    On pushes to `release/1.1.0`, `ios-release-cache-seed.yml` populates the
    Gradle distribution, KMP dependencies and SwiftPM checkouts with the same
    cache keys and paths as the PR build. It also builds the arm64 Debug
    Simulator products with Release Kotlin and Swift optimization `-O`. It
    saves a separate compiler CAS snapshot at most once per toolchain and ISO
    week, and a Kotlin Swift Export snapshot for each complete input digest.
    The Xcode phase permits export installation only on a GitHub-hosted
    Actions runner. Local, device and self-hosted builds use Gradle.
    The seed checks all five entries against GitHub's release-ref cache index,
    including the archive version for the action's input paths and compression.
    A dependency restore miss triggers population. Dependency saves are
    independent of optional CAS or Swift Export packing failures.
    A snapshot key ends with the SHA-256 of its archive. Using that digest
    requires a matching key and compatible version in the release index.
    The Actions restore step first extracts the outer cache archive. The digest
    check authenticates the inner payload after that extraction. Consumers
    belong only in disposable, unprivileged GitHub-hosted PR jobs.
    The export fingerprint
    also covers the Gradle artifacts, shared sources, Xcode project, host tools,
    SDK and JDK. Test bundles, results and DerivedData are excluded.

    PR builds targeting `release/1.1.0` only restore these five cache families.
    Compiler restore keys retain the exact toolchain prefix across weekly
    snapshots. The Swift Export prefix additionally requires an exact
    Kotlin input fingerprint, including resolved dependencies. Before enabling
    either one, the build checks the selected cache key against GitHub's
    release-scoped listing and verifies the complete archive against the SHA-256
    in that key. A missing entry, unavailable index or digest mismatch falls
    back to the regular build. A change to an individual Swift compiler input
    produces a new compiler key inside CAS. The normal build-for-testing,
    enumeration, per-case verification and required aggregate still run.

    The benchmark stored 124,823,225 bytes of compressed CAS and 3,592,270
    bytes of Swift Export, about 1.2% of a 10 GiB limit combined. Its Gradle distribution,
    broader v1 KMP cache and SwiftPM checkouts took another 1.63 GB. Record the
    dependency-only v2 KMP size from the first release seed.
    When a measurement finishes, retain its timing and case receipts, list
    caches with `gh cache list --ref refs/heads/BRANCH --limit 100`, and
    delete the measurement branch's entries by verified cache ID. The
    measurement owner coordinates cleanup with the maintainer authorized
    to remove those entries. Release and main entries remain available to PRs.

    Dependency caches are limited to downloaded Gradle module files in
    `~/.gradle/caches/modules-2/files-2.1`, Kotlin/Native host tools in
    `~/.konan/dependencies`, and SPM
    checkouts/repository objects under the stable runner-temporary
    `beid-spm/SourcePackages` path. KMP keys include Gradle catalog/wrapper,
    Kotlin declarations/build configuration, Xcode build, SDK build, JDK and
    runner architecture; SPM keys include `Package.resolved`, Xcode build and
    architecture. There are no prefix restore keys. SPM resolution uses the
    resolved file, and build-for-testing disables automatic package resolution.
    The iOS build separately restores Gradle distributions from
    `~/.gradle/wrapper/dists` using an exact OS, architecture, wrapper JAR and
    wrapper properties key. It invokes the checked-in wrapper before building
    and saves a new distribution immediately. A hit avoids the distribution
    download. A cold or evicted entry still requires a successful download,
    with one retry and the checksum from the wrapper properties.
    Build products move only through the artifact of the run's latest build
    attempt. Test results, DerivedData and execution ledgers are never cached.
    With the main merge queue enabled, the merge step is to add the PR to
    the queue after its required PR checks pass. A completed full-mode pass of
    `iOS simulator` on the queue's exact merge result satisfies the full-suite
    merge requirement; a PR smoke pass or path-classifier skip does not supply
    that evidence. Queue runs never skip the iOS job for paths. For an earlier
    full run before queueing, update the PR and then add `ci:full-ui`;
    `labeled` triggers a run on that head. Re-runs preserve the event's labels.
    If classification skips that PR run, dispatch the workflow on the same
    branch head for pre-queue full evidence. The workflow works before the
    label is created; label creation and queue settings are separate.

    Unsigned Release device compilation (`CODE_SIGNING_ALLOWED=NO`) remains
    in `main-ios-release-build.yml` on main push/manual dispatch, using
    `xcode-27` with Xcode 27.2. It is not a PR status check or a signing/delivery lane.

  - **Xcode Cloud** — keep `PR Build & Test` paused. Hosted iOS now performs
    the build plus unit/UI smoke role on ordinary iOS-affecting PR heads and
    the full UI role on labeled PR heads,
    without signing secrets;
    the old ASC file exclusions no longer determine whether hosted evidence
    is required. This does not replace trusted Internal/Release delivery,
    signing or real-device BLE tests. ASC workflow settings are operator-owned
    and are not changed by this CI migration.

  Trigger, head checkout, hosted runner and secret boundaries are guarded by
  the contract tests in `scripts/tests`.

  To run the script tests locally, install PyYAML
  into the active Python environment (a virtual environment is suitable):

  ```sh
  python3 -m pip install PyYAML==6.0.2
  python3 -m unittest discover -s scripts/tests -t .
  ```

  Required status checks on main: `Determine changed paths`,
  `Android build`, `SwiftLint`, `Repository sanity`, `iOS simulator`, and
  `beid-lab-cli build and test`. Android, lint and lab CLI may legitimately be
  skipped by their changed-path classifier; the iOS aggregate validates and
  reports its classifier skip as success. A skipped required check counts as
  passing. Do not require the
  delivery, trusted comparison or Release compilation jobs, nor the
  release-notes metadata warning.

  The merge queue is active on `main` (ruleset `main merge queue`, id
  25775126, enforcement `active`): merge method `merge` (merge commit), build
  concurrency `1`, Only merge non-failing pull requests enabled, status check
  timeout `120` minutes, and merge limits minimum/maximum `1` PR, with the six
  required status checks above sourced from GitHub Actions. Merge commits are
  allowed in repository settings. Queue build concurrency is one to limit
  concurrent full macOS suites; it does not serialize jobs within a run. Pull
  requests enter the queue instead of being merged directly. See [GitHub's merge
  queue settings](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/configuring-pull-request-merges/managing-a-merge-queue).
- GitHub does not require an approving review, and the independent review of KMP
  changes is [suspended](review-gate-suspended.md).

### Offline report for saved full UI shards

Run `python3 -m scripts.ios_lifecycle_report saved-job-directory` to write a
JSON report to stdout. The command covers shards from the entire UI suite
(`ui_scope: all`), including older full manifests without the scope field.
It expects a simulator on iOS 27.2. Add `--ios-version 27.0` for shards saved
from older runs on iOS 27.0; the command then rejects evidence from iOS 27.2.

Use a separate directory for each job. Save the Actions API job response as
`job.json` and the timestamped job log as `job.log`. Save the API metadata for
`ios-evidence-<attempt>-<shard>` as `structured.json` and its original
download ZIP as `structured.zip`. For a failed job, also save the metadata
and original ZIP for `ios-xcresult-<attempt>-<shard>` as `bundle.json` and
`bundle.zip`. The ZIP bytes must match the digest in both the metadata and
the job's upload log. Use the artifact ZIP download endpoint to retain those
bytes. Downloading only the extracted files or repacking them loses this
evidence.

- `comparison_candidate` identifies a failed shard with a complete test
  inventory and matching diagnostics in the summary and test tree. Every
  failure must have the same app launch or termination signature from
  `ios_first_failure.py`.
- `ordinary_failure` retains failures with mixed diagnostics, assertions,
  incomplete evidence, or an interrupted job.
- `clean_shard` confirms a successful shard from its structured ZIP, with
  every selected case passed or skipped as expected. A success with
  insufficient evidence is `unverified`.

The report includes the original job conclusion alongside the disposition.
Exit zero indicates the command emitted a report. The archive is inspected
in place and the command starts no tests or Actions jobs.

### Delivery security boundary

TestFlight delivery runs only through Xcode Cloud Internal Build / Release Build.
The legacy `internal-testflight.yml` and `release-testflight.yml` Actions
workflows are removed. `scripts/gha/build-and-upload-ios.sh` remains a tested
operator helper with no Actions entrypoint. Reintroducing a signing-host fallback
requires a separate private repository and an owner decision; never reconnect a
persistent signing host to this public repository.

`internal-google-play.yml` uses disposable `ubuntu-24.04`, the
`google-play-internal` environment, `GHA_ANDROID_DELIVERY == on`, and
push/manual events on `main` and `release/*`. Configure required human
reviewers and allow only those branches in the environment. Store `PLAY_KEYSTORE_B64`,
`PLAY_SERVICE_ACCOUNT_JSON_B64`, `PLAY_KEYSTORE_PASSWORD`, and
`PLAY_KEY_PASSWORD` only as environment secrets. The private Parallax token
belongs only to `parallax-comparison`, with required reviewers and a
`main`-only branch policy.
Environment names in YAML do not create protection rules automatically.

During public cutover, keep Actions disabled and all Xcode Cloud workflows
paused while the owner detaches repository/organization persistent runner
access, removes repository-wide delivery secrets, configures environments,
restricts allowed Actions and requires SHA pins. The Xcode Cloud PR workflow
must remain paused until a credential-free fork boundary is verified; public
PR code is covered by the hosted Actions simulator lane. Internal/Release
workflows may resume only after repository linkage and trusted start conditions
are read back. Saving full Xcode Cloud workflow attributes before PATCH is
mandatory because omitted start conditions can be removed by an update.

These are operator settings gates, not completed by this code change. Attachment
review, exact-head CI, and the owner's transfer/publication approval are also
required before cutover. Workflow default token permissions must be read-only,
with PR-review approval disabled; fork approval must cover all external
contributors. Only the metadata-only `pull_request_target` comment job receives
`pull-requests: write`, and it never checks out repository code.

### Android delivery

The [protected Android workflow](google-play.md#when-a-build-reaches-internal-testing)
builds and signs the AAB for Google Play internal testing after human approval.
It accepts pushes changing `what_to_test.json` or `what_to_test.android.json`
and manual runs on `main` or `release/*`. Release branches must match the
Android version before signing. Workflow or script edits alone do not trigger
delivery. The resolver selects the job-installed
JDK 17. Environment credentials are materialized under `RUNNER_TEMP` with
restricted file permissions; values must never appear in logs.

### Delivery notes and versioning

- **TestFlight notes**: on `release/*`, edit `release_notes.json`. On
  other branches, edit `what_to_test.ios.json` if present or the shared
  `what_to_test.json` otherwise. The latter currently contains `en-US`
  and the release file contains `en-US` and `ja`. Use short, plain
  instructions for this build. The Xcode Cloud hook writes
  `ios/TestFlight/WhatToTest.<locale>.txt`. Confirm tester visibility
  separately. App Store What's New requires its own update.
- **Android** uses its own platform override or the shared default for
  Google Play notes. Publication requires owner approval.
- **Versioning**: `MARKETING_VERSION` lives once, in `ios/Version.xcconfig`,
  which `ios/project.yml` makes the base of every build configuration (the
  project is xcodegen-generated — never hand-edit the `.xcodeproj`). A
  version bump edits that file only. Xcode Cloud builds use the Xcode Cloud
  run number. `CURRENT_PROJECT_VERSION` in the same file remains an inert
  placeholder (`1`) — leave it, never bump it per build.
- **"Uploaded" ≠ "delivered"**: a build can be `VALID` in App Store
  Connect yet reach no tester. Internal builds auto-deliver to the "Dev"
  TestFlight group via the ASC workflow post-action (configured
  2026-07-23; permanence re-confirmed per issue #37); verify group
  assignment through `GET /v1/betaGroups/{id}/builds` (the reverse
  direction reads empty for internal groups).
- **ASC GUI is the source of truth for workflow settings** — they are not
  in this repo and can drift from the docs. When observed behavior
  contradicts `docs/xcode-cloud.md`, trust App Store Connect, then update
  the doc with a new verification date.
- Follow the [shared and Android-only release branch rules](xcode-cloud.md#release-branches-and-store-submission-procedure).
- **Code signing / team ID**: `DEVELOPMENT_TEAM` in `ios/project.yml` is
  the maintainer's personal Apple Developer team. To build on a device
  with a different account, change the team locally (Xcode signing pane
  or a local `project.yml` edit + `xcodegen generate`) — but **never
  commit a team-ID change**. PRs that touch `DEVELOPMENT_TEAM`, bundle
  identifiers, or signing settings are rejected unless the maintainer
  authored them.

### Nightly main iOS tests

`.github/workflows/main-ios-nightly.yml` tests the head of `main` at 17:23 UTC
(02:23 JST). `release/1.1.0` is no longer observed. PRs, main pushes, queue entries and manual
checks keep their existing triggers. One concurrency group serializes the
nightly observations. GitHub may delay a schedule or runner assignment.

The Ubuntu planning job resolves `main` once. A 30-day observation
artifact records the branch, commit, run ID and attempt before the decision
or any macOS work. Even a skipped or failed test night therefore records the
observed head. An unchanged head skips, including after a failed night but not after a held one (below). On the first scheduled run, a confirmed head change or an
unreadable previous observation, the planner looks for a successful full pass at
that SHA. It compares the compiled enumeration, full manifest, unit and UI
case ledgers and the pinned commit's expected skip lists. Prior sharded runs must
retain all evidence and successful jobs from one attempt. A previous nightly
proves the SHA it pinned, which can differ from the event SHA that GitHub
records. The preceding scheduled run is identified by workflow run number, which is unchanged on retries.
When the preceding run or its observation is missing, expired or unreadable, the planner
records the reason and checks for an exact full pass before starting or skipping macOS.
Without verified full evidence it runs the suite that night, before the next night
can see an unchanged head.
A retry of an observed night reuses that run's pinned commit. A retry without
its original observation stops so that it cannot test a moved ref.

The first step on the Mac after the workflow checkout reads the hosted image
version with `scripts/ios_simulator_hold.py`, as the PR workflow does. On the
held image the night ends there with a successful run. Its summary and a warning
say HELD, and an artifact `main-held-<attempt>` marks it. A held night builds
nothing, runs no test and publishes no `main-full-<sha>` artifact, so its green
result is not full evidence. After a held night, unchanged `main` is not skipped
as unchanged: the night looks for complete evidence of the same commit and runs
the tests when there is none. Only the marker of the run's latest attempt counts.

On a test night a single standard hosted `xcode-27` runner builds the pinned commit,
enumerates both compiled bundles and executes all their methods serially.
The PR workflow distributes full tests across jobs. The nightly uses
the same Xcode, validators and expected skip lists and verifies
the complete runtime inventory against the result tree. The six iPad-only UI
tests in `scripts/ios-ui-iphone-skips.txt` stay skipped on its iPhone simulator. The macOS job has
a 300-minute limit, including setup, the 55-minute build/enumeration limit,
the 210-minute test limit and evidence upload. A passing evidence artifact
contains the pinned SHA in its name and manifest, and the attempt that produced it
in `execution.json`. It counts only while that attempt is the run's latest, successful one. A test
failure, a case count mismatch or a failed verification prevents publication. An attempt that
is cancelled after its upload leaves an artifact behind, which never counts.
The observation remains distinct from the successful execution evidence.

09:00 JST is the reporting target. The first activated nightly must establish
its actual completion time, including scheduling, runner waits and uploads.
