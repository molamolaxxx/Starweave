#!/usr/bin/env bash
set -euo pipefail

usage() {
    cat <<'HELP'
Usage: deploy-center.sh [--build-only] [--center-only] [--run-tests]

  --build-only    Build and package locally without connecting to the server
  --center-only   Restart the center without publishing the download files
  --run-tests    Run Maven tests during packaging

Environment:
  CMD_PROXY_CENTER_SSH   SSH destination (default mola@106.54.193.10)
  CMD_PROXY_CENTER_PORT  Center port (default 10528)
  CMD_PROXY_CENTER_URL   Public center URL (default http://106.54.193.10:10528)
  GITEE_TOKEN           Optional override for ~/.config/cmd-proxy/gitee-token
  JAVA_HOME             Local build JDK
  SSHPASS               Optional password supplied to sshpass by the caller
HELP
}

build_only=false
publish=true
skip_tests=true
while (($#)); do
    case "$1" in
        --build-only) build_only=true ;;
        --center-only) publish=false ;;
        --run-tests) skip_tests=false ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
    shift
done

# Only the local Gitee publisher should inherit the release credential.
gitee_token=${GITEE_TOKEN:-}
unset GITEE_TOKEN
scripts_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo=$(git -C "$scripts_dir" rev-parse --show-toplevel)
host=${CMD_PROXY_CENTER_SSH:-mola@106.54.193.10}
port=${CMD_PROXY_CENTER_PORT:-10528}
center_url=${CMD_PROXY_CENTER_URL:-http://106.54.193.10:$port}
[[ $port =~ ^[1-9][0-9]{0,4}$ ]] && ((port <= 65535)) || {
    echo "Invalid center port: $port" >&2
    exit 2
}
publish_gitee() {
    GITEE_TOKEN="$gitee_token" env -u SSHPASS python3 "$scripts_dir/publish_gitee.py" "$stage" "$@"
}
if [[ $build_only == false && $publish == true ]]; then
    if [[ -z $gitee_token && ! -s $HOME/.config/cmd-proxy/gitee-token ]]; then
        echo "Set GITEE_TOKEN or provision ~/.config/cmd-proxy/gitee-token" >&2
        exit 1
    fi
    exec 8<"$scripts_dir/deploy-center.sh"
    flock -n 8 || { echo "Another release is running" >&2; exit 1; }
fi
ssh_auth=()
remote_stage=
if [[ $build_only == false && -n ${SSHPASS:-} ]]; then
    command -v sshpass >/dev/null
    ssh_auth=(sshpass -e)
fi
ssh_options=(-o StrictHostKeyChecking=yes -o ConnectTimeout=10)
stage=$(mktemp -d "${TMPDIR:-/tmp}/cmd-proxy-center.XXXXXXXX")
cleanup() {
    if [[ -n $remote_stage ]]; then
        printf -v cleanup_command 'if test -d %q; then flock -n %q rm -r -- %q; fi' \
            "$remote_stage" "${remote_stage%/*}/.center-deploy.lock" "$remote_stage"
        "${ssh_auth[@]}" ssh "${ssh_options[@]}" -- "$host" "$cleanup_command" ||
            printf 'Unable to clear remote upload staging at %s\n' "$remote_stage" >&2
    fi
    rm -r -- "$stage"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

printf 'Building current workspace at %s\n' "$(git -C "$repo" rev-parse --short HEAD)"
env -u SSHPASS "$scripts_dir/build-release.sh" "$repo" "$stage" "$skip_tests"
if [[ $build_only == true ]]; then exit 0; fi

if [[ $publish == true ]]; then publish_gitee --check; fi
uploaded_to=$(
    "${ssh_auth[@]}" ssh "${ssh_options[@]}" -- "$host" \
        'mktemp -d "$HOME/cmd-proxy/.release.XXXXXXXX"'
)
[[ $uploaded_to == /*/cmd-proxy/.release.* && ${uploaded_to##*/} =~ ^\.release\.[a-zA-Z0-9]{8}$ ]]
remote_stage=$uploaded_to
files=("$stage/cmd-proxy.jar" "$scripts_dir/activate-release.sh")
if [[ $publish == true ]]; then
    files+=("$stage/install-cmd-proxy.sh" "$stage/mcp.zip" "$stage/cmd-proxy.jar.md5")
fi
"${ssh_auth[@]}" scp "${ssh_options[@]}" -- "${files[@]}" "$host:$remote_stage/"
printf -v activate_command 'bash %q %q %q %q' \
    "$remote_stage/activate-release.sh" "$remote_stage" "$port" "$publish"
"${ssh_auth[@]}" ssh "${ssh_options[@]}" -- "$host" "$activate_command"
remote_stage=

curl -fsS --noproxy '*' --max-time 10 "${center_url%/}/api/instances" |
    python3 -c '
import json, sys
instances = json.load(sys.stdin)
if not any(item.get("self") and item.get("online") for item in instances):
    sys.exit("Public endpoint did not report the center online")
print("Public center reachable, online instances:", sum(bool(item.get("online")) for item in instances))
'

if [[ $publish == true ]]; then
    if ! publish_gitee; then
        echo "Center published, Gitee incomplete. Retry with publish_gitee.py using the center JAR and MD5." >&2
        exit 1
    fi
fi
