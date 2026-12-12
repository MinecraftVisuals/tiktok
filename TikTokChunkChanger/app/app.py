import ctypes, difflib, pathlib, queue, re, socket, threading, time
import tkinter as tk
from tkinter import ttk
import mss, numpy as np
from PIL import Image, ImageTk

try: ctypes.windll.shcore.SetProcessDpiAwareness(2)
except Exception: pass

TOKEN = pathlib.Path.home() / ".tiktokchunkchanger" / "token"
PORT = 25599
BG, FG, ACCENT, PANEL = "#243038", "#f2efe4", "#7cbd6b", "#31424c"

def rpc(cmd):
    if not TOKEN.exists():
        raise RuntimeError("Open a Minecraft world with the mod installed first")
    with socket.create_connection(("127.0.0.1", PORT), timeout=12) as s:
        s.sendall(f"{TOKEN.read_text().strip()} {cmd}\n".encode())
        return s.makefile(encoding="utf-8").readline().strip()

def key(s):
    return re.sub("[^a-z]", "", s.lower()).replace("grey", "gray")

def match(text, names):
    k = key(text)
    if k.startswith("blockof"): k = k[7:] + "block"
    if k in names: return names[k]
    close = difflib.get_close_matches(k, names, 1, 0.88) if len(k) >= 5 else []
    return names[close[0]] if close else None

def candidates(lines, names):
    """Newest (bottom) first: (user, message, block)."""
    for i in range(len(lines) - 1, -1, -1):
        parts = re.split("[:：]", lines[i], maxsplit=1)
        user, msg = parts if len(parts) == 2 else (lines[i - 1] if i else "", lines[i])
        block = match(msg, names)
        if block: yield user.strip(), msg.strip(), block

class App:
    def __init__(self, root):
        self.root, self.q = root, queue.Queue()
        self.running = self.busy = False
        self.region, self.seen, self.engine, self.next = None, {}, None, 0
        self.recent = []
        with mss.mss() as s: self.monitors = s.monitors[1:]
        root.title("TikTok Chunk Changer"); root.configure(bg=BG)
        root.option_add("*Font", "{Segoe UI} 10")
        for opt, val in (("background", BG), ("foreground", FG)):
            root.option_add(f"*Label.{opt}", val)
        top = tk.Frame(root, bg=BG); top.pack(fill="x", padx=12, pady=8)
        self.mon = ttk.Combobox(top, state="readonly", width=26, values=[
            f"Monitor {i+1} ({m['width']}x{m['height']})" for i, m in enumerate(self.monitors)])
        self.mon.current(0); self.mon.pack(side="left")
        self.mon.bind("<<ComboboxSelected>>", lambda e: setattr(self, "region", None))
        tk.Label(top, text="  Check every (s)").pack(side="left")
        self.interval = tk.Spinbox(top, from_=1, to=60, width=4)
        self.interval.delete(0, "end"); self.interval.insert(0, "5"); self.interval.pack(side="left")
        for text, cmd in (("Stop", self.stop), ("Start", self.start)):
            tk.Button(top, text=text, command=cmd, width=9, bg=ACCENT).pack(side="right", padx=3)
        tk.Label(root, text="Drag a box around the TikTok chat in the preview").pack()
        self.canvas = tk.Canvas(root, width=720, height=405, bg=PANEL, highlightthickness=0, cursor="cross")
        self.canvas.pack(padx=12)
        self.canvas.bind("<Button-1>", self.press)
        self.canvas.bind("<B1-Motion>", self.drag)
        self.info = {}
        for name in ("Status", "Username", "Message", "Last block"):
            self.info[name] = tk.StringVar(value=f"{name}: -")
            tk.Label(root, textvariable=self.info[name], anchor="w", wraplength=700).pack(fill="x", padx=12)
        self.ocr = tk.Text(root, height=7, bg=PANEL, fg=FG, relief="flat")
        self.ocr.pack(fill="x", padx=12, pady=8)
        self.size = (720, 405)
        self.preview(); self.poll()

    def show(self, name, value): self.info[name].set(f"{name}: {value}")
    def frac(self, e):
        return min(max(e.x / self.size[0], 0), 1), min(max(e.y / self.size[1], 0), 1)
    def press(self, e): self.anchor = self.frac(e)
    def drag(self, e):
        (a, b), (c, d) = self.anchor, self.frac(e)
        self.region = (min(a, c), min(b, d), max(a, c), max(b, d))
        self.seen.clear(); self.box()
    def box(self):
        self.canvas.delete("box")
        if self.region:
            w, h = self.size; a, b, c, d = self.region
            self.canvas.create_rectangle(a*w, b*h, c*w, d*h, outline=ACCENT, width=3, tags="box")

    def grab(self, area):
        with mss.mss() as s: shot = s.grab(area)
        return Image.frombytes("RGB", shot.size, shot.bgra, "raw", "BGRX")

    def preview(self):
        try:
            img = self.grab(self.monitors[self.mon.current()]); img.thumbnail((720, 405))
            self.size, self.photo = img.size, ImageTk.PhotoImage(img)
            self.canvas.delete("all"); self.canvas.create_image(0, 0, image=self.photo, anchor="nw"); self.box()
        except Exception as e: self.show("Status", f"Screen capture failed: {e}")
        self.root.after(1000, self.preview)

    def start(self):
        if not self.region or self.region[2] - self.region[0] < .02:
            return self.show("Status", "Select the chat region first")
        self.running, self.next = True, 0
        self.show("Status", "Running")
    def stop(self):
        self.running = False; self.show("Status", "Stopped")

    def poll(self):
        while not self.q.empty():
            name, value = self.q.get()
            if name == "ocr": self.ocr.delete("1.0", "end"); self.ocr.insert("1.0", value)
            else: self.show(name, value)
        if self.running and not self.busy and self.region and time.time() >= self.next:
            try: every = max(float(self.interval.get()), 1)
            except ValueError: every = 5
            self.next, self.busy = time.time() + every, True
            m = self.monitors[self.mon.current()]; a, b, c, d = self.region
            area = {"left": m["left"] + int(a*m["width"]), "top": m["top"] + int(b*m["height"]),
                    "width": max(int((c-a)*m["width"]), 10), "height": max(int((d-b)*m["height"]), 10)}
            threading.Thread(target=self.cycle, args=(area,), daemon=True).start()
        self.root.after(100, self.poll)

    def cycle(self, area):
        put = lambda n, v: self.q.put((n, v))
        try:
            if not self.engine:
                from rapidocr_onnxruntime import RapidOCR
                self.engine = RapidOCR()
            result, _ = self.engine(np.array(self.grab(area))[:, :, ::-1])
            lines = [r[1] for r in sorted(result or [], key=lambda r: (r[0][0][1], r[0][0][0]))]
            put("ocr", "\n".join(lines) or "(no text found)")
            if lines:
                put("Message", lines[-1]); put("Username", lines[-2] if len(lines) > 1 else "-")
            reply = rpc("BLOCKS")
            if not reply.startswith("OK "): raise RuntimeError(reply or "No reply from mod")
            names = {key(i.split(":")[1]): i for i in reply[3:].split(",") if i.startswith("minecraft:")}
            put("Status", "Connected to Minecraft")
            found, now = list(candidates(lines, names)), time.time()
            self.seen = {k: t for k, t in self.seen.items() if now - t < 60}
            for user, msg, block in found:
                k = (key(user), block)
                if k in self.seen: self.seen[k] = now
            for user, msg, block in found:
                k = (key(user), block)
                if k in self.seen or not self.running: continue
                if block in self.recent:
                    self.seen[k] = now
                    continue
                reply = rpc(f"PLACE {block}")
                if reply.startswith("OK"):
                    self.seen[k] = now
                    self.recent = (self.recent + [block])[-3:]
                    put("Username", user or "-"); put("Message", msg); put("Last block", block)
                put("Status", reply)
                break
        except Exception as e: put("Status", f"Error: {e}")
        finally: self.busy = False

if __name__ == "__main__":
    root = tk.Tk(); App(root); root.mainloop()
