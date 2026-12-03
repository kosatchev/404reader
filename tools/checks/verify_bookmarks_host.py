#!/usr/bin/env python3
"""Verify production source-line capture and restoration through code reflow in Chromium."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse
import html
import http.server
import json
import re
import subprocess
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[2]
EXPORTED = ROOT / ".cache/bookmark-browser"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--browser", type=Path, required=True)
    args = parser.parse_args()
    capture = (EXPORTED / "capture.js").read_text()
    wrap = (EXPORTED / "wrap.js").read_text()
    restore = (EXPORTED / "line40.js").read_text()
    script = (
        "function capture(){return JSON.parse(" + capture + ")};"
        "function wrap(){" + wrap + "};function restore(){return " + restore + "};"
        + r"""
addEventListener('load',function() {
  var results=[];
  function check(name, ok, detail) {
    results.push({name:name,status:ok?'passed':'failed',detail:detail||''});
  }
  try {
    restore();
    var saved=capture();
    check('capture-logical-line-40',saved.line===40&&saved.text.indexOf('line_40 =')===0,saved);
    check('source-is-actually-scrolled',scrollY>500,scrollY);
    wrap();
    check('wrapping-keeps-the-same-source-line',capture().line===40,capture());
    check('wrapped-code-fits-the-viewport',document.documentElement.scrollWidth<=innerWidth+1);
    document.body.style.fontSize='22px';
    document.querySelectorAll('.line')[79].scrollIntoView();
    restore();
    check('restoring-after-font-and-wrap-changes-uses-line-not-old-pixels',
      capture().line===40&&capture().text===saved.text,capture());
    check('restored-line-is-at-the-top',Math.abs(document.querySelectorAll('.line')[39].getBoundingClientRect().top)<1);
    wrap();
    document.querySelectorAll('.line')[99].scrollIntoView();
    restore();
    check('unwrapped-line-bookmark-still-opens-the-original-source-line',capture().line===40);
    Array.from(document.querySelectorAll('.line')).slice(35).forEach(function(line){line.remove()});
    check('missing-line-is-reported-without-an-alternate-position',restore()===false);
  } catch(error) {
    check('browser-exception',false,String(error));
  }
  document.getElementById('results').textContent=JSON.stringify(results);
});
"""
    )
    page = (EXPORTED / "code.html").read_text().replace(
        "</body>", "<pre id='results'></pre><script>" + script + "</script></body>"
    )

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(page.encode())

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        with tempfile.TemporaryDirectory(prefix="bookmark-browser-") as directory:
            result = subprocess.run(
                [
                    str(args.browser.resolve()), "--no-sandbox", "--disable-gpu",
                    "--disable-background-networking", "--no-proxy-server",
                    "--host-resolver-rules=MAP * 0.0.0.0", "--window-size=390,844",
                    "--virtual-time-budget=4000", "--run-all-compositor-stages-before-draw",
                    "--user-data-dir=" + directory, "--dump-dom",
                    "http://127.0.0.1:" + str(server.server_port) + "/",
                ], capture_output=True, text=True, check=True, timeout=30
            )
    finally:
        server.shutdown()
        server.server_close()
    (EXPORTED / "browser-dom.html").write_text(result.stdout)
    match = re.search(r'<pre id="results">(.*?)</pre>', result.stdout, re.S)
    assert match and match.group(1), (result.stderr[-500:], result.stdout[-700:])
    checks = json.loads(html.unescape(match.group(1)))
    report = {
        "environment": "Desktop Chromium; not Android WebView or physical-device gesture acceptance",
        "checks": checks,
    }
    (ROOT / CHECKS / "bookmarks-host.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n"
    )
    failed = [c for c in checks if c["status"] != "passed"]
    print(json.dumps({"checks": len(checks), "failed": failed}, ensure_ascii=False))
    assert len(checks) == 8 and not failed


if __name__ == "__main__":
    main()
