#!/usr/bin/env python3
# 心有灵犀 中继服务器 v1.0.1 — 跨城市远程控制中继（局域网也可直接跑在本机）
# 纯标准库。运行: python relay.py [端口]  默认 8890
# 部署到有公网 IP 的服务器/VPS 后，全国各地设备填 http://服务器IP:8890 即可跨城市控制。
# 安全提示: 公网部署请用 HTTPS 反向代理(Caddy/Nginx)或仅内网/VPN 使用；账号密码经 pbkdf2 哈希存储。
import json, os, sys, time, uuid, hashlib, secrets, base64, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

VERSION = "1.0.1"
DATA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "relay_data.json")
FILES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "relay_files")
os.makedirs(FILES, exist_ok=True)
lock = threading.Lock()
state = {"accounts": {}, "devices": {}, "sessions": {}, "commands": {}, "frames": {}, "files": {}}
if os.path.exists(DATA):
    try:
        saved = json.load(open(DATA, encoding="utf-8"))
        state["accounts"] = saved.get("accounts", {}); state["devices"] = saved.get("devices", {})
    except Exception: pass

def save():
    json.dump({"accounts": state["accounts"], "devices": state["devices"]},
              open(DATA, "w", encoding="utf-8"), ensure_ascii=False)

def hpw(pw, salt): return hashlib.pbkdf2_hmac("sha256", pw.encode(), salt.encode(), 60000).hex()
def htok(t): return hashlib.sha256(t.encode()).hexdigest()

def account_by_token(tok):
    if not tok: return None
    h = htok(tok)
    for name, a in state["accounts"].items():
        if h in a.get("tokens", []): return name
    return None

class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type,Authorization")
        self.send_header("Access-Control-Allow-Methods", "GET,POST,OPTIONS")
    def do_OPTIONS(self):
        self.send_response(204); self.cors(); self.end_headers()
    def send_json(self, obj, code=200):
        b = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code); self.cors()
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n > 60 * 1024 * 1024: raise ValueError("too large")
        raw = self.rfile.read(n) if n else b"{}"
        return json.loads(raw.decode("utf-8") or "{}")
    def bearer(self):
        a = self.headers.get("Authorization") or ""
        return a[7:] if a.startswith("Bearer ") else ""
    def do_GET(self):
        u = urlparse(self.path); q = {k: v[0] for k, v in parse_qs(u.query).items()}
        try: self.route_get(u.path, q)
        except Exception as e: self.send_json({"error": str(e)}, 500)
    def do_POST(self):
        u = urlparse(self.path)
        try: self.route_post(u.path, self.body())
        except Exception as e: self.send_json({"error": str(e)}, 500)

    def route_get(self, p, q):
        if p in ("/", "/api/version"):
            return self.send_json({"app": "心有灵犀", "version": VERSION,
                "html_url": "", "pc_url": "", "android_url": "",
                "notes": "v1.0.1 改名版：软件名更正为心有灵犀（xinyoulingxi），功能同 v1.0.0：跨城市中继/局域网直连、授权一次直连、设备无上限、双开两地、文件传输、热更新"})
        if p == "/api/devices":
            acc = account_by_token(self.bearer())
            if not acc: return self.send_json({"error": "未登录"}, 401)
            now = time.time(); out = []
            for d in state["devices"].values():
                if d["account"] == acc:
                    out.append({"device_id": d["device_id"], "name": d["name"], "platform": d["platform"],
                                "online": now - d.get("seen", 0) < 15, "seen": d.get("seen", 0)})
            return self.send_json({"devices": sorted(out, key=lambda x: (not x["online"], x["name"]))})
        if p == "/api/session/frame":
            acc = account_by_token(self.bearer()); s = state["sessions"].get(q.get("session_id", ""))
            if not acc or not s or s["account"] != acc: return self.send_json({"error": "会话无效"}, 401)
            f = state["frames"].get(s["session_id"])
            return self.send_json(f or {"image": "", "w": 0, "h": 0})
        if p == "/api/device/commands":
            d = state["devices"].get(q.get("device_id", ""))
            if not d or htok(q.get("device_token", "")) != d["token_hash"]:
                return self.send_json({"error": "设备令牌无效"}, 401)
            d["seen"] = time.time()
            cmds = state["commands"].pop(d["device_id"], [])
            # 附带活跃会话，设备据此上传画面
            sess = [s["session_id"] for s in state["sessions"].values() if s["device_id"] == d["device_id"]]
            return self.send_json({"commands": cmds, "sessions": sess})
        if p == "/api/file/list":
            acc = account_by_token(self.bearer())
            if not acc: return self.send_json({"error": "未登录"}, 401)
            out = [{k: v[k] for k in ("file_id", "name", "size", "from_device", "ts")}
                   for v in state["files"].values() if v["account"] == acc]
            return self.send_json({"files": sorted(out, key=lambda x: -x["ts"])[:100]})
        if p == "/api/file/download":
            acc = account_by_token(self.bearer()); f = state["files"].get(q.get("file_id", ""))
            # 被控设备凭 device_token 下载发给它的文件
            d = state["devices"].get(q.get("device_id", ""))
            dev_ok = d and htok(q.get("device_token", "")) == d["token_hash"] and f and f.get("to_device") == d["device_id"]
            if not f or not ((acc and f["account"] == acc) or dev_ok):
                return self.send_json({"error": "文件无效"}, 401)
            data = open(os.path.join(FILES, f["file_id"]), "rb").read()
            return self.send_json({"name": f["name"], "data": base64.b64encode(data).decode()})
        return self.send_json({"error": "not found"}, 404)

    def route_post(self, p, b):
        with lock:
            if p == "/api/account/register":
                name, pw = (b.get("username") or "").strip(), b.get("password") or ""
                if len(name) < 2 or len(pw) < 6: return self.send_json({"error": "账号至少2位、密码至少6位"}, 400)
                if name in state["accounts"]: return self.send_json({"error": "账号已存在，请直接登录"}, 400)
                salt = secrets.token_hex(8); tok = secrets.token_urlsafe(32)
                state["accounts"][name] = {"salt": salt, "pw": hpw(pw, salt), "tokens": [htok(tok)]}; save()
                return self.send_json({"token": tok, "username": name})
            if p == "/api/account/login":
                name, pw = (b.get("username") or "").strip(), b.get("password") or ""
                a = state["accounts"].get(name)
                if not a or hpw(pw, a["salt"]) != a["pw"]: return self.send_json({"error": "账号或密码不对"}, 401)
                tok = secrets.token_urlsafe(32); a["tokens"] = (a.get("tokens", []) + [htok(tok)])[-20:]; save()
                return self.send_json({"token": tok, "username": name})
            if p == "/api/device/enroll":
                acc = account_by_token(self.bearer())
                if not acc: return self.send_json({"error": "未登录"}, 401)
                did = uuid.uuid4().hex[:16]; tok = secrets.token_urlsafe(32)
                state["devices"][did] = {"device_id": did, "account": acc,
                    "name": (b.get("name") or "未命名设备")[:40], "platform": b.get("platform") or "pc",
                    "token_hash": htok(tok), "seen": time.time()}; save()
                return self.send_json({"device_id": did, "device_token": tok})
            if p == "/api/device/heartbeat":
                for d in state["devices"].values():
                    if htok(b.get("device_token", "")) == d["token_hash"]:
                        d["seen"] = time.time(); return self.send_json({"ok": True})
                return self.send_json({"error": "设备令牌无效"}, 401)
            if p == "/api/session/open":
                acc = account_by_token(self.bearer()); d = state["devices"].get(b.get("device_id", ""))
                if not acc or not d or d["account"] != acc: return self.send_json({"error": "设备不属于本账号"}, 401)
                sid = uuid.uuid4().hex[:16]
                state["sessions"][sid] = {"session_id": sid, "account": acc, "device_id": d["device_id"], "ts": time.time()}
                state["commands"].setdefault(d["device_id"], []).append(
                    {"id": uuid.uuid4().hex[:8], "type": "session_start", "payload": {"session_id": sid}})
                return self.send_json({"session_id": sid, "device_name": d["name"]})
            if p == "/api/session/close":
                acc = account_by_token(self.bearer()); s = state["sessions"].pop(b.get("session_id", ""), None)
                if s and acc and s["account"] == acc:
                    state["frames"].pop(s["session_id"], None)
                    state["commands"].setdefault(s["device_id"], []).append(
                        {"id": uuid.uuid4().hex[:8], "type": "session_stop", "payload": {"session_id": s["session_id"]}})
                return self.send_json({"ok": True})
            if p == "/api/command":
                acc = account_by_token(self.bearer()); s = state["sessions"].get(b.get("session_id", ""))
                if not acc or not s or s["account"] != acc: return self.send_json({"error": "会话无效"}, 401)
                state["commands"].setdefault(s["device_id"], []).append(
                    {"id": uuid.uuid4().hex[:8], "type": b.get("type"), "payload": b.get("payload") or {}})
                return self.send_json({"ok": True})
            if p == "/api/device/frame":
                d = None
                for x in state["devices"].values():
                    if htok(b.get("device_token", "")) == x["token_hash"]: d = x
                s = state["sessions"].get(b.get("session_id", ""))
                if not d or not s or s["device_id"] != d["device_id"]:
                    return self.send_json({"error": "会话无效"}, 401)
                d["seen"] = time.time()
                state["frames"][s["session_id"]] = {"image": b.get("image", ""), "w": b.get("w", 0),
                                                    "h": b.get("h", 0), "ts": time.time()}
                return self.send_json({"ok": True})
            if p == "/api/file/upload":  # 控制端 -> 被控设备
                acc = account_by_token(self.bearer()); s = state["sessions"].get(b.get("session_id", ""))
                if not acc or not s or s["account"] != acc: return self.send_json({"error": "会话无效"}, 401)
                fid = uuid.uuid4().hex[:16]; data = base64.b64decode(b.get("data", ""))
                open(os.path.join(FILES, fid), "wb").write(data)
                state["files"][fid] = {"file_id": fid, "name": os.path.basename(b.get("name") or "file"),
                    "size": len(data), "account": acc, "to_device": s["device_id"], "from_device": "", "ts": time.time()}
                state["commands"].setdefault(s["device_id"], []).append(
                    {"id": uuid.uuid4().hex[:8], "type": "file", "payload": {"file_id": fid, "name": state["files"][fid]["name"]}})
                return self.send_json({"ok": True, "file_id": fid})
            if p == "/api/device/file/upload":  # 被控设备 -> 控制端
                d = None
                for x in state["devices"].values():
                    if htok(b.get("device_token", "")) == x["token_hash"]: d = x
                if not d: return self.send_json({"error": "设备令牌无效"}, 401)
                fid = uuid.uuid4().hex[:16]; data = base64.b64decode(b.get("data", ""))
                open(os.path.join(FILES, fid), "wb").write(data)
                state["files"][fid] = {"file_id": fid, "name": os.path.basename(b.get("name") or "file"),
                    "size": len(data), "account": d["account"], "to_device": "", "from_device": d["name"], "ts": time.time()}
                return self.send_json({"ok": True, "file_id": fid})
            return self.send_json({"error": "not found"}, 404)

if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8890
    print(f"心有灵犀中继 v{VERSION} 启动: http://0.0.0.0:{port}  (局域网填本机IP, 跨城市部署公网服务器)")
    ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
