"""Exercise cmd-proxy's actual callers against installed CLI binaries and a loopback Responses fixture."""
import argparse
import base64
import http.server
import json
import os
import shutil
from pathlib import Path
import subprocess
import tempfile
import threading
import socketserver
import wave


class ThreadedServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True


class Responses(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path == "/mcp":
            doc = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            method = doc["method"]
            result = {}
            if method == "initialize":
                result = dict(protocolVersion=doc["params"]["protocolVersion"], capabilities={"tools":{}}, serverInfo=dict(name="probe",version="1"))
            elif method == "tools/list":
                result = dict(tools=[dict(name="probe_tool",description="test",inputSchema={"type":"object","properties":{}})])
            elif method == "tools/call":
                assert doc["params"]["name"] == "probe_tool"
                self.server.calls.append(method)
                result = dict(content=[dict(type="text",text="PROBE_OK")])
            self.send_response(200 if "id" in doc else 202)
            self.send_header("Content-Type","application/json")
            self.end_headers()
            if "id" in doc:
                self.wfile.write(json.dumps(dict(jsonrpc="2.0",id=doc["id"],result=result)).encode())
            return
        if self.path != "/v1/responses":
            self.send_error(404)
            return
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        inputs = body.get("input", [])
        # codex-acp also requests titles in a concurrent, tool-free model session.
        primary = body.get("model") in ("gpt-6.3-astra","gpt-6.2-sol")
        if primary:
            self.server.requests.append(inputs)
            self.server.models.append(body["model"])
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        ident = str(len(self.server.requests)) if primary else "title"
        item = dict(type="message", id="msg"+ident, role="assistant", content=[])
        events = [
            dict(type="response.created", response=dict(id="resp"+ident, status="in_progress")),
            dict(type="response.output_item.added", item=item),
            dict(type="response.output_text.delta", item_id=item["id"], output_index=0, content_index=0, delta="Hello"),
            dict(type="response.output_item.done", item=dict(item, content=[dict(type="output_text", text="Hello")])),
            dict(type="response.completed", response=dict(id="resp"+ident, status="completed",
                 usage=dict(input_tokens=10, output_tokens=3, total_tokens=13)))
        ]
        if primary and "cancel-this-turn" in str(inputs[-1]) and not self.server.started.exists():
            self.server.started.touch()
            self.server.release.wait(12)
            return
        if primary and inputs[-1].get("role") == "user" and any(
                marker in str(inputs[-1]) for marker in ("first-attachment", "continued-thread")):
            item = dict(type="custom_tool_call", name="exec", id="ct"+ident, call_id="call_"+ident,
                        input='text(await tools.mcp__probe__probe_tool({}));'
                              'text(await tools.mcp__acp_harness_runtime__list_agents({}));'
                              'text(await tools.exec_command({cmd:"printf cmd_ok"}))')
            events[1:-1]=[dict(type="response.output_item.added",item=item),dict(type="response.output_item.done",item=item)]
        for event in events:
            self.wfile.write(("event: "+event["type"]+"\ndata: "+json.dumps(event)+"\n\n").encode())


def run(args):
    here = Path(__file__).resolve().parent
    runtime = args.home / "runtimes/providers" / ("codex" if args.provider == "CODEX" else "codex-acp") / args.version
    if not runtime.is_dir():
        raise ValueError("Missing installed version: " + str(runtime))
    catalog = json.loads(args.catalog.read_text())
    with tempfile.TemporaryDirectory() as tmp, ThreadedServer(("127.0.0.1",0), Responses) as srv:
        root = Path(tmp)
        cli = root / "cli"
        cli.mkdir()
        if args.provider == "CODEX_ACP" or args.cross_version:
            local = root / ".local/bin"
            local.mkdir(parents=True)
            (local / "node").symlink_to(shutil.which("node"))
        proxy = root / "proxy"
        target = proxy / runtime.relative_to(args.home)
        target.parent.mkdir(parents=True)
        target.symlink_to(runtime.resolve(), target_is_directory=True)
        if args.cross_version:
            alternate = "codex-acp" if args.provider == "CODEX" else "codex"
            runtime = args.home / "runtimes/providers" / alternate / args.cross_version
            if not runtime.is_dir():
                raise ValueError("Missing installed version: " + str(runtime))
            target = proxy / runtime.relative_to(args.home)
            target.parent.mkdir(parents=True)
            target.symlink_to(runtime.resolve(), target_is_directory=True)
        (cli / "catalog.json").write_text(json.dumps({"models":catalog["models"]}))
        (cli / "config.toml").write_text('''model_catalog_json = "%s/catalog.json"
model = "gpt-6.2-sol"
model_provider = "fixture"
[model_providers.fixture]
name = "Fixture"
base_url = "http://127.0.0.1:%d/v1"
wire_api = "responses"
request_max_retries = 0
stream_max_retries = 0
''' % (cli.as_posix(), srv.server_port))
        (proxy/"mcp.json").write_text(json.dumps({"mcpServers":{"probe":{"type":"http","url":f"http://127.0.0.1:{srv.server_port}/mcp"}}}))
        image = root / "sample.png"
        image.write_bytes(base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="))
        wav = root / "test.wav"
        with wave.open(str(wav),"wb") as f:
            f.setparams((1,2,16000,0,"NONE","NONE"))
            f.writeframes(bytes(32000))
        srv.requests = []
        srv.models = []
        srv.calls = []
        srv.started = root / "started"
        srv.release = threading.Event()
        threading.Thread(target=srv.serve_forever,daemon=True).start()
        jar = str(args.jar.resolve())
        subprocess.run(["javac","-cp",jar,"-d",tmp,str(here/"CodexClients.java")],check=True)
        env = dict(LANG="C.UTF-8",HOME=tmp,CODEX_HOME=str(cli),CMD_PROXY_HOME=str(proxy),PATH=os.environ["PATH"],
                   NO_PROXY="localhost,127.0.0.1")
        subprocess.run(["java","-Duser.home="+tmp,"-cp",tmp+os.pathsep+jar,"CodexClients",args.provider,
                        args.version,str(wav),str(image),args.cross_version or ""],cwd=tmp,env=env,timeout=150,check=True)
        srv.release.set()
        if args.cross_version:
            assert any(all(marker in str(x) for marker in ("first-attachment","cross-provider","back-again"))
                       for x in srv.requests)
            print("PASS cross-provider restore",args.version,args.cross_version)
        for i, expected in enumerate(("gpt-6.2-sol","gpt-6.3-astra","gpt-6.2-sol")):
            turns = [(model, "first-attachment" in str(x)) for model, x in zip(srv.models, srv.requests)
                     if "refresh-model-"+str(i) in str(x[-1])]
            print("MODEL",i,turns)
            assert turns == [(expected, True)], (i, turns)
        print("PASS explicit model changes and reset to CLI default on resume")
        assert len(srv.calls) == 2, srv.calls
        outputs = [x[-1] for x in srv.requests if x[-1].get("type") == "custom_tool_call_output"]
        assert len({output["call_id"] for output in outputs}) == 2, len(outputs)
        for output in outputs:
            assert all(value in str(output) for value in ("PROBE_OK","HARNESS_OK","cmd_ok"))
        assert any("continued-thread" in str(x) and "first-attachment" in str(x) for x in srv.requests)
        assert any("second-memory-turn" in str(x) and "memory-turn" in str(x).replace("second-memory-turn","")
                   for x in srv.requests)
        if args.provider == "CODEX":
            assert any(c.get("type") == "input_image" for x in srv.requests for m in x
                       for c in m.get("content",[]) if isinstance(c,dict))
            audio = [c["audio_url"] for x in srv.requests for m in x for c in m.get("content",[])
                     if isinstance(c,dict) and c.get("type") == "input_audio"]
            assert audio and all(base64.b64decode(url.split(",",1)[1]) == wav.read_bytes() for url in audio)
        srv.shutdown()
        print("PASS history and attachment checks",args.provider,args.version)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("jar",type=Path)
    parser.add_argument("provider",choices=["CODEX","CODEX_ACP"])
    parser.add_argument("version")
    parser.add_argument("--cross-version", help="Installed version of the other provider for round-trip resume")
    parser.add_argument("--home",type=Path,default=Path.home()/".cmd-proxy")
    parser.add_argument("--catalog",type=Path,default=Path.home()/".codex/models_cache.json")
    run(parser.parse_args())
