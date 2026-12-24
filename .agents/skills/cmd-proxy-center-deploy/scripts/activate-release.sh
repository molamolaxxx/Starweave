#!/usr/bin/env bash
set -euo pipefail

stage=$1
port=$2
publish=$3
runtime=${stage%/*}
public=${CMD_PROXY_DOWNLOAD_DIR:-"$HOME/nginx-root/download"}
jar="$runtime/cmd-proxy.jar"
health_url="http://127.0.0.1:$port/api/instances"
log="$runtime/logs/acp-center-$(date +%Y%m%d-%H%M%S)-${stage##*.}.log"
public_stage=

[[ $runtime == /* && ${stage##*/} =~ ^\.release\.[a-zA-Z0-9]{8}$ && -d $stage && ! -L $stage ]] ||
    { echo "Invalid release staging directory" >&2; exit 2; }
cleanup() {
    if [[ -n $public_stage ]]; then rm -r -- "$public_stage"; fi
    rm -r -- "$stage"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Serialize activation on the center. The lock file holds no release data.
exec 9>"$runtime/.center-deploy.lock"
flock -n 9 || { echo "Another center deployment is running" >&2; exit 1; }

listener_pids() {
    ss -H -lntp "sport = :$port" |
        sed -n 's/.*pid=\([0-9][0-9]*\),.*/\1/p' | sort -u
}

online_instances() {
    curl -fsS --noproxy '*' --max-time 3 "$health_url" -o "$stage/instances.json" &&
        python3 -c '
import json, sys
with open(sys.argv[1]) as stream:
    instances = json.load(stream)
if not any(item.get("self") and item.get("online") for item in instances):
    sys.exit(1)
for item in sorted(instances, key=lambda item: item["instanceId"]):
    if item.get("online"):
        print(item["instanceId"])
' "$stage/instances.json"
}

process_alive() {
    local state
    state=$(ps -p "$1" -o stat=) || return 1
    [[ -n $state && $state != Z* ]]
}

old_pid=$(listener_pids)
if [[ ! $old_pid =~ ^[0-9]+$ ]] ||
   [[ $(readlink "/proc/$old_pid/cwd") != "$runtime" ]] ||
   [[ -z $(find "/proc/$old_pid/fd" -lname "$jar" -print -quit) ]]; then
    echo "Unable to identify the center process running $jar on port $port" >&2
    exit 1
fi
java=$(readlink -f "/proc/$old_pid/exe")
mapfile -d '' -t command_line < "/proc/$old_pid/cmdline"
[[ -x $java && ${#command_line[@]} -ge 4 ]] || { echo "Unable to read center launch command" >&2; exit 1; }
online_instances > "$stage/online-before"
test -s "$stage/cmd-proxy.jar"
test "$(stat -c %d "$stage/cmd-proxy.jar")" = "$(stat -c %d "$runtime")"
chmod 600 "$stage/cmd-proxy.jar"
mkdir -p "$runtime/logs"
test -w "$runtime/logs"

if [[ $publish == true ]]; then
    public_stage=$(mktemp -d "$public/.release.XXXXXXXX")
    for file in install-cmd-proxy.sh mcp.zip cmd-proxy.jar cmd-proxy.jar.md5; do
        install -m 644 "$stage/$file" "$public_stage/$file"
    done
fi

printf 'Stopping center PID %s\n' "$old_pid"
kill -TERM "$old_pid"
for ((attempt=0; attempt<45; attempt++)); do
    if ! process_alive "$old_pid"; then break; fi
    sleep 1
done
if process_alive "$old_pid" || [[ -n $(listener_pids) ]]; then
    echo "Center did not release port $port" >&2
    exit 1
fi

mv -T -- "$stage/cmd-proxy.jar" "$jar"
cd "$runtime"
# Close the deployment lock in the detached JVM.
nohup "$java" "${command_line[@]:1}" </dev/null >"$log" 2>&1 9>&- &
new_pid=$!
printf 'Started center PID %s; log %s\n' "$new_pid" "$log"

for ((attempt=0; attempt<60; attempt++)); do
    if ! process_alive "$new_pid"; then
        echo "Center exited during startup; see $log" >&2
        exit 1
    fi
    if [[ $(listener_pids) == "$new_pid" ]] &&
       online_instances > "$stage/online-after" 2>/dev/null; then
        LC_ALL=C comm -23 "$stage/online-before" "$stage/online-after" > "$stage/online-missing"
        if [[ ! -s $stage/online-missing ]]; then break; fi
    fi
    sleep 2
done
if [[ $attempt == 60 ]]; then
    echo "Center or previously online instances did not recover; see $log" >&2
    if [[ -f $stage/online-missing ]]; then cat "$stage/online-missing" >&2; fi
    exit 1
fi
test -n "$(find "/proc/$new_pid/fd" -lname "$jar" -print -quit)"
printf 'Center online; all %s previously online instances recovered\n' "$(wc -l < "$stage/online-before")"

if [[ $publish == true ]]; then
    for file in install-cmd-proxy.sh mcp.zip cmd-proxy.jar cmd-proxy.jar.md5; do
        mv -T -- "$public_stage/$file" "$public/$file"
    done
    echo "Published install-cmd-proxy.sh, mcp.zip, cmd-proxy.jar, and cmd-proxy.jar.md5"
fi
