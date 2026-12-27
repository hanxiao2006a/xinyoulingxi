#!/usr/bin/env python3
# 心有灵犀 PC版 v1.0.1 — 控制端 + 被控端 + 局域网直连服务 + 热更新
# 跨城市: 中继 relay.py 部署公网, 本程序填中继地址; 局域网: 直连 IP+令牌(8899)
import base64, ctypes, io, json, os, platform, secrets, socket, subprocess, sys, threading, time
import urllib.request, webbrowser
import tkinter as tk
from tkinter import ttk, messagebox, filedialog

VERSION = "1.0.1"
CFG = os.path.join(os.path.expanduser("~"), ".xinyoulingxi.json")
DL = os.path.join(os.path.expanduser("~"), "Downloads", "心有灵犀")
try:
    from PIL import Image, ImageTk
except Exception:
    Image = ImageTk = None

def load_cfg():
    try: return json.load(open(CFG, encoding="utf-8"))
    except Exception:
        try:  # v1.0.1 改名迁移：读旧名配置，保存时写新名
            old = os.path.join(os.path.expanduser("~"), ".xingyoulingqi.json")
            return json.load(open(old, encoding="utf-8"))
        except Exception: return {}
def save_cfg(c): json.dump(c, open(CFG, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
def lan_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]; s.close(); return ip
    except Exception: return "127.0.0.1"

def http(base, path, data=None, token=None, headers=None, timeout=15):
    url = base.rstrip("/") + path
    body = json.dumps(data).encode() if data is not None else None
    req = urllib.request.Request(url, data=body, method="POST" if data is not None else "GET")
    req.add_header("Content-Type", "application/json")
    if token: req.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items(): req.add_header(k, v)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))

# ---------- Windows 截屏(GDI, 无需第三方) / 输入注入 ----------
def capture_bmp(max_w=1280):
    if platform.system() != "Windows":
        if Image:
            from PIL import ImageGrab
            im = ImageGrab.grab(); im.thumbnail((max_w, max_w * 2))
            buf = io.BytesIO(); im.save(buf, "PNG"); return buf.getvalue(), im.width, im.height, "png"
        raise RuntimeError("非Windows需安装 Pillow 才能截屏")
    u, g = ctypes.windll.user32, ctypes.windll.gdi32
    sw, sh = u.GetSystemMetrics(0), u.GetSystemMetrics(1)
    scale = min(1.0, max_w / sw); dw, dh = int(sw * scale), int(sh * scale)
    hdc = u.GetDC(0); mem = g.CreateCompatibleDC(hdc)
    bmp = g.CreateCompatibleBitmap(hdc, dw, dh); g.SelectObject(mem, bmp)
    g.SetStretchBltMode(mem, 4)
    g.StretchBlt(mem, 0, 0, dw, dh, hdc, 0, 0, sw, sh, 0x00CC0020)
    class BMI(ctypes.Structure):
        _fields_ = [("size", ctypes.c_uint32), ("w", ctypes.c_int32), ("h", ctypes.c_int32),
                    ("planes", ctypes.c_uint16), ("bpp", ctypes.c_uint16), ("comp", ctypes.c_uint32),
                    ("imgsize", ctypes.c_uint32), ("xppm", ctypes.c_int32), ("yppm", ctypes.c_int32),
                    ("used", ctypes.c_uint32), ("important", ctypes.c_uint32)]
    bmi = BMI(40, dw, -dh, 1, 24, 0, dw * dh * 3, 0, 0, 0, 0)
    buf = ctypes.create_string_buffer(dw * dh * 3)
    g.GetDIBits(mem, bmp, 0, dh, buf, ctypes.byref(bmi), 0)
    g.DeleteObject(bmp); g.DeleteDC(mem); u.ReleaseDC(0, hdc)
    row = ((dw * 3 + 3) // 4) * 4; pad = row - dw * 3
    pixels = b"".join(buf.raw[i*dw*3:(i+1)*dw*3] + b"\0" * pad for i in range(dh))
    import struct
    fh = b"BM" + struct.pack("<IHHI", 54 + len(pixels), 0, 0, 54)
    ih = struct.pack("<IiiHHIIiiII", 40, dw, dh, 1, 24, 0, len(pixels), 0, 0, 0, 0)
    # BMP 自下而上: 上面取的是 top-down, 翻转行
    rows = [pixels[i*row:(i+1)*row] for i in range(dh)]
    return fh + ih + b"".join(reversed(rows)), sw, sh, "bmp"

def screen_size():
    if platform.system() == "Windows":
        u = ctypes.windll.user32; return u.GetSystemMetrics(0), u.GetSystemMetrics(1)
    return 1920, 1080

def inject(cmd_type, p):
    if platform.system() != "Windows":
        raise RuntimeError("输入注入目前支持 Windows 被控端")
    u = ctypes.windll.user32; sw, sh = screen_size()
    if cmd_type == "click":
        x, y = int(p.get("x", 0) * sw), int(p.get("y", 0) * sh)
        u.SetCursorPos(x, y); time.sleep(0.05)
        down, up = (0x0008, 0x0010) if p.get("button") == "right" else (0x0002, 0x0004)
        u.mouse_event(down, 0, 0, 0, 0); time.sleep(0.05); u.mouse_event(up, 0, 0, 0, 0)
        if p.get("double"):
            time.sleep(0.08); u.mouse_event(down, 0, 0, 0, 0); u.mouse_event(up, 0, 0, 0, 0)
    elif cmd_type == "swipe":
        x1, y1 = int(p.get("x1", 0) * sw), int(p.get("y1", 0) * sh)
        x2, y2 = int(p.get("x2", 0) * sw), int(p.get("y2", 0) * sh)
        u.SetCursorPos(x1, y1); u.mouse_event(0x0002, 0, 0, 0, 0)
        for i in range(1, 16):
            u.SetCursorPos(x1 + (x2 - x1) * i // 15, y1 + (y2 - y1) * i // 15); time.sleep(0.02)
        u.mouse_event(0x0004, 0, 0, 0, 0)
    elif cmd_type == "text":
        text = p.get("text", "")
        # 剪贴板粘贴, 支持中文
        subprocess.run(["powershell", "-NoProfile", "-Command",
                        "Set-Clipboard -Value $env:XYLQ_TEXT"],
                       env={**os.environ, "XYLQ_TEXT": text}, timeout=10)
        u.keybd_event(0x11, 0, 0, 0); u.keybd_event(0x56, 0, 0, 0)
        u.keybd_event(0x56, 0, 2, 0); u.keybd_event(0x11, 0, 2, 0)
    elif cmd_type == "key":
        vk = {"enter": 0x0D, "esc": 0x1B, "backspace": 0x08, "tab": 0x09, "space": 0x20,
              "delete": 0x2E, "home": 0x24, "end": 0x23, "up": 0x26, "down": 0x28,
              "left": 0x25, "right": 0x27}.get(str(p.get("key", "")).lower())
        if vk: u.keybd_event(vk, 0, 0, 0); u.keybd_event(vk, 0, 2, 0)

def coin_sound():
    # 金币音效 S9: B5 -> E6 两音
    def play():
        try:
            import winsound
            winsound.Beep(988, 90); winsound.Beep(1319, 350)
        except Exception: pass
    threading.Thread(target=play, daemon=True).start()

# ---------- 被控端 ----------
class Agent:
    def __init__(self, app):
        self.app = app; self.running = False; self.sessions = set()
        self.direct_token = app.cfg.get("direct_token") or secrets.token_urlsafe(9)
        app.cfg["direct_token"] = self.direct_token; save_cfg(app.cfg)
    def frame_payload(self):
        data, sw, sh, fmt = capture_bmp()
        if Image and fmt == "bmp":
            im = Image.open(io.BytesIO(data)); buf = io.BytesIO(); im.save(buf, "JPEG", quality=70)
            return "data:image/jpeg;base64," + base64.b64encode(buf.getvalue()).decode(), sw, sh
        return f"data:image/{fmt};base64," + base64.b64encode(data).decode(), sw, sh
    def handle(self, cmd):
        t, p = cmd.get("type"), cmd.get("payload") or {}
        if t == "session_start": self.sessions.add(p.get("session_id"))
        elif t == "session_stop": self.sessions.discard(p.get("session_id"))
        elif t == "file":
            cfg = self.app.cfg
            j = http(cfg["server"], f"/api/file/download?file_id={p['file_id']}&device_id={cfg['device_id']}&device_token={cfg['device_token']}")
            os.makedirs(DL, exist_ok=True)
            open(os.path.join(DL, os.path.basename(j["name"])), "wb").write(base64.b64decode(j["data"]))
            self.app.log(f"收到文件 {j['name']} -> {DL}")
        elif t in ("click", "swipe", "text", "key"): inject(t, p)
    def loop(self):
        cfg = self.app.cfg
        while self.running:
            try:
                j = http(cfg["server"], f"/api/device/commands?device_id={cfg['device_id']}&device_token={cfg['device_token']}", timeout=10)
                self.sessions = set(j.get("sessions") or self.sessions)
                for cmd in j.get("commands", []): self.handle(cmd)
                for sid in list(self.sessions):
                    img, sw, sh = self.frame_payload()
                    http(cfg["server"], "/api/device/frame",
                         {"device_token": cfg["device_token"], "session_id": sid, "image": img, "w": sw, "h": sh}, timeout=10)
                time.sleep(0.7 if self.sessions else 2)
            except Exception as e:
                self.app.log(f"被控端连接异常: {e}"); time.sleep(3)
    def start_direct(self):
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        agent = self
        class H(BaseHTTPRequestHandler):
            def log_message(self, *a): pass
            def cors(self):
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Access-Control-Allow-Headers", "Content-Type,X-Token")
                self.send_header("Access-Control-Allow-Methods", "GET,POST,OPTIONS")
            def do_OPTIONS(self): self.send_response(204); self.cors(); self.end_headers()
            def ok(self):
                return self.headers.get("X-Token") == agent.direct_token
            def sendj(self, o, code=200):
                b = json.dumps(o).encode(); self.send_response(code); self.cors()
                self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b)))
                self.end_headers(); self.wfile.write(b)
            def do_GET(self):
                if not self.ok(): return self.sendj({"error": "令牌不对"}, 401)
                if self.path == "/frame":
                    data, sw, sh, fmt = capture_bmp()
                    return self.sendj({"image": base64.b64encode(data).decode(), "w": sw, "h": sh})
                return self.sendj({"error": "not found"}, 404)
            def do_POST(self):
                if not self.ok(): return self.sendj({"error": "令牌不对"}, 401)
                b = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
                if self.path == "/command": inject(b.get("type"), b.get("payload") or {}); return self.sendj({"ok": True})
                if self.path == "/file":
                    os.makedirs(DL, exist_ok=True)
                    open(os.path.join(DL, os.path.basename(b.get("name") or "file")), "wb").write(base64.b64decode(b.get("data", "")))
                    agent.app.log(f"直连收到文件 {b.get('name')}"); return self.sendj({"ok": True})
                return self.sendj({"error": "not found"}, 404)
        threading.Thread(target=lambda: ThreadingHTTPServer(("0.0.0.0", 8899), H).serve_forever(), daemon=True).start()

# ---------- GUI ----------
class App(tk.Tk):
    def __init__(self):
        super().__init__(); self.title(f"心有灵犀 v{VERSION} PC版"); self.geometry("980x680")
        self.cfg = load_cfg(); self.agent = Agent(self); self.devices = []
        style = ttk.Style(self)
        try:
            style.configure("TButton", bordercolor="#ffd700", focusthickness=2, focuscolor="#ffd700",
                            background="#2a2f5e", foreground="#ffe98a", font=("Microsoft YaHei", 11, "bold"))
        except Exception: pass
        nb = ttk.Notebook(self); nb.pack(fill="both", expand=True)
        self.tab_ctrl = ttk.Frame(nb); self.tab_agent = ttk.Frame(nb); self.tab_help = ttk.Frame(nb)
        nb.add(self.tab_ctrl, text="控制端"); nb.add(self.tab_agent, text="被控端（本机被控）"); nb.add(self.tab_help, text="帮助/热更新")
        self.build_ctrl(); self.build_agent(); self.build_help()
        self.logbox = tk.Text(self, height=6); self.logbox.pack(fill="x")
        if self.cfg.get("token"): self.log("已记住登录，刷新设备即可直连（授权一次后不用对方确认）")
    def log(self, s):
        self.after(0, lambda: (self.logbox.insert("end", s + "\n"), self.logbox.see("end")))
    def row(self, parent, labels_cmds):
        f = ttk.Frame(parent); f.pack(fill="x", padx=8, pady=4)
        for i, (label, cmd) in enumerate(labels_cmds):
            f.columnconfigure(i, weight=1)
            ttk.Button(f, text=label, command=lambda c=cmd: (coin_sound(), c())).grid(row=0, column=i, sticky="ew", padx=3, ipady=8)
        return f
    def fields(self, parent, specs):
        out = {}
        for label, key, show in specs:
            f = ttk.Frame(parent); f.pack(fill="x", padx=8, pady=3)
            ttk.Label(f, text=label, width=14).pack(side="left")
            e = ttk.Entry(f, show=show or ""); e.pack(side="left", fill="x", expand=True)
            e.insert(0, self.cfg.get(key, "")); out[key] = e
        return out
    def build_ctrl(self):
        p = self.tab_ctrl
        ttk.Label(p, text="跨城市：中继地址填公网服务器；局域网：填局域网服务器IP。设备数量不限，最多同时控制三台。").pack(anchor="w", padx=8, pady=6)
        self.f = self.fields(p, [("中继地址", "server", ""), ("账号", "username", ""), ("密码", "password", "*")])
        if not self.f["server"].get(): self.f["server"].insert(0, "http://127.0.0.1:8890")
        self.row(p, [("登录", lambda: self.auth("login")), ("注册账号", lambda: self.auth("register")),
                     ("刷新设备", self.load_devices), ("热更新检查", self.check_update)])
        self.devbox = tk.Listbox(p, height=12); self.devbox.pack(fill="both", expand=True, padx=8, pady=6)
        self.row(p, [("控制选中设备", self.open_selected), ("再开窗口（最多三台）", self.open_selected),
                     ("下载设备发回文件", self.download_files), ("打开下载文件夹", lambda: os.startfile(DL) if os.path.exists(DL) else messagebox.showinfo("提示", "暂无下载"))])
    def build_agent(self):
        p = self.tab_agent
        ttk.Label(p, text=f"本机局域网IP：{lan_ip()}　直连令牌：{self.agent.direct_token}（HTML/PC直连填 IP+令牌，端口8899）").pack(anchor="w", padx=8, pady=6)
        self.af = self.fields(p, [("设备名称", "device_name", "")])
        if not self.af["device_name"].get(): self.af["device_name"].insert(0, platform.node() or "我的电脑")
        self.row(p, [("绑定授权本机（一次）", self.enroll), ("启动被控（中继）", self.start_agent),
                     ("停止被控", self.stop_agent), ("启动局域网直连服务", self.start_direct)])
        self.row(p, [("发文件给控制端", self.send_file_up), ("复制直连信息", self.copy_direct),
                     ("开机自启说明", lambda: messagebox.showinfo("开机自启", "把本程序快捷方式放入 shell:startup 文件夹即可开机自启被控端。")),
                     ("联系作者", lambda: (self.clipboard_clear(), self.clipboard_append("710013903"), messagebox.showinfo("联系作者", "QQ 710013903 已复制")))])
        ttk.Label(p, text="绑定后：控制端同一账号直接点本机连接，不用每次点确认。停止被控/解绑在中继账号下管理。").pack(anchor="w", padx=8)
    def build_help(self):
        p = self.tab_help
        txt = tk.Text(p, height=22); txt.pack(fill="both", expand=True, padx=8, pady=8)
        txt.insert("1.0", f"""心有灵犀 v{VERSION} 使用帮助
1 跨城市：把 server/relay.py 部署到公网服务器/VPS（python relay.py 8890），各端填 http://服务器IP:8890。
2 授权一次：被控端用同一账号「绑定授权」一次，之后控制端直连，不用对方再点确认。
3 设备不限：公司100台+上海20台+广州30台都绑同一账号，列表选哪台控哪台；最多同时控制三台两台。
4 局域网直连：被控端启动直连服务，控制端/HTML填 IP+直连令牌，不经中继。
5 文件：控制窗口发文件到被控机 Downloads/心有灵犀；被控端也可发文件回控制端。
6 热更新：点「热更新检查」，有新版打开下载地址覆盖安装，配置不丢。
快捷键：控制窗口画面点击/拖动/右键；Ctrl+Enter 发送文字。
说明：苹果手机不能被控（系统限制）；安卓被控需无障碍+录屏授权；公网中继建议配HTTPS。
作者 QQ：710013903（联系作者按钮三连右键打开开发者文档）""")
        self.row(p, [("热更新检查", self.check_update), ("一键分享（复制）", self.share),
                     ("联系作者", lambda: messagebox.showinfo("联系作者", "QQ 710013903")),
                     ("打开中继说明", lambda: messagebox.showinfo("中继", "运行 server/relay.py，默认端口8890；防火墙放行8890/8899。"))])
    def share(self):
        self.clipboard_clear(); self.clipboard_append(f"心有灵犀远程控制 v{VERSION} PC/HTML/安卓，跨城市中继+局域网直连")
        messagebox.showinfo("一键分享", "分享文字已复制，可粘贴到微信/QQ/抖音等")
    def sync_cfg(self):
        for k, e in {**self.f}.items(): self.cfg[k] = e.get().strip()
        save_cfg(self.cfg)
    def auth(self, kind):
        self.sync_cfg()
        try:
            j = http(self.cfg["server"], "/api/account/" + kind,
                     {"username": self.cfg["username"], "password": self.cfg["password"]})
            self.cfg["token"] = j["token"]; save_cfg(self.cfg); self.log("登录成功：" + j["username"]); self.load_devices()
        except Exception as e: messagebox.showerror("登录失败", str(e))
    def load_devices(self):
        self.sync_cfg()
        try:
            j = http(self.cfg["server"], "/api/devices", token=self.cfg.get("token"))
            self.devices = j["devices"]; self.devbox.delete(0, "end")
            for d in self.devices:
                self.devbox.insert("end", f"{'●在线' if d['online'] else '○离线'}  {d['name']}  ({d['platform']})  {d['device_id']}")
            self.log(f"设备 {len(self.devices)} 台（数量不限）")
        except Exception as e: messagebox.showerror("刷新失败", str(e))
    def open_selected(self):
        if Viewer.count >= 3:
            return messagebox.showinfo("最多三台", "最多同时控制三台电脑，请先断开一个窗口。")
        sel = self.devbox.curselection()
        if not sel: return messagebox.showinfo("提示", "先选中一台设备")
        d = self.devices[sel[0]]
        try:
            j = http(self.cfg["server"], "/api/session/open", {"device_id": d["device_id"]}, token=self.cfg.get("token"))
            Viewer(self, d["name"], j["session_id"])
        except Exception as e: messagebox.showerror("连接失败", str(e))
    def download_files(self):
        try:
            j = http(self.cfg["server"], "/api/file/list", token=self.cfg.get("token"))
            if not j["files"]: return messagebox.showinfo("文件", "暂无设备发回文件")
            f = j["files"][0]
            d = http(self.cfg["server"], "/api/file/download?file_id=" + f["file_id"], token=self.cfg.get("token"))
            os.makedirs(DL, exist_ok=True)
            path = os.path.join(DL, os.path.basename(d["name"]))
            open(path, "wb").write(base64.b64decode(d["data"])); messagebox.showinfo("已下载最新文件", path)
        except Exception as e: messagebox.showerror("下载失败", str(e))
    def enroll(self):
        self.sync_cfg(); self.cfg["device_name"] = self.af["device_name"].get().strip()
        try:
            j = http(self.cfg["server"], "/api/device/enroll",
                     {"name": self.cfg["device_name"], "platform": "pc"}, token=self.cfg.get("token"))
            self.cfg.update(j); save_cfg(self.cfg)
            messagebox.showinfo("绑定成功", "本机已授权绑定，之后控制端直连不用再确认。点「启动被控」。")
        except Exception as e: messagebox.showerror("绑定失败", str(e) + "\n先在控制端页登录同一账号")
    def start_agent(self):
        if not self.cfg.get("device_token"): return messagebox.showinfo("提示", "先绑定授权本机")
        if self.agent.running: return self.log("被控已在运行")
        self.agent.running = True
        threading.Thread(target=self.agent.loop, daemon=True).start(); self.log("被控已启动（中继）")
    def stop_agent(self): self.agent.running = False; self.log("被控已停止")
    def start_direct(self):
        self.agent.start_direct(); self.log(f"直连服务已启动 http://{lan_ip()}:8899 令牌 {self.agent.direct_token}")
        messagebox.showinfo("直连服务", f"IP：{lan_ip()}\n令牌：{self.agent.direct_token}\n防火墙请放行 8899")
    def copy_direct(self):
        self.clipboard_clear(); self.clipboard_append(f"{lan_ip()} {self.agent.direct_token}")
        messagebox.showinfo("已复制", "IP + 直连令牌已复制")
    def send_file_up(self):
        path = filedialog.askopenfilename()
        if not path: return
        try:
            data = base64.b64encode(open(path, "rb").read()).decode()
            http(self.cfg["server"], "/api/device/file/upload",
                 {"device_token": self.cfg.get("device_token"), "name": os.path.basename(path), "data": data})
            messagebox.showinfo("已发送", "控制端在文件列表下载")
        except Exception as e: messagebox.showerror("发送失败", str(e))
    def check_update(self):
        self.sync_cfg()
        try:
            j = http(self.cfg["server"], "/api/version")
            if j.get("version") != VERSION:
                if messagebox.askyesno("热更新", f"发现新版 v{j.get('version')}\n{j.get('notes','')}\n打开下载地址？"):
                    if j.get("pc_url"): webbrowser.open(j["pc_url"])
            else: messagebox.showinfo("热更新", f"已是最新版 v{VERSION}")
        except Exception as e: messagebox.showerror("热更新检查失败", str(e))

class Viewer(tk.Toplevel):
    count = 0  # 最多同时控制三台
    def __init__(self, app, name, session_id):
        super().__init__(app); Viewer.count += 1; self.app = app; self.session_id = session_id; self.alive = True
        self.title(f"心有灵犀 - {name}"); self.geometry("960x640")
        self.canvas = tk.Label(self, bg="black", text="等待画面…（被控端需启动被控）", fg="white")
        self.canvas.pack(fill="both", expand=True)
        f = ttk.Frame(self); f.pack(fill="x", padx=6, pady=6)
        self.txt = ttk.Entry(f); self.txt.pack(side="left", fill="x", expand=True)
        for label, cmd in [("发送文字", self.send_text), ("回车", lambda: self.cmd("key", {"key": "enter"})),
                           ("发文件", self.send_file), ("断开", self.close)]:
            ttk.Button(f, text=label, command=cmd).pack(side="left", padx=3, ipady=6)
        self.canvas.bind("<Button-1>", lambda e: self.click(e, "left"))
        self.canvas.bind("<Button-3>", lambda e: self.click(e, "right"))
        self.canvas.bind("<Double-Button-1>", lambda e: self.click(e, "left", True))
        self.protocol("WM_DELETE_WINDOW", self.close)
        threading.Thread(target=self.poll, daemon=True).start()
    def cmd(self, t, p):
        try: http(self.app.cfg["server"], "/api/command",
                  {"session_id": self.session_id, "type": t, "payload": p}, token=self.app.cfg.get("token"))
        except Exception as e: self.app.log(str(e))
    def click(self, e, button, double=False):
        w, h = max(self.canvas.winfo_width(), 1), max(self.canvas.winfo_height(), 1)
        # 画面按窗口缩放显示, 坐标按比例换算(图片居中近似)
        self.cmd("click", {"x": e.x / w, "y": e.y / h, "button": button, "double": double})
    def send_text(self):
        if self.txt.get(): self.cmd("text", {"text": self.txt.get()}); self.txt.delete(0, "end")
    def send_file(self):
        path = filedialog.askopenfilename()
        if not path: return
        data = base64.b64encode(open(path, "rb").read()).decode()
        try:
            http(self.app.cfg["server"], "/api/file/upload",
                 {"session_id": self.session_id, "name": os.path.basename(path), "data": data},
                 token=self.app.cfg.get("token"))
            messagebox.showinfo("已发送", os.path.basename(path))
        except Exception as e: messagebox.showerror("发送失败", str(e))
    def poll(self):
        while self.alive:
            try:
                j = http(self.app.cfg["server"], "/api/session/frame?session_id=" + self.session_id,
                         token=self.app.cfg.get("token"), timeout=10)
                img = j.get("image") or ""
                if img and Image:
                    raw = base64.b64decode(img.split(",", 1)[-1])
                    im = Image.open(io.BytesIO(raw))
                    im.thumbnail((max(self.canvas.winfo_width(), 320), max(self.canvas.winfo_height(), 240)))
                    photo = ImageTk.PhotoImage(im)
                    self.after(0, lambda p=photo: (setattr(self.canvas, "photo", p),
                                                   self.canvas.config(image=p, text="")))
                elif img and not Image:
                    self.after(0, lambda: self.canvas.config(text="需 Pillow 显示画面（打包版已内置）"))
            except Exception: pass
            time.sleep(0.8)
    def close(self):
        if not self.alive: return
        self.alive = False; Viewer.count = max(0, Viewer.count - 1)
        try: http(self.app.cfg["server"], "/api/session/close",
                  {"session_id": self.session_id}, token=self.app.cfg.get("token"), timeout=5)
        except Exception: pass
        self.destroy()

if __name__ == "__main__":
    if "--relay" in sys.argv:
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "server"))
        import relay; relay.H  # noqa
        from http.server import ThreadingHTTPServer
        port = int(sys.argv[sys.argv.index("--relay") + 1]) if len(sys.argv) > sys.argv.index("--relay") + 1 else 8890
        print(f"心有灵犀中继 v{VERSION} http://0.0.0.0:{port}")
        ThreadingHTTPServer(("0.0.0.0", port), relay.H).serve_forever()
    else:
        App().mainloop()
