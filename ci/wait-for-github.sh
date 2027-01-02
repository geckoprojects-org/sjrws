#!/bin/bash
# Jenkins gate before publishing: waits for the GitHub Actions check "verify" (see
# .github/workflows/build.yml) of $GIT_COMMIT and fails if the check fails or does not finish within
# GATE_TIMEOUT seconds. The repository is public, so no token is needed. Without one GitHub allows
# only 60 requests an hour for all builds behind the same address. That is why the script asks
# rarely, and waits until GitHub accepts requests again when the limit is reached.
api="https://api.github.com/repos/geckoprojects-org/sjrws/commits/${GIT_COMMIT}/check-runs?check_name=verify"
end=$(($(date +%s) + ${GATE_TIMEOUT:-4200}))
headers=$(mktemp) && trap 'rm -f "$headers"' EXIT
header() { tr -d '\r' < "$headers" | sed -n "s/^$1: *//Ip" | tail -1; }
field() { printf '%s' "$json" | grep -o "\"$1\": *\"[a-z_]*\"" | head -1 | sed 's/.*"\([a-z_]*\)"$/\1/'; }

# GitHub cancels the running CI of a branch when there is a newer commit, and "verify" fails then
superseded() {
    local head
    head=$(curl -fsS -m 30 -H 'Accept: application/vnd.github.sha' \
        "https://api.github.com/repos/geckoprojects-org/sjrws/commits/${BRANCH_NAME:-snapshot}") || return 1
    [ -n "$head" ] && [ "$head" != "$GIT_COMMIT" ]
}

while :; do
    wait=${GATE_SLEEP:-120}
    : > "$headers"
    if json=$(curl -fsS -m 30 -D "$headers" -H 'Accept: application/vnd.github+json' "$api"); then
        status=$(field status) conclusion=$(field conclusion)
        if [ -z "$status" ]; then
            # the check is the last job of the workflow and does not exist before the others are done
            echo "GitHub CI for ${GIT_COMMIT} is still running: its last job verify has not started, next look in $wait s"
        else
            echo "GitHub check verify for ${GIT_COMMIT}: status=$status conclusion=${conclusion:-none}"
        fi
        if [ "$status" = completed ]; then
            [ "$conclusion" = success ] && exit 0
            if superseded; then
                echo "GitHub stopped the CI of ${GIT_COMMIT}, because the branch is already further. This commit is not published, the build of the newer one does that" >&2
                exit 3
            fi
            echo "GitHub CI did not succeed, not publishing" >&2; exit 1
        fi
    elif [ "$(header x-ratelimit-remaining)" = 0 ]; then
        reset=$(header x-ratelimit-reset)
        wait=$((${reset:-0} - $(date +%s) + 5))
        [ "$wait" -ge 5 ] || wait=${GATE_SLEEP:-120}
        echo "The request limit of GitHub for this address is used up, next try in $wait s"
    else
        echo "GitHub did not answer the request, next try in $wait s"
    fi
    if [ $(($(date +%s) + wait)) -gt "$end" ]; then
        echo "No result of the GitHub CI in time, not publishing" >&2; exit 1
    fi
    sleep "$wait"
done
