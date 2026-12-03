#!/usr/bin/env python3
"""Click the real RTF sample's rendered links in Chromium, without running Android UI."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import argparse
import functools
import hashlib
import html
import http.server
import json
import re
import subprocess
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[2]
EXPORTED = ROOT / ".cache/rtf-links/rendered"
SCRIPT = r"""
addEventListener('load', async function() {
  var frame = document.querySelector('iframe'), checks = [];
  function loaded(action) {
    return new Promise(function(resolve) {
      frame.onload = function() { setTimeout(resolve, 80); };
      action();
    });
  }
  try {
    for (var number = 0; number < 6; number++) {
      await loaded(function() { frame.src = window.originPage; });
      var link = Array.from(frame.contentDocument.querySelectorAll('a[href]'))
        .find(function(a) { return a.hash === '#rtf-anchor-' + (number + 1); });
      if (!link) throw Error('Missing link p' + number);
      var label = link.textContent.trim(), address = link.href;
      await loaded(function() { link.click(); });
      var destination = frame.contentDocument.getElementById('rtf-anchor-' + (number + 1));
      var heading = destination && destination.closest('h1,h2,h3,h4,h5,h6');
      var rect = destination && destination.getBoundingClientRect();
      checks.push({
        name: 'click-p' + number,
        status: frame.contentWindow.location.href === address &&
          heading && heading.textContent.includes(label) &&
          rect.top >= -2 && rect.top < frame.contentWindow.innerHeight ? 'passed' : 'failed',
        label: label,
        target: new URL(address).pathname + new URL(address).hash,
        heading: heading ? heading.textContent : '',
        targetTop: rect ? rect.top : null
      });
    }
  } catch (error) {
    checks.push({name: 'browser-exception', status: 'failed', detail: String(error)});
  }
  document.getElementById('results').textContent = JSON.stringify(checks);
});
"""


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--browser", type=Path, required=True)
    args = parser.parse_args()
    pages = sorted(EXPORTED.glob("word-part-*.html"))
    assert pages, "Run OfficeTest.readingRtfSampleLinksResolveToBookmarksInTheirActualChapters first"
    origin = next(p.name for p in pages if "#rtf-anchor-1" in p.read_text())

    class Handler(http.server.SimpleHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            if self.path == "/":
                data = (
                    "<!doctype html><meta charset='utf-8'><iframe style='width:390px;height:844px'>"
                    "</iframe><pre id='results'></pre><script>window.originPage="
                    + json.dumps("/" + origin)
                    + ";"
                    + SCRIPT
                    + "</script>"
                ).encode()
            elif self.path.lstrip("/") in {p.name for p in pages}:
                source = (EXPORTED / self.path.lstrip("/")).read_text()
                data = re.sub(r"https://b[a-f0-9]+\.rtf\.reader404\.invalid", base, source).encode()
            else:
                return super().do_GET()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(data)

    server = http.server.ThreadingHTTPServer(
        ("127.0.0.1", 0), functools.partial(Handler, directory=str(EXPORTED))
    )
    base = "http://127.0.0.1:" + str(server.server_port)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        with tempfile.TemporaryDirectory(prefix="rtf-links-") as directory:
            result = subprocess.run(
                [
                    str(args.browser.resolve()),
                    "--no-sandbox",
                    "--disable-gpu",
                    "--disable-background-networking",
                    "--no-proxy-server",
                    "--host-resolver-rules=MAP * 0.0.0.0",
                    "--window-size=450,950",
                    "--virtual-time-budget=15000",
                    "--run-all-compositor-stages-before-draw",
                    "--user-data-dir=" + directory,
                    "--dump-dom",
                    base + "/",
                ],
                capture_output=True, text=True, check=True, timeout=40,
            )
    finally:
        server.shutdown()
        server.server_close()
    (EXPORTED.parent / "browser-dom.html").write_text(result.stdout)
    match = re.search(r'<pre id="results">(.*?)</pre>', result.stdout, re.S)
    assert match and match.group(1), (result.stderr[-500:], result.stdout[-800:])
    checks = json.loads(html.unescape(match.group(1)))
    report = {
        "environment": "Desktop Chromium; native routing/back checked by Robolectric; no phone UI run",
        "fixture": "testdata/office/pandoc-cosmos.rtf",
        "sha256": hashlib.sha256((ROOT / "testdata/office/pandoc-cosmos.rtf").read_bytes()).hexdigest(),
        "checks": checks,
    }
    (ROOT / CHECKS / "rtf-links-host.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n"
    )
    failed = [c for c in checks if c["status"] != "passed"]
    print(json.dumps({"checks": len(checks), "failed": failed}, ensure_ascii=False))
    assert len(checks) == 6 and not failed


if __name__ == "__main__":
    main()
