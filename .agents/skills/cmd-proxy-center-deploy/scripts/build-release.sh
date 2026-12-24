#!/usr/bin/env bash
set -euo pipefail

repo=$1
output=$2
skip_tests=$3
cd "$repo"

# The deployment host remains on Java 8. A local JDK 17 can build the Java 8 target.
if [[ -z ${JAVA_HOME:-} && -x /usr/lib/jvm/jdk-17.0.2/bin/java ]]; then
    export JAVA_HOME=/usr/lib/jvm/jdk-17.0.2
fi
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
java_version=$("$java" -version 2>&1 | awk -F'"' 'NR == 1 {print $2}')
if [[ $java_version != 1.* && ${java_version%%.*} -ge 17 ]]; then
    # Maven 3.6.0's bundled Guice needs access to java.lang on JDK 17.
    export MAVEN_OPTS="${MAVEN_OPTS:-} --add-opens=java.base/java.lang=ALL-UNNAMED"
fi

mvn clean package "-DskipTests=$skip_tests"

jar="$repo/cmd-proxy-app/target/cmd-proxy-app-1.0.0-jar-with-dependencies.jar"
install -m 644 "$jar" "$output/cmd-proxy.jar"
bash -n "$repo/scripts/install-cmd-proxy.sh"
install -m 644 "$repo/scripts/install-cmd-proxy.sh" "$output/install-cmd-proxy.sh"
cd "$output"
mkdir mcp
ln cmd-proxy.jar mcp/cmd-proxy.jar
printf 'java -Xmx512m -jar ./cmd-proxy.jar mcp\n' > mcp/start_mcp.sh
cp mcp/start_mcp.sh mcp/start_mcp.bat
zip -qr mcp.zip mcp/
md5sum cmd-proxy.jar | awk '{print $1}' > cmd-proxy.jar.md5
ls -lh cmd-proxy.jar mcp.zip cmd-proxy.jar.md5
