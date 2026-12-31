// The optional page at GET /: tails a session once the read key is typed. The key stays in the page's memory only.
export const VIEWER = `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>Ondo live diagnostics</title>
<style>
body { font: 14px/1.4 ui-monospace, Menlo, Consolas, monospace; margin: 0; background: #111; color: #ddd; }
form { display: flex; gap: 8px; padding: 12px; background: #1c1c1c; flex-wrap: wrap; position: sticky; top: 0; }
input, button { font: inherit; padding: 6px 8px; background: #222; color: #eee; border: 1px solid #444; border-radius: 4px; }
#status { padding: 4px 12px; color: #999; }
#log { padding: 0 12px 24px; white-space: pre-wrap; word-break: break-word; }
.error { color: #ff8a80; } .recovery { color: #ffd54f; } .stats { color: #888; }
</style>
</head>
<body>
<form id="form">
  <input id="session" placeholder="Session code" autocomplete="off" size="14">
  <input id="key" type="password" placeholder="Read key" autocomplete="off" size="24">
  <button>Tail</button>
  <button type="button" id="sessions">Sessions</button>
</form>
<div id="status"></div>
<div id="log"></div>
<script>
const $ = (id) => document.getElementById(id);
let after = 0, timer = null, current = "";
$("session").value = location.hash.slice(1);
const status = (text) => { $("status").textContent = text; };
function line(event) {
  const { seq, rx, t, type, ...fields } = event;
  const div = document.createElement("div");
  const parts = Object.entries(fields).map(([k, v]) => k + "=" + (typeof v === "object" ? JSON.stringify(v) : v));
  div.textContent = String(seq).padStart(6) + "  " + ((t ?? 0) / 1000).toFixed(1).padStart(8) + "s  " + type + "  " + parts.join(" ");
  if (/error/.test(type)) div.className = "error";
  else if (/^(recovery|policy|watchdog|source)/.test(type)) div.className = "recovery";
  else if (type === "stats" || type === "memory") div.className = "stats";
  return div;
}
async function get(path) {
  const response = await fetch(path, { headers: { authorization: "Bearer " + $("key").value } });
  if (!response.ok) throw new Error(response.status + " " + (await response.text()));
  return response.json();
}
async function poll() {
  try {
    const page = await get("/v1/" + encodeURIComponent(current) + "/events?after=" + after);
    const stick = innerHeight + scrollY >= document.body.scrollHeight - 40;
    for (const event of page.events) $("log").appendChild(line(event));
    after = page.last;
    status("session " + current + " · " + after + " events · " + new Date().toLocaleTimeString());
    if (stick) scrollTo(0, document.body.scrollHeight);
    timer = setTimeout(poll, page.more ? 0 : 2000);
  } catch (e) {
    status(String(e));
    timer = setTimeout(poll, 5000);
  }
}
$("form").addEventListener("submit", (e) => {
  e.preventDefault();
  clearTimeout(timer);
  current = $("session").value.trim();
  location.hash = current;
  after = 0;
  $("log").textContent = "";
  poll();
});
$("sessions").addEventListener("click", async () => {
  clearTimeout(timer);
  try {
    const { sessions } = await get("/v1/sessions");
    $("log").textContent = sessions.map((s) => s.session + "  " + new Date(s.lastAt).toLocaleString() + "  " + s.events + " events" + (s.report ? "  report" : "")).join("\\n") || "No session in the last 24 hours.";
    status("");
  } catch (e) { status(String(e)); }
});
</script>
</body>
</html>
`;
