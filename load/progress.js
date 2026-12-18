// k6: watch-progress writes and reads (CLAUDE.md §6). Each VU is a device: it registers once, then saves a position and
// reads it back, as a player does every 30 s. Thresholds are pass/fail. DURATION and VUS override for nightly runs.
import http from "k6/http";
import { check } from "k6";

const base = __ENV.BASE ?? "http://localhost:8096";
export const options = {
  vus: Number(__ENV.VUS ?? 50), duration: __ENV.DURATION ?? "1m",
  thresholds: { http_req_failed: ["rate<0.01"], checks: ["rate>0.99"], "http_req_duration{name:save}": ["p(99)<100"] },
};
const tokens = {};
export default function () {
  let t = tokens[__VU];
  if (!t) {
    const r = http.post(`${base}/v1/devices`, null, { tags: { name: "register" } });
    if (!check(r, { "registered": (x) => x.status === 201 })) return;
    t = tokens[__VU] = r.json("token");
  }
  const H = { headers: { Authorization: `Bearer ${t}`, "Content-Type": "application/json" } };
  const title = `title-${__ITER % 20}`;
  check(http.put(`${base}/v1/progress/${title}`, JSON.stringify({ positionSec: __ITER % 5000, durationSec: 5400 }), { ...H, tags: { name: "save" } }), { "saved": (r) => r.status === 204 });
  check(http.get(`${base}/v1/progress/${title}`, { ...H, tags: { name: "read" } }), { "read": (r) => r.status === 200 });
}
