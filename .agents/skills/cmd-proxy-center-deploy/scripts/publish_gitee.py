#!/usr/bin/env python3
"""Publish the same JAR as the center to the dedicated public Gitee release."""
import argparse
import hashlib
import os
from pathlib import Path
import sys
import stat
import re

import requests

REPO = "molamolaxxx/cmd-proxy-releases"
ROOT = "/repos/" + REPO
RELEASES = ROOT + "/releases"
JAR = "cmd-proxy.jar"
MD5 = JAR + ".md5"
# The only pre-migration release, published manually. Never prune unrelated releases.
INITIAL_TAG = "v2026.12.17"
INITIAL_ID = 1479700


def release_token():
    override = os.environ.get("GITEE_TOKEN", "").strip()
    if override:
        return override
    path = Path.home() / ".config/cmd-proxy/gitee-token"
    try:
        fd = os.open(str(path), os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        raise ValueError("Set GITEE_TOKEN or provision " + str(path))
    with os.fdopen(fd, "r") as stream:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
            raise ValueError("Gitee token must be a private file owned by the current user (0600)")
        token = stream.read(1024).strip()
    if not re.fullmatch(r"[A-Za-z0-9_-]{16,256}", token):
        raise ValueError("Invalid Gitee token file")
    return token


class Gitee:
    def __init__(self, token):
        if not token:
            raise ValueError("GITEE_TOKEN is required for dual publication")
        self.session = requests.Session()
        self.session.trust_env = False
        self.session.headers["Authorization"] = "token " + token

    def request(self, method, path, **kwargs):
        response = self.session.request(method, "https://gitee.com/api/v5" + path,
                                        timeout=(10, 300), allow_redirects=False, **kwargs)
        if response.status_code not in (200, 201, 204):
            raise RuntimeError("Gitee {} {} returned HTTP {}".format(method, path, response.status_code))
        return response.json() if response.content else None


def preflight(api):
    user = api.request("GET", "/user")
    repo = api.request("GET", ROOT)
    if not repo.get("public") or repo.get("full_name") != REPO:
        raise RuntimeError("Expected a public Gitee repository: " + REPO)
    if user["login"] != repo["owner"]["login"] and not (repo.get("permissions") or {}).get("push"):
        raise RuntimeError("Gitee account lacks repository write access")
    return repo["default_branch"]


def check_files(stage):
    jar = stage / JAR
    if not 0 < jar.stat().st_size <= 100 * 1024 * 1024:
        raise ValueError("Invalid JAR size for Gitee (100 MiB limit)")
    md5 = hashlib.md5()
    sha = hashlib.sha256()
    with jar.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            md5.update(chunk)
            sha.update(chunk)
    if (stage / MD5).read_text().strip() != md5.hexdigest():
        raise ValueError("JAR does not match its MD5 sidecar")
    return sha.hexdigest()


def publish(api, stage, branch, digest):
    fields = dict(name="Starweave (cmd-proxy) latest", tag_name="latest",
                  body="Download cmd-proxy.jar.\n\nSHA-256: " + digest)
    release = api.request("GET", RELEASES + "/tags/latest")
    if not release:  # Gitee returns HTTP 200 with JSON null for a missing tag.
        release = api.request("POST", RELEASES, data=dict(fields, target_commitish=branch))
    if release["tag_name"] != "latest":
        raise RuntimeError("Unexpected release tag")
    path = RELEASES + "/" + str(release["id"])
    attachments = path + "/attach_files"
    files = api.request("GET", attachments, params={"per_page": 100})
    # Keep the old checksum until the replacement JAR has been accepted.
    for name in (JAR, MD5):
        for old in files:
            if old["name"] == name:
                api.request("DELETE", attachments + "/" + str(old["id"]))
        source = stage / name
        with source.open("rb") as stream:
            asset = api.request("POST", attachments, files={"file": (name, stream, "application/octet-stream")})
        if asset["name"] != name or int(asset["size"]) != source.stat().st_size:
            raise RuntimeError("Unexpected attachment response for " + name)
    api.request("PATCH", path, data=fields)
    initial = api.request("GET", RELEASES + "/tags/" + INITIAL_TAG)
    if initial and initial["id"] == INITIAL_ID and initial["tag_name"] == INITIAL_TAG:
        api.request("DELETE", RELEASES + "/" + str(INITIAL_ID))
    print("Published https://gitee.com/" + REPO + "/releases/download/latest/" + JAR)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    api = Gitee(release_token())
    digest = check_files(args.stage)
    branch = preflight(api)
    if not args.check:
        publish(api, args.stage, branch, digest)


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, RuntimeError, OSError, TypeError, requests.RequestException) as error:
        sys.exit("Gitee publication failed: " + str(error))
