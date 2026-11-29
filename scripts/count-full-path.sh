#!/usr/bin/env bash
#
# count-full-path.sh — FullPath coverage accounting for the integration suite.
#
# Accounting rule:
#   counted = tests tagged @Tag("full-path-coverage") whose test method name
#             matches *FullPath*SyncIntegrationTest, MINUS tests tagged
#             @Tag("gated-fallback")
#
# Outputs build/coverage/full-path-count.json:
#   { "executed": int, "skipped": int, "gatedFallback": int, "threshold": int }
#
#   executed      — counted tests with JUnit executed == true (not skipped /
#                   skipped-by-assumeTrue)
#   skipped       — counted tests that were skipped in the run
#   gatedFallback — executed tests also tagged @Tag("gated-fallback")
#   threshold     — minimum required executed count (default 9)
#
# Fails (exit 1) when:
#   executed < threshold  OR  executed != expectedCoveredInThisRun
#
# expectedCoveredInThisRun precedence:
#   1. --expected N  (the Gradle task passes -PfullPathExpectedCount /
#                     FULL_PATH_EXPECTED when supplied)
#   2. parsed build/test-results/integrationTest/TEST-*.xml discovered case count
#   3. grep -r '@Tag("full-path-coverage")' over the integrationTest sources
#
# --exclude-tag gated-fallback excludes gated-fallback tests from
# executed/skipped/expected (the accounting rule). CI runs the script twice
# (with and without it) and fails if the two executed counts are equal.
#
# NOTE: Gradle's JUnit XML report does NOT carry JUnit tags, so tag membership
# is derived from the Kotlin sources (precedence-3 logic) and matched to XML
# testcases by classname/method name.
#
# Pure POSIX sh (no bashisms) so it runs under bash (Git for Windows / Linux)
# or dash.
set -eu

REPO_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SRC_DIR="$REPO_ROOT/src/integrationTest"
RESULTS_DIR="$REPO_ROOT/build/test-results/integrationTest"
OUTPUT_FILE="$REPO_ROOT/build/coverage/full-path-count.json"
EXPECTED=""
THRESHOLD=9
EXCLUDE_TAG=""

usage() {
    cat <<EOF
Usage: $0 [--results-dir DIR] [--expected N] [--threshold N] \
          [--exclude-tag gated-fallback] [--output-file FILE]
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --results-dir) RESULTS_DIR="$2"; shift 2 ;;
        --expected) EXPECTED="$2"; shift 2 ;;
        --threshold) THRESHOLD="$2"; shift 2 ;;
        --exclude-tag) EXCLUDE_TAG="$2"; shift 2 ;;
        --output-file) OUTPUT_FILE="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "count-full-path.sh: unknown argument: $1" >&2
            usage
            exit 2
            ;;
    esac
done

case "$EXCLUDE_TAG" in
    ""|gated-fallback) ;;
    *)
        echo "count-full-path.sh: --exclude-tag supports only 'gated-fallback'" >&2
        exit 2
        ;;
esac

# The *FullPath*SyncIntegrationTest method-name pattern from D10.
method_matches() {
    case "$1" in
        *FullPath*SyncIntegrationTest) return 0 ;;
        *) return 1 ;;
    esac
}

# analyze_tags <tag> <out-class-file> <out-method-file>
#   out-class  -> simple class names carrying a class-level @Tag("...")
#   out-method -> "ClassName|methodName" entries carrying a method-level @Tag("...")
analyze_tags() {
    tag="$1"
    out_class="$2"
    out_method="$3"
    : > "$out_class"
    : > "$out_method"
    files=$(grep -rl "Tag(\"$tag\")" "$SRC_DIR" 2>/dev/null || true)
    if [ -z "$files" ]; then
        return 0
    fi
    for f in $files; do
        cls=$(grep -E '^[[:space:]]*class [A-Za-z0-9_]+' "$f" | head -1 | sed -nE 's/^[[:space:]]*class ([A-Za-z0-9_]+).*/\1/p')
        if [ -z "$cls" ]; then
            continue
        fi
        taglines=$(grep -n "Tag(\"$tag\")" "$f" | cut -d: -f1)
        if [ -z "$taglines" ]; then
            continue
        fi
        for ln in $taglines; do
            probe=$(awk -v start="$ln" 'NR > start && /^[[:space:]]*(class|fun) / { print; exit }' "$f")
            case "$probe" in
                *"class "*)
                    echo "$cls" >> "$out_class"
                    ;;
                *"fun "*)
                    mname=$(printf '%s\n' "$probe" | sed -nE 's/^[[:space:]]*fun ([A-Za-z0-9_]+).*/\1/p')
                    if [ -n "$mname" ]; then
                        echo "$cls|$mname" >> "$out_method"
                    fi
                    ;;
            esac
        done
    done
}

TMP_DIR=${TMPDIR:-/tmp}
FP_CLASS="$TMP_DIR/fp-class.$$"
FP_METHOD="$TMP_DIR/fp-method.$$"
GF_CLASS="$TMP_DIR/gf-class.$$"
GF_METHOD="$TMP_DIR/gf-method.$$"
PARSE_TMP="$TMP_DIR/xml-parse.$$"
trap 'rm -f "$FP_CLASS" "$FP_METHOD" "$GF_CLASS" "$GF_METHOD" "$PARSE_TMP"' EXIT

analyze_tags "full-path-coverage" "$FP_CLASS" "$FP_METHOD"
analyze_tags "gated-fallback" "$GF_CLASS" "$GF_METHOD"

# --- Precedence-3 expected count from the sources ---
source_expected=0
files=$(grep -rl 'Tag("full-path-coverage")' "$SRC_DIR" 2>/dev/null || true)
if [ -n "$files" ]; then
    for f in $files; do
        cls=$(grep -E '^[[:space:]]*class [A-Za-z0-9_]+' "$f" | head -1 | sed -nE 's/^[[:space:]]*class ([A-Za-z0-9_]+).*/\1/p')
        if [ -z "$cls" ]; then
            continue
        fi
        if grep -qx "$cls" "$FP_CLASS"; then
            # class-level tag: every @Test method of the class counts
            if [ "$EXCLUDE_TAG" = "gated-fallback" ] && grep -qx "$cls" "$GF_CLASS"; then
                continue
            fi
            nmethods=$(grep -E '^[[:space:]]*fun [A-Za-z0-9_]+' "$f" | sed -nE 's/^[[:space:]]*fun ([A-Za-z0-9_]+).*/\1/p')
            for m in $nmethods; do
                if method_matches "$m"; then
                    if [ "$EXCLUDE_TAG" = "gated-fallback" ] && { grep -qx "$cls|$m" "$GF_METHOD" || grep -qx "$cls" "$GF_CLASS"; }; then
                        continue
                    fi
                    source_expected=$((source_expected + 1))
                fi
            done
        fi
    done
    while IFS='|' read -r cls m; do
        if [ -z "$m" ]; then
            continue
        fi
        if method_matches "$m"; then
            if [ "$EXCLUDE_TAG" = "gated-fallback" ] && { grep -qx "$cls|$m" "$GF_METHOD" || grep -qx "$cls" "$GF_CLASS"; }; then
                continue
            fi
            source_expected=$((source_expected + 1))
        fi
    done < "$FP_METHOD"
fi

# --- Parse the JUnit XML results ---
executed_total=0
skipped_total=0
gated_executed=0
gated_skipped=0
discovered_total=0
discovered_gated=0
xml_cases=0

if [ -d "$RESULTS_DIR" ]; then
    for xml in "$RESULTS_DIR"/TEST-*.xml; do
        if [ ! -f "$xml" ]; then
            continue
        fi
        awk '
            /<testcase / {
                if ($0 ~ /\/>/) {
                    # self-closing testcase (a passing test carries no children)
                    n = split($0, parts, "\"")
                    name = (n >= 2 ? parts[2] : "")
                    cls = (n >= 4 ? parts[4] : "")
                    print cls "|" name "|0"
                    next
                }
                n = split($0, parts, "\"")
                name = (n >= 2 ? parts[2] : "")
                cls = (n >= 4 ? parts[4] : "")
                skipped = 0
                inside = 1
                next
            }
            inside && /<skipped/ { skipped = 1 }
            inside && /<\/testcase>/ {
                print cls "|" name "|" skipped
                inside = 0
            }
        ' "$xml" > "$PARSE_TMP"
        while IFS='|' read -r cls name skipped; do
            if [ -z "$cls" ]; then
                continue
            fi
            method=${name%"()"}
            class_simple=${cls##*.}
            fp=0
            if grep -qx "$class_simple" "$FP_CLASS"; then
                fp=1
            elif grep -qx "$class_simple|$method" "$FP_METHOD"; then
                fp=1
            fi
            if [ "$fp" -eq 1 ] && method_matches "$method"; then
                xml_cases=$((xml_cases + 1))
                discovered_total=$((discovered_total + 1))
                gated=0
                if grep -qx "$class_simple" "$GF_CLASS" || grep -qx "$class_simple|$method" "$GF_METHOD"; then
                    gated=1
                    discovered_gated=$((discovered_gated + 1))
                fi
                if [ "$skipped" -eq 1 ]; then
                    skipped_total=$((skipped_total + 1))
                    if [ "$gated" -eq 1 ]; then
                        gated_skipped=$((gated_skipped + 1))
                    fi
                else
                    executed_total=$((executed_total + 1))
                    if [ "$gated" -eq 1 ]; then
                        gated_executed=$((gated_executed + 1))
                    fi
                fi
            fi
        done < "$PARSE_TMP"
    done
fi

# --- Apply exclusion / compute final numbers ---
if [ "$EXCLUDE_TAG" = "gated-fallback" ]; then
    executed=$((executed_total - gated_executed))
    skipped=$((skipped_total - gated_skipped))
    xml_expected=$((discovered_total - discovered_gated))
else
    executed=$executed_total
    skipped=$skipped_total
    xml_expected=$discovered_total
fi
gatedFallback=$gated_executed

if [ -n "$EXPECTED" ]; then
    expected="$EXPECTED"
elif [ "$xml_cases" -gt 0 ]; then
    expected=$xml_expected
else
    expected=$source_expected
fi

mkdir -p "$(dirname "$OUTPUT_FILE")"
{
    printf '{\n'
    printf '  "executed": %d,\n' "$executed"
    printf '  "skipped": %d,\n' "$skipped"
    printf '  "gatedFallback": %d,\n' "$gatedFallback"
    printf '  "threshold": %d\n' "$THRESHOLD"
    printf '}\n'
} > "$OUTPUT_FILE"

echo "FullPath coverage: executed=$executed skipped=$skipped gatedFallback=$gatedFallback threshold=$THRESHOLD expectedCoveredInThisRun=$expected (results dir: $RESULTS_DIR)"

if [ "$executed" -lt "$THRESHOLD" ]; then
    echo "FAIL: executed ($executed) < threshold ($THRESHOLD)" >&2
    exit 1
fi
if [ "$executed" -ne "$expected" ]; then
    echo "FAIL: executed ($executed) != expectedCoveredInThisRun ($expected)" >&2
    exit 1
fi
echo "OK: FullPath coverage gate passed"
