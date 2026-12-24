"""Run the real deployment coordinator with isolated build, SSH, HTTP and Gitee fakes."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parents[2] / ".agents/skills/cmd-proxy-center-deploy/scripts"


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.events = self.root / "events"
        self.events.touch()
        for name in ("deploy-center.sh", "publish_gitee.py"):
            shutil.copy(SCRIPTS / name, self.root)
        self.stub("git", "pwd")
        self.stub("build-release.sh", '''
echo build >> "$LOG"
printf jar > "$2/cmd-proxy.jar"
md5sum "$2/cmd-proxy.jar" | cut -d' ' -f1 > "$2/cmd-proxy.jar.md5"
touch "$2/mcp.zip" "$2/install-cmd-proxy.sh"
''')
        self.stub("ssh", '''
case "$*" in
  *mktemp*) echo /fake/cmd-proxy/.release.01234567 ;;
  *activate-release*) echo center >> "$LOG" ;;
esac
''')
        self.stub("scp", '''
if [[ "$*" == *install-cmd-proxy.sh* && "$*" == *mcp.zip* && "$*" == *cmd-proxy.jar.md5* ]]; then echo full >> "$LOG"; fi
''')
        self.stub("curl", '''
echo health >> "$LOG"
if [[ "$CASE" == offline ]]; then echo '[]'; else echo '[{"self":true,"online":true}]'; fi
''')
        # Shadow requests in this temporary process, never contact a real account.
        (self.root / "requests.py").write_text('''
import os
from types import SimpleNamespace
class RequestException(Exception): pass
class Session:
    def __init__(self):
        self.headers = {}
    def request(self, method, url, **options):
        assert self.headers["Authorization"] == "token fake"
        assert not options["allow_redirects"] and not self.trust_env
        assert "SSHPASS" not in os.environ
        case = os.environ["CASE"]
        path = url.split("cmd-proxy-releases")[-1]
        value = {}
        status = 200
        if path.endswith("/user"):
            value = {"login":"owner"}
        elif not path:
            value = {"owner":{"login":"owner"}, "full_name":"molamolaxxx/cmd-proxy-releases",
                     "public":case != "private", "default_branch":"master"}
        elif path.endswith("/tags/latest"):
            value = None if case == "first" else {"id":1,"tag_name":"latest"}
        elif path.endswith("/tags/v2026.12.17"):
            value = {"id":1479700,"tag_name":"v2026.12.17"} if case == "first" else None
        elif method == "POST" and path == "/releases":
            assert options["data"]["target_commitish"] == "master"
            value = dict(options["data"], id=1)
        elif path.endswith("/attach_files") and method == "GET":
            value = [] if case == "first" else [{"id":3,"name":"cmd-proxy.jar.md5"},
                {"id":4,"name":"keep.txt"},{"id":2,"name":"cmd-proxy.jar"}]
        elif method == "POST":
            name, stream, mime = options["files"]["file"]
            path += "/" + name
            value = {"name":name,"size":len(stream.read())}
            if case == "fail": status = 500
        elif method == "PATCH":
            assert options["data"]["tag_name"] == "latest"
        elif method == "DELETE":
            status = 204
        else:
            raise AssertionError((method, path))
        with open(os.environ["LOG"], "a") as log:
            print(method, path, file=log)
        return SimpleNamespace(status_code=status, content=status!=204, json=lambda:value)
''')

    def stub(self, name, code):
        path = self.root / name
        path.write_text('#!/bin/bash\nset -e\ntest -z "$GITEE_TOKEN"\n' + code)
        path.chmod(0o700)

    def deploy(self, case, *args, success=True, token="fake"):
        env = dict(HOME=str(self.root), PATH=str(self.root) + os.pathsep + os.environ["PATH"],
                   GITEE_TOKEN=token, LOG=str(self.events), CASE=case)
        result = subprocess.run(["bash", str(self.root / "deploy-center.sh"), *args],
                                env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(result.returncode == 0, success, result.stderr)
        return self.events.read_text()

    def test_first_release(self):
        log = self.deploy("first")
        self.assertIn("full\ncenter\nhealth", log)
        self.assertLess(log.index("health"), log.index("POST /releases\n"))
        self.assertTrue(log.endswith("PATCH /releases/1\nGET /releases/tags/v2026.12.17\nDELETE /releases/1479700\n"))

    def test_replace_only_the_update_files_in_order(self):
        log = self.deploy("replace")
        self.assertIn("DELETE /releases/1/attach_files/2\nPOST /releases/1/attach_files/cmd-proxy.jar\n"
                      "DELETE /releases/1/attach_files/3\nPOST /releases/1/attach_files/cmd-proxy.jar.md5", log)
        self.assertNotIn("attach_files/4", log)

    def test_upload_error_keeps_old_checksum_and_fails_deployment(self):
        log = self.deploy("fail", success=False)
        self.assertIn("POST /releases/1/attach_files/cmd-proxy.jar", log)
        self.assertNotIn("attach_files/3", log)

    def test_unhealthy_center_does_not_publish_to_gitee(self):
        log = self.deploy("offline", success=False)
        self.assertIn("health", log)
        self.assertNotIn("/releases", log)

    def test_invalid_repo_stops_before_center(self):
        self.assertNotIn("center", self.deploy("private", success=False))

    def test_no_token(self):
        self.assertEqual(self.deploy("missing", success=False, token=""), "")

    def test_local_release_token(self):
        path = self.root / ".config/cmd-proxy/gitee-token"
        path.parent.mkdir(parents=True)
        path.write_text("fake")
        path.chmod(0o644)
        self.assertNotIn("center", self.deploy("replace", success=False, token=""))
        path.write_text("fake" * 8)
        path.chmod(0o600)
        fake = self.root / "requests.py"
        fake.write_text(fake.read_text().replace("token fake", "token " + "fake" * 8))
        self.assertIn("PATCH /releases/1", self.deploy("replace", token=""))

    def test_local_build(self):
        self.assertEqual(self.deploy("build", "--build-only", token=""), "build\n")

    def test_center_only(self):
        self.assertEqual(self.deploy("center", "--center-only", token=""), "build\ncenter\nhealth\n")


if __name__ == "__main__":
    unittest.main()
