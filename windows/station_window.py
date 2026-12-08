"""Windows desktop controls and local QR pairing for FTX-1 Roam."""

import ipaddress
import json
from pathlib import Path
import queue
import re
import subprocess
import sys
import tempfile
import threading
import tkinter as tk
from tkinter import ttk

import segno

from station import TAILNET, new_config, serve


BG = "#0D141B"
PANEL = "#17232D"
TEXT = "#EEF6F9"
MUTED = "#9DB5BE"
MINT = "#88E8D1"
RED = "#FB998F"


def tailnet_ip():
    try:
        result = subprocess.run(
            ["ipconfig.exe"], capture_output=True, timeout=3, check=True,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.SubprocessError):
        return None
    in_tailscale = False
    for line in result.stdout.decode("ascii", "ignore").splitlines():
        if line.strip() and not line[0].isspace():
            in_tailscale = "tailscale" in line.lower()
        if in_tailscale:
            for value in re.findall(r"\b100(?:\.[0-9]{1,3}){3}\b", line):
                try:
                    if ipaddress.IPv4Address(value) in TAILNET:
                        return value
                except ipaddress.AddressValueError:
                    pass
    return None


def pairing_text(config):
    return f"FTX1:1:{config['bind']}:{config['port']}:{config['token']}"


def pairing_code(config):
    return segno.make(pairing_text(config), error="m", micro=False)


def save(path, config):
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as file:
            temporary = Path(file.name)
            json.dump(config, file, indent=2)
            file.write("\n")
        temporary.replace(path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


class StationWindow:
    def __init__(self, root, config_path):
        self.root, self.config_path = root, config_path
        self.events = queue.Queue()
        self.worker = self.stop_event = None
        self.live = False
        self.closing = False
        self.qr_visible = False
        self.port_entries = []
        self.rx_entries, self.tx_entries = {}, {}
        self.config = new_config()
        self.config_failed = False
        initial_status = "Serveur arrêté"
        if config_path.is_file():
            try:
                data = json.loads(config_path.read_text(encoding="utf-8-sig"))
                if not isinstance(data, dict):
                    raise ValueError("configuration invalide")
                self.config.update(data)
            except (OSError, ValueError) as error:
                self.config_failed = True
                initial_status = f"Impossible de lire station.json · {error}"
        if self.config["bind"] == "127.0.0.1":
            address = tailnet_ip()
            if address:
                self.config["bind"] = address

        self.status = tk.StringVar(value=initial_status)
        self.session = tk.StringVar(value="")
        self.hint = tk.StringVar(value="")
        self.address = tk.StringVar(value=self.config["bind"])
        self.port = tk.StringVar(value=str(self.config["port"]))
        self.com = tk.StringVar(value=self.config["com"])
        self.rx = tk.StringVar()
        self.tx = tk.StringVar()
        self.allow_tx = tk.BooleanVar(value=self.config["allow_tx"])
        self.demo = tk.BooleanVar()
        self.controls = []
        self.build()
        self.scan_devices()
        self.root.protocol("WM_DELETE_WINDOW", self.close)
        self.root.after(100, self.process_events)

    def build(self):
        root = self.root
        root.title("FTX-1 Roam")
        root.configure(background=BG)
        root.minsize(768, 539)
        root.geometry("820x590")
        root.columnconfigure(0, weight=1)
        root.rowconfigure(1, weight=1)
        style = ttk.Style(root)
        style.configure("Remote.TButton", font=("Segoe UI", 10), padding=(10, 7))
        style.configure("Remote.TCheckbutton", font=("Segoe UI", 10))
        heading = tk.Frame(root, background=BG)
        heading.grid(row=0, column=0, sticky="ew", padx=24, pady=(20, 15))
        heading.columnconfigure(0, weight=1)
        self.label(heading, "FTX-1 Roam", 23, bg=BG, bold=True).grid(row=0, column=0, sticky="w")
        self.status_label = self.label(heading, self.status, 11, bg=BG, fg=MUTED)
        self.status_label.grid(row=1, column=0, sticky="ew", pady=(3, 0))

        body = tk.Frame(root, background=BG)
        body.grid(row=1, column=0, sticky="nsew", padx=24, pady=(0, 20))
        body.columnconfigure(0, weight=11)
        body.columnconfigure(1, weight=10)
        body.rowconfigure(0, weight=1)
        left = tk.Frame(body, background=PANEL, padx=18, pady=14)
        left.grid(row=0, column=0, sticky="nsew", padx=(0, 7))
        left.columnconfigure(0, weight=1)
        left.columnconfigure(1, weight=1)
        self.label(left, "Station", 15, bold=True).grid(row=0, column=0, sticky="w", pady=(0, 9))
        rescan = self.button(left, "Actualiser", self.refresh_devices)
        rescan.grid(row=0, column=1, sticky="e", pady=(0, 9))
        self.controls.append((rescan, "normal"))
        self.form_field(left, "Adresse Tailscale du PC", self.address, 1, col=0, span=2)
        self.form_field(left, "Port TCP", self.port, 3, col=0, span=1)
        self.com_box = self.form_field(left, "Port CAT", self.com, 3, col=1, span=1, combo="normal")
        self.rx_box = self.form_field(left, "Entrée audio RX", self.rx, 5, combo="readonly")
        self.tx_box = self.form_field(left, "Sortie audio TX", self.tx, 7, combo="readonly")
        flags = tk.Frame(left, background=PANEL)
        flags.grid(row=9, column=0, columnspan=2, sticky="ew", pady=(4, 9))
        for label, variable in (("Autoriser le PTT", self.allow_tx), ("Simulation", self.demo)):
            flag = tk.Checkbutton(flags, text=label, variable=variable, background=PANEL, foreground=TEXT,
                                  selectcolor=BG, activebackground=PANEL, activeforeground=TEXT,
                                  disabledforeground=MUTED, font=("Segoe UI", 10))
            flag.pack(side="left", padx=(0, 10))
            self.controls.append((flag, "normal"))
        self.start_button = self.button(left, "Démarrer le serveur", self.start)
        self.start_button.grid(row=10, column=0, columnspan=2, sticky="ew")
        self.label(left, self.session, 10, fg=MUTED).grid(row=11, column=0, columnspan=2, sticky="ew", pady=(8, 0))

        right = tk.Frame(body, background=PANEL, padx=18, pady=14)
        right.grid(row=0, column=1, sticky="nsew", padx=(7, 0))
        right.columnconfigure(0, weight=1)
        right.rowconfigure(2, weight=1)
        self.label(right, "Appairage Android", 15, bold=True).grid(row=0, column=0, sticky="w", pady=(0, 6))
        self.label(right, "Ouvre Scanner le QR code dans l’appli.", 10, fg=MUTED).grid(row=1, column=0, sticky="w")
        self.canvas = tk.Canvas(right, width=240, height=235, highlightthickness=0, background=PANEL)
        self.canvas.grid(row=2, column=0, sticky="nsew", pady=(10, 7))
        self.canvas.bind("<Configure>", lambda event: self.draw_qr())
        self.qr_button = self.button(right, "Afficher le QR code", self.toggle_qr)
        self.qr_button.grid(row=3, column=0, sticky="ew")
        self.label(right, self.hint, 10, fg=MUTED).grid(row=4, column=0, sticky="ew", pady=(7, 0))

    def label(self, parent, content, size, bg=PANEL, fg=TEXT, bold=False):
        options = {"textvariable": content} if isinstance(content, tk.StringVar) else {"text": content}
        return tk.Label(parent, background=bg, foreground=fg, anchor="w", justify="left", wraplength=320,
                        font=("Segoe UI", size, "bold" if bold else "normal"), **options)

    def button(self, parent, label, action):
        return ttk.Button(parent, text=label, command=action, style="Remote.TButton")

    def form_field(self, parent, label, variable, row, col=0, span=2, combo=None):
        self.label(parent, label, 10, fg=MUTED).grid(
            row=row, column=col, columnspan=span, sticky="w", pady=(0, 3))
        state = combo or "normal"
        if combo:
            widget = ttk.Combobox(parent, textvariable=variable, state=state, width=20, font=("Segoe UI", 10))
        else:
            widget = ttk.Entry(parent, textvariable=variable, width=16, font=("Segoe UI", 10))
        widget.grid(row=row + 1, column=col, columnspan=span, sticky="ew",
                    pady=(0, 8), padx=(8 if col == 1 else 0, 0))
        self.controls.append((widget, state))
        return widget

    def scan_devices(self):
        self.rx_entries, self.tx_entries = {"Aucune": None}, {"Aucune": None}
        try:
            from serial.tools.list_ports import comports
            import sounddevice as sd
            self.com_box["values"] = [port.device for port in comports()]
            for index, info in enumerate(sd.query_devices()):
                api = sd.query_hostapis(info["hostapi"])["name"]
                label = f"{index} · {info['name']} [{api}]"
                if info["max_input_channels"]:
                    self.rx_entries[label] = index
                if info["max_output_channels"]:
                    self.tx_entries[label] = index
        except (OSError, RuntimeError, ImportError) as error:
            self.status.set(f"Périphériques indisponibles · {error}")
        for name, entries, box, variable in (
            ("rx_device", self.rx_entries, self.rx_box, self.rx),
            ("tx_device", self.tx_entries, self.tx_box, self.tx),
        ):
            index = self.config[name]
            if index is not None and index not in entries.values():
                entries[f"{index} · Périphérique indisponible"] = index
            box["values"] = list(entries)
            variable.set(next(label for label, item in entries.items() if item == index))

    def refresh_devices(self):
        address = tailnet_ip()
        if address:
            self.address.set(address)
        self.scan_devices()

    def start(self):
        if self.worker is not None:
            self.stop()
            return
        if self.config_failed:
            self.status.set("Corrige station.json puis rouvre le serveur.")
            return
        try:
            address = ipaddress.IPv4Address(self.address.get().strip())
            if not (address in TAILNET or address.is_loopback):
                raise ValueError("Renseigne l’IPv4 Tailscale du PC.")
            port = int(self.port.get())
            if not 1 <= port <= 65535:
                raise ValueError("Le port doit être compris entre 1 et 65535.")
            config = dict(self.config, bind=str(address), port=port, com=self.com.get().strip(),
                          rx_device=self.rx_entries[self.rx.get()], tx_device=self.tx_entries[self.tx.get()],
                          allow_tx=self.allow_tx.get())
            demo = self.demo.get()
            if not demo and not re.fullmatch(r"COM[0-9]+", config["com"], re.IGNORECASE):
                raise ValueError("Sélectionne le port CAT du FTX-1.")
            if not demo and config["allow_tx"] and config["tx_device"] is None:
                raise ValueError("Sélectionne une sortie audio pour activer le PTT.")
            save(self.config_path, config)
        except (ValueError, KeyError, OSError) as error:
            self.status_label.configure(fg=RED)
            self.status.set(str(error))
            return
        self.config = config
        self.status_label.configure(fg=MUTED)
        self.status.set("Démarrage…")
        self.session.set("")
        self.start_button.configure(text="Arrêter")
        for widget, _ in self.controls:
            widget.configure(state="disabled")
        self.stop_event = threading.Event()
        self.worker = threading.Thread(target=self.worker_run, args=(config, demo, self.stop_event), daemon=True)
        self.worker.start()

    def notify(self, kind, message):
        self.events.put((kind, message))

    def worker_run(self, config, demo, stop):
        try:
            serve(config, demo, stop=stop, notify=self.notify)
        except OSError as error:
            if getattr(error, "winerror", None) == 10048:
                self.notify("error", "Ce port est déjà utilisé. Arrête le serveur déjà ouvert.")
            elif getattr(error, "winerror", None) == 10049:
                self.notify("error", "Adresse Tailscale indisponible sur ce PC.")
            else:
                self.notify("error", str(error))
        except (ValueError, KeyError, RuntimeError) as error:
            self.notify("error", str(error))
        finally:
            self.notify("stopped", "")

    def stop(self):
        if self.stop_event is None:
            return
        self.stop_event.set()
        self.start_button.configure(text="Arrêt…", state="disabled")
        self.status.set("Arrêt du serveur…")

    def close(self):
        self.closing = True
        if self.worker is not None:
            self.stop()
        else:
            self.root.destroy()

    def process_events(self):
        while True:
            try:
                kind, message = self.events.get_nowait()
            except queue.Empty:
                break
            if kind == "listening":
                self.live = True
                self.status_label.configure(fg=MINT)
                self.status.set(("Simulation" if self.demo.get() else "En écoute") + f" · {message}")
                self.session.set("Aucun téléphone connecté")
                self.qr_visible = True
                self.draw_qr()
            elif kind == "connected":
                self.session.set(f"Téléphone connecté · {message}")
                self.qr_visible = False
                self.draw_qr()
            elif kind == "disconnected":
                self.session.set("Aucun téléphone connecté")
            elif kind == "warning":
                self.session.set(message)
            elif kind == "error":
                self.status_label.configure(fg=RED)
                self.status.set(message)
            elif kind == "stopped":
                self.worker = self.stop_event = None
                if self.closing:
                    self.root.destroy()
                    return
                if self.live:
                    self.status_label.configure(fg=MUTED)
                    self.status.set("Serveur arrêté")
                self.live = self.qr_visible = False
                self.session.set("")
                self.draw_qr()
                self.start_button.configure(text="Démarrer le serveur", state="normal")
                for widget, state in self.controls:
                    widget.configure(state=state)
        self.root.after(100, self.process_events)

    def toggle_qr(self):
        if self.live:
            self.qr_visible = not self.qr_visible
            self.draw_qr()

    def draw_qr(self):
        self.canvas.delete("all")
        self.qr_button.configure(
            text="Masquer le QR code" if self.qr_visible else "Afficher le QR code",
            state="normal" if self.live else "disabled")
        self.hint.set("Ce code donne accès à ta station." if self.qr_visible else "")
        width, height = self.canvas.winfo_width(), self.canvas.winfo_height()
        if not self.qr_visible:
            text = "QR code masqué" if self.live else "Démarre le serveur pour afficher le QR code"
            self.canvas.create_text(width // 2, height // 2, text=text, fill=MUTED,
                                    font=("Segoe UI", 10), justify="center", width=max(100, width - 18))
            return
        code = pairing_code(self.config)
        dimension = len(code.matrix) + 8
        scale = max(1, min(width, height) // dimension)
        size = dimension * scale
        x, y = (width - size) // 2, (height - size) // 2
        self.canvas.create_rectangle(x, y, x + size, y + size, fill="white", width=0)
        for row, columns in enumerate(code.matrix, 4):
            for column, dark in enumerate(columns, 4):
                if dark:
                    left, top = x + column * scale, y + row * scale
                    self.canvas.create_rectangle(left, top, left + scale, top + scale, fill="black", width=0)


def main():
    directory = Path(sys.executable).parent if getattr(sys, "frozen", False) else Path.cwd()
    root = tk.Tk()
    window = StationWindow(root, directory / "station.json")
    if "--start" in sys.argv[1:]:
        root.after(100, window.start)
    root.mainloop()


if __name__ == "__main__":
    main()
