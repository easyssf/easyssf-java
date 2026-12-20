#!/usr/bin/env bash
# Runs the automated conformance tests (README.md "Automated tests"): the plans of the OpenID
# conformance suite against the Spring Boot receiver under test, with the suite started by
# Testcontainers. Builds the modules the tests depend on from the sources, so that the receiver
# under test is the one of the working tree, and reports the result of every plan at the end.
set -euo pipefail

module="easyssf-receiver-spring-boot-conformance-tests"
latest_image="registry.gitlab.com/openid/conformance-suite:latest"
suite_port=18443
receiver_port=9444
min_java=21

module_dir="$(cd "$(dirname "$0")" && pwd)"
root_dir="$(dirname "$module_dir")"

selected=()
maven_args=()
suite_image=""
offline=false
dry_run=false

usage() {
  cat <<USAGE
Usage: $(basename "$0") [options] [plan ...] [-- <maven arguments>]

Runs the conformance tests of the receiver. Needs Docker; all four plans take about 20 minutes.

Plans (default: all):
  ssf-push    SSF 1.0, push delivery            (Ssf10PushReceiverConformanceTest)
  ssf-poll    SSF 1.0, poll delivery            (Ssf10PollReceiverConformanceTest)
  caep-push   CAEP Interop 1.0, push delivery   (CaepInterop10PushReceiverConformanceTest)
  caep-poll   CAEP Interop 1.0, poll delivery   (CaepInterop10PollReceiverConformanceTest)
  ssf, caep, push, poll, all                    the plans of a profile or a delivery method

Options:
  -i, --suite-image <image>  the suite image instead of the pinned release (\$CTS_SUITE_IMAGE)
  -l, --latest               the latest build of the suite: $latest_image
  -o, --offline              run Maven offline
  -n, --dry-run              print the Maven command and exit
  -h, --help                 this help

Examples:
  $(basename "$0")                          # all four plans
  $(basename "$0") caep                     # both CAEP Interop plans
  $(basename "$0") ssf-push --latest        # one plan against the latest build of the suite
  $(basename "$0") poll -- -Dcts.suite.port=28443

The output of Maven is kept in target/conformance-tests.log. While the tests run, the suite shows
the plans at https://localhost:$suite_port.
USAGE
}

# test_class <plan>: the test class of a plan
test_class() {
  case "$1" in
    ssf-push) echo Ssf10PushReceiverConformanceTest ;;
    ssf-poll) echo Ssf10PollReceiverConformanceTest ;;
    caep-push) echo CaepInterop10PushReceiverConformanceTest ;;
    caep-poll) echo CaepInterop10PollReceiverConformanceTest ;;
  esac
}

# select_plan <plan>: adds a plan unless it was selected before
select_plan() {
  local plan
  for plan in ${selected[@]+"${selected[@]}"}; do
    [[ "$plan" == "$1" ]] && return 0
  done
  selected+=("$1")
}

while (($# > 0)); do
  case "$1" in
    ssf-push|ssf-poll|caep-push|caep-poll) select_plan "$1"; shift ;;
    ssf|caep) select_plan "$1-push"; select_plan "$1-poll"; shift ;;
    push|poll) select_plan "ssf-$1"; select_plan "caep-$1"; shift ;;
    all) for plan in ssf-push ssf-poll caep-push caep-poll; do select_plan "$plan"; done; shift ;;
    -i|--suite-image)
      [[ -n "${2-}" ]] || { echo "$1 needs an image" >&2; exit 2; }
      suite_image="$2"; shift 2 ;;
    -l|--latest) suite_image="$latest_image"; shift ;;
    -o|--offline) offline=true; shift ;;
    -n|--dry-run) dry_run=true; shift ;;
    -h|--help) usage; exit 0 ;;
    --) shift; maven_args=("$@"); break ;;
    *) echo "Unknown plan or option $1" >&2; usage >&2; exit 2 ;;
  esac
done
((${#selected[@]} > 0)) || selected=(ssf-push ssf-poll caep-push caep-poll)

# the ports can be changed with Maven arguments, the checks below follow them
for arg in ${maven_args[@]+"${maven_args[@]}"}; do
  case "$arg" in
    -Dcts.suite.port=*) suite_port="${arg#*=}" ;;
    -Dcts.receiver.port=*) receiver_port="${arg#*=}" ;;
  esac
done

classes=()
for plan in "${selected[@]}"; do
  classes+=("$(test_class "$plan")")
done
tests="$(IFS=,; echo "${classes[*]}")"

# -am: the modules upstream are built from the sources, not taken from the local repository, where
# they may predate the working tree. -Dtest keeps their own tests from running again.
command=(./mvnw -pl "$module" -am -Pconformance verify "-Dtest=$tests" -Dsurefire.failIfNoSpecifiedTests=false)
$offline && command+=(-o)
[[ -n "$suite_image" ]] && command+=("-Dcts.suite.image=$suite_image")
command+=(${maven_args[@]+"${maven_args[@]}"})

if $dry_run; then
  printf 'cd %q &&' "$root_dir"
  printf ' %q' "${command[@]}"
  printf '\n'
  exit 0
fi

# ---- what the tests need, checked before Maven spends a minute on the build

java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! command -v "$java" >/dev/null 2>&1; then
  echo "No JDK found: set JAVA_HOME to a JDK $min_java or newer, or put java on the PATH." >&2
  exit 1
fi
java_version="$("$java" -version 2>&1 | sed -n 's/.* version "\([0-9]*\).*/\1/p' | head -n 1)"
if [[ -z "$java_version" ]] || ((java_version < min_java)); then
  echo "The build needs JDK $min_java or newer, $java is ${java_version:-of an unknown version}." >&2
  exit 1
fi

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "Docker is not running: the conformance suite is started with Testcontainers." >&2
  exit 1
fi

# in_use <port>: whether something listens on the port of this host
in_use() {
  (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null
}
# still_in_use <port>: the same, after giving the containers of a run that just ended the time
# Testcontainers takes to remove them
still_in_use() {
  local waited=0
  while in_use "$1"; do
    ((waited < 30)) || return 0
    ((waited > 0)) || echo "Port $1 is in use, waiting up to 30 s for it ..."
    sleep 2
    waited=$((waited + 2))
  done
  return 1
}
if still_in_use "$suite_port"; then
  echo "Port $suite_port is in use, probably by another run of the conformance tests: the suite is" >&2
  echo "bound to a fixed port. Wait for that run, or pass another one: -- -Dcts.suite.port=<port>" >&2
  exit 1
fi
if still_in_use "$receiver_port"; then
  echo "Port $receiver_port is in use, the one of the receiver under test. Stop what listens there," >&2
  echo "or pass another one: -- -Dcts.receiver.port=<port>" >&2
  exit 1
fi

# ---- the run

cd "$root_dir"
mkdir -p "$module_dir/target"
log="$module_dir/target/conformance-tests.log"
reports="$module_dir/target/surefire-reports"
# reports of an earlier run must not pass for the results of this one
for class in "${classes[@]}"; do
  rm -f "$reports"/*."$class".txt "$reports"/TEST-*."$class".xml
done

echo "Plans: ${selected[*]}"
echo "Suite: ${suite_image:-the pinned release (ConformanceSettings)}, https://localhost:$suite_port while the tests run"
echo "Log:   $log"
echo

started=$SECONDS
status=0
"${command[@]}" 2>&1 | tee "$log" || status=$?
elapsed=$((SECONDS - started))

echo
echo "Conformance tests, $((elapsed / 60)) min $((elapsed % 60)) s:"
for i in "${!selected[@]}"; do
  report="$(ls "$reports"/*."${classes[$i]}".txt 2>/dev/null | head -n 1 || true)"
  if [[ -n "$report" ]]; then
    result="$(grep -m 1 '^Tests run:' "$report" | sed 's/ -- in .*//')"
    if [[ "$result" == *"Failures: 0, Errors: 0"* ]]; then
      mark="ok    "
    else
      mark="FAILED"
      status=1
    fi
  else
    mark="FAILED"
    result="did not run, see the log"
    status=1
  fi
  printf '  %s  %-10s %s\n' "$mark" "${selected[$i]}" "$result"
done
if ((status != 0)); then
  echo
  echo "A module that fails prints the failures and warnings of the suite, the log of the receiver and a"
  echo "link to the log page of the suite: $log"
fi
exit "$status"
