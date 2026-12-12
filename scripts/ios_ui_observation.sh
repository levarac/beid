# Sourced only by hosted test steps on disposable simulators. Keep stdout
# clean for test output and never replace the test's exit status.
case "$2" in
  smoke|ui-*) ;;
  *) return 0 ;;
esac

observation_log="$CI_OUTPUT_ROOT/uikit-observation.log"
if ! xcrun simctl spawn "$1" defaults write -g UIObservationTrackingLoggingEnabled -bool YES; then
  echo "UIKit observation tracking unavailable" > "$observation_log" || :
  echo "::warning::Could not enable UIKit observation tracking" >&2
  return 0
fi

# Stream debug events while the test is still running. They may not persist
# until a post-failure log query. Limit only the observer's output to 8 MiB.
(
  ulimit -f 8192 || exit 1
  exec xcrun simctl spawn "$1" log stream --style compact --level debug \
    --predicate 'subsystem == "com.apple.UIKit" AND category == "ObservationTracking"'
) > "$observation_log" &
observation_pid=$!
stop_ui_observation() {
  if ! kill "$observation_pid" 2>/dev/null; then
    echo "::warning::UIKit observation stream ended early" >&2
  fi
  wait "$observation_pid" 2>/dev/null || :
}
trap stop_ui_observation EXIT
