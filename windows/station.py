"""Windows CAT and audio bridge for FTX-1 Roam."""

import argparse
from array import array
import hmac
import ipaddress
import json
import math
from pathlib import Path
import queue
import re
import secrets
import socket
import struct
import sys
import time


RATE = 48000
BLOCK = 960
AUDIO_BYTES = BLOCK * 2
MAX_FRAME = 4096
MIC_TIMEOUT = 0.75
TX_LIMIT = 55
TAILNET = ipaddress.ip_network("100.64.0.0/10")
MODES = dict(zip("123456789ABCDEFHI", (
    "LSB", "USB", "CW-U", "FM", "AM", "RTTY-L", "CW-L", "DATA-L", "RTTY-U",
    "DATA-FM", "FM-N", "DATA-U", "AM-N", "PSK", "DATA-FM-N", "C4FM-DN", "C4FM-VW",
)))
VOICE_MODES = set("1245BD")


class StationError(Exception):
    pass


class Yaesu:
    def __init__(self, port, baud, stop_bits):
        import serial

        self.port = serial.Serial(
            baudrate=baud, stopbits=stop_bits, timeout=0.035, write_timeout=0.15,
            rtscts=False, dsrdtr=False,
        )
        self.port.port = port
        self.port.rts = False
        self.port.dtr = False
        self.port.open()
        try:
            if self.query("ID;", "ID[0-9]{4};") != "ID0840;":
                raise StationError("Le port CAT ne répond pas comme un FTX-1.")
        except BaseException:
            self.close()
            raise

    def close(self):
        self.port.close()

    def set(self, command):
        self.port.write(command.encode("ascii"))

    def query(self, command, pattern):
        self.port.reset_input_buffer()
        self.set(command)
        deadline = time.monotonic() + 0.20
        while time.monotonic() < deadline:
            reply = self.port.read_until(b";", size=128).decode("ascii", errors="replace")
            if re.fullmatch(pattern, reply):
                return reply
            if reply == "?;":
                break
        raise StationError(f"Réponse CAT absente ou invalide pour {command}")


class DemoRadio:
    def __init__(self):
        self.frequencies = {"A": 14250000, "B": 145500000}
        self.modes = {"0": "2", "1": "4"}
        self.tx = "0"

    def close(self):
        pass

    def set(self, command):
        if command.startswith(("FA", "FB")):
            self.frequencies[command[1]] = int(command[2:-1])
        elif command.startswith("MD"):
            self.modes[command[2]] = command[3]
        elif command.startswith("TX"):
            self.tx = command[2]

    def query(self, command, pattern):
        if command in ("FA;", "FB;"):
            return f"{command[:2]}{self.frequencies[command[1]]:09d};"
        if command.startswith("MD"):
            return f"{command[:-1]}{self.modes[command[2]]};"
        if command.startswith("SM"):
            return f"{command[:-1]}{91 + int(22 * math.sin(time.monotonic() * 2)):03d};"
        return {"TX;": f"TX{self.tx};", "FT;": "FT0;", "ST;": "ST0;"}[command]


def offer_latest(frames, data):
    try:
        frames.put_nowait(data)
    except queue.Full:
        try:
            frames.get_nowait()
        except queue.Empty:
            pass
        frames.put_nowait(data)


class UsbAudio:
    def __init__(self, rx_device, tx_device):
        import sounddevice as sd

        self.rx = queue.Queue(4)
        self.tx = queue.Queue(5)
        self.input = self.output = None
        self.problem = None
        if rx_device is not None:
            try:
                self.input, self.in_channels = self.open_stream(sd, rx_device, False)
                self.input.start()
            except (sd.PortAudioError, ValueError) as exc:
                if self.input is not None:
                    self.input.close()
                    self.input = None
                self.problem = f"Entrée audio {rx_device} indisponible : {exc}"
        if tx_device is not None:
            try:
                self.output, self.out_channels = self.open_stream(sd, tx_device, True)
                self.output.start()
            except (sd.PortAudioError, ValueError) as exc:
                if self.output is not None:
                    self.output.close()
                    self.output = None
                output_problem = f"Sortie audio {tx_device} indisponible : {exc}"
                self.problem = f"{self.problem}\n{output_problem}" if self.problem else output_problem

    def open_stream(self, sd, device, transmit):
        direction = "output" if transmit else "input"
        info = sd.query_devices(device, direction)
        channels = min(2, info[f"max_{direction}_channels"])
        if not channels:
            raise StationError(f"Périphérique audio {device} sans canal {direction}.")
        wasapi = sd.query_hostapis(info["hostapi"])["name"] == "Windows WASAPI"
        stream = (sd.RawOutputStream if transmit else sd.RawInputStream)(
            samplerate=RATE, blocksize=BLOCK, device=device, channels=channels,
            dtype="int16", latency="low",
            callback=self.play if transmit else self.capture,
            extra_settings=sd.WasapiSettings(auto_convert=True) if wasapi else None,
        )
        return stream, channels

    def capture(self, samples, frames, timing, status):
        data = bytes(samples)
        if self.in_channels == 2:
            data = array("h", data)[::2].tobytes()
        if len(data) == AUDIO_BYTES:
            offer_latest(self.rx, data)

    def play(self, samples, frames, timing, status):
        try:
            data = self.tx.get_nowait()
        except queue.Empty:
            data = bytes(AUDIO_BYTES)
        if self.out_channels == 2:
            mono = array("h", data)
            stereo = array("h", [0]) * (len(mono) * 2)
            stereo[::2] = stereo[1::2] = mono
            data = stereo.tobytes()
        samples[:] = data if len(data) == len(samples) else bytes(len(samples))

    def read(self):
        if not self.readable():
            return None
        try:
            return self.rx.get_nowait()
        except queue.Empty:
            return None

    def readable(self):
        return self.input is not None and self.input.active

    def writable(self):
        return self.output is not None and self.output.active

    def write(self, data):
        if not self.writable():
            raise StationError("La sortie audio USB a été perdue.")
        offer_latest(self.tx, data)

    def clear_tx(self):
        while True:
            try:
                self.tx.get_nowait()
            except queue.Empty:
                return

    def close(self):
        for stream in (self.input, self.output):
            if stream is not None:
                stream.close()


class DemoAudio:
    def __init__(self):
        self.problem = None
        self.next = time.monotonic()
        self.tone = array("h", (
            int(900 * math.sin(2 * math.pi * 600 * n / RATE)) for n in range(BLOCK)
        )).tobytes()

    def read(self):
        now = time.monotonic()
        if now < self.next:
            return None
        self.next = max(self.next + 0.02, now - 0.02)
        return self.tone

    def writable(self):
        return True

    def readable(self):
        return True

    def write(self, data):
        pass

    def clear_tx(self):
        pass

    def close(self):
        pass


def send(sock, kind, payload):
    sock.sendall(struct.pack("!BH", kind, len(payload)) + payload)


def send_json(sock, message_type, **fields):
    send(sock, 1, json.dumps({"type": message_type, **fields}).encode("utf-8"))


class Frames:
    def __init__(self, sock):
        self.sock = sock
        self.buffer = bytearray()

    def read(self):
        try:
            data = self.sock.recv(8192)
        except TimeoutError:
            return
        if not data:
            raise EOFError
        self.buffer.extend(data)
        while len(self.buffer) >= 3:
            kind, size = struct.unpack_from("!BH", self.buffer)
            if kind not in (1, 2) or not 1 <= size <= MAX_FRAME:
                raise StationError("Trame réseau invalide.")
            if len(self.buffer) < 3 + size:
                return
            payload = bytes(self.buffer[3:3 + size])
            del self.buffer[:3 + size]
            yield kind, payload


class Client:
    def __init__(self, sock, radio, audio, config, demo):
        self.sock, self.radio, self.audio = sock, radio, audio
        self.config, self.demo = config, demo
        self.listen = False
        self.tx_owned = False
        self.pending_mic = 0.0
        self.last_mic = self.tx_deadline = 0.0
        self.received = time.monotonic()
        self.next_poll = 0.0

    def report(self, kind, **fields):
        send_json(self.sock, kind, **fields)

    def tx_available(self):
        return (self.demo or self.config["allow_tx"]) and self.audio.writable()

    def tx_state(self):
        return self.radio.query("TX;", "TX[012];")[2]

    def poll(self):
        tx = self.tx_state()
        if tx != "0":
            self.report("busy", owned=self.tx_owned)
            return
        states = {}
        for vfo, receiver in (("A", "0"), ("B", "1")):
            frequency = int(self.radio.query(f"F{vfo};", rf"F{vfo}[0-9]{{9}};")[2:-1])
            mode = self.radio.query(f"MD{receiver};", rf"MD{receiver}[0-9A-J];")[3]
            meter_reply = self.radio.query(f"SM{receiver};", r"SM[01][0-9]{3};")
            # Some radios answer SM0000 to SM1 when the sub receiver is inactive.
            meter = min(int(meter_reply[3:-1]), 255) if meter_reply[2] == receiver else None
            states[vfo] = dict(hz=frequency, mode=mode, meter=meter)
        self.report("state", vfos=states, tx_available=self.tx_available(), rx_available=self.audio.readable())

    def release(self):
        self.pending_mic = 0.0
        if not self.tx_owned:
            return
        self.audio.clear_tx()
        for _ in range(3):
            try:
                self.radio.set("TX0;")
                if self.tx_state() != "1":
                    self.tx_owned = False
                    return
            except (OSError, StationError):
                pass
        raise StationError("Retour RX non confirmé par CAT. Vérifier physiquement le FTX-1.")

    def arm(self):
        if self.tx_owned or self.pending_mic:
            return
        if not self.tx_available():
            raise StationError("PTT désactivé sur le serveur Windows.")
        if self.tx_state() != "0":
            raise StationError("Le poste est déjà en émission.")
        if self.radio.query("FT;", "FT[01];") != "FT0;" or self.radio.query("ST;", "ST[01];") != "ST0;":
            raise StationError("Sélectionne TX sur MAIN et désactive le split sur le poste.")
        mode = self.radio.query("MD0;", "MD0[0-9A-J];")[3]
        if mode not in VOICE_MODES:
            raise StationError("Le PTT vocal est disponible en SSB, AM et FM analogique.")
        self.pending_mic = time.monotonic() + MIC_TIMEOUT

    def mic(self, data):
        now = time.monotonic()
        if len(data) != AUDIO_BYTES:
            raise StationError("Longueur audio invalide.")
        if self.pending_mic and now < self.pending_mic:
            self.pending_mic = 0
            self.tx_owned = True  # Release even if the answer to TX1 is lost.
            self.tx_deadline = now + TX_LIMIT
            self.radio.set("TX1;")
            if self.tx_state() != "1":
                raise StationError("Le FTX-1 n'a pas confirmé le PTT CAT.")
            self.report("tx", active=True)
        if self.tx_owned:
            self.audio.write(data)
            self.last_mic = now

    def command(self, data):
        if not isinstance(data, dict):
            raise StationError("Commande invalide.")
        action = data.get("type")
        if action == "ping":
            self.report("pong")
        elif action == "listen":
            self.listen = data.get("enabled") is True
        elif action == "ptt":
            if data.get("pressed") is True:
                self.arm()
            else:
                self.release()
                self.report("tx", active=False)
                self.next_poll = 0
        elif action in ("frequency", "mode"):
            if self.tx_owned or self.pending_mic or self.tx_state() != "0":
                raise StationError("Réglage indisponible pendant le TX.")
            vfo = data.get("vfo")
            if vfo not in ("A", "B"):
                raise StationError("VFO invalide.")
            value = data.get("value")
            if action == "frequency":
                if type(value) is not int or not 30000 <= value <= 470000000:
                    raise StationError("Fréquence hors des limites CAT.")
                self.radio.set(f"F{vfo}{value:09d};")
                actual = int(self.radio.query(f"F{vfo};", rf"F{vfo}[0-9]{{9}};")[2:-1])
            else:
                if not isinstance(value, str) or value not in MODES:
                    raise StationError("Mode inconnu.")
                receiver = "0" if vfo == "A" else "1"
                self.radio.set(f"MD{receiver}{value};")
                actual = self.radio.query(f"MD{receiver};", rf"MD{receiver}[0-9A-J];")[3]
            self.next_poll = 0
            if actual != value:
                self.report("error", message="Le poste a appliqué une autre valeur.")
        else:
            raise StationError("Commande inconnue.")

    def check_deadlines(self):
        now = time.monotonic()
        timed_out = self.tx_owned and (
            now - self.last_mic >= MIC_TIMEOUT or now >= self.tx_deadline or not self.audio.writable()
        )
        if timed_out or (self.pending_mic and now >= self.pending_mic):
            self.release()
            self.report("tx", active=False, notice="PTT coupé par le serveur.")
            self.next_poll = 0
        if now - self.received > 5:
            raise EOFError

    def run(self, stop=None):
        frames = Frames(self.sock)
        try:
            self.report("hello", demo=self.demo, tx_available=self.tx_available(), rx_available=self.audio.readable())
            if self.audio.problem:
                print(self.audio.problem, flush=True)
                self.report("audio_error", message=self.audio.problem)
            while stop is None or not stop.is_set():
                self.check_deadlines()
                for kind, data in frames.read():
                    self.check_deadlines()
                    self.received = time.monotonic()
                    if kind == 2:
                        self.mic(data)
                    else:
                        try:
                            self.command(json.loads(data))
                        except StationError as exc:
                            if self.tx_owned:
                                raise
                            self.report("error", message=str(exc))
                if not (self.pending_mic or self.tx_owned) and time.monotonic() >= self.next_poll:
                    self.poll()
                    self.next_poll = time.monotonic() + 0.65
                for _ in range(4):
                    audio = self.audio.read()
                    if audio is None:
                        break
                    if self.listen and not self.tx_owned and not self.pending_mic:
                        send(self.sock, 2, audio)
        finally:
            self.release()


def authenticate(sock, secret):
    sock.settimeout(0.1)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    frames = Frames(sock)
    deadline = time.monotonic() + 4
    while time.monotonic() < deadline:
        received = list(frames.read())
        if not received:
            continue
        kind, payload = received[0]
        data = json.loads(payload) if kind == 1 else None
        if len(received) == 1 and not frames.buffer and isinstance(data, dict):
            token = data.get("token")
            if (data.get("type") == "hello" and data.get("version") == 1 and isinstance(token, str)
                    and hmac.compare_digest(token.encode(), secret.encode())):
                sock.settimeout(0.04)
                return
        send_json(sock, "error", message="Code d'accès ou version incorrects.")
        break
    raise EOFError


def serve(config, demo, stop=None, notify=None):
    address = ipaddress.IPv4Address(config["bind"])
    if not (address.is_loopback or address in TAILNET):
        raise ValueError("L'adresse doit être 127.0.0.1 ou l'adresse IPv4 Tailscale du PC.")
    if len(config["token"]) < 24 or not config["token"].isascii():
        raise ValueError("Utilise un code d'accès ASCII d'au moins 24 caractères.")
    client_ip = config.get("client_ip")
    if client_ip is not None and ipaddress.IPv4Address(client_ip) not in TAILNET:
        raise ValueError("client_ip doit être l'IPv4 Tailscale du téléphone ou null.")
    with socket.socket() as listener:
        listener.bind((str(address), int(config["port"])))
        listener.listen(2)
        listener.settimeout(0.5)
        endpoint = f"{address}:{config['port']}"
        print(f"{'SIMULATION' if demo else 'FTX-1'} sur {endpoint}", flush=True)
        if notify is not None:
            notify("listening", endpoint)
        if not demo and not config["allow_tx"]:
            print("PTT désactivé.", flush=True)
        while stop is None or not stop.is_set():
            try:
                sock, peer = listener.accept()
            except TimeoutError:
                continue
            with sock:
                remote = ipaddress.IPv4Address(peer[0])
                if address.is_loopback and not remote.is_loopback:
                    continue
                if address in TAILNET and (remote not in TAILNET or (client_ip and peer[0] != client_ip)):
                    continue
                # Only one active client has access to the serial port.
                radio = audio = None
                authenticated = False
                try:
                    authenticate(sock, config["token"])
                    radio = DemoRadio() if demo else Yaesu(config["com"], config["baud"], config["stop_bits"])
                    tx_device = config["tx_device"] if config["allow_tx"] else None
                    audio = DemoAudio() if demo else UsbAudio(config["rx_device"], tx_device)
                    authenticated = True
                    if notify is not None:
                        notify("connected", peer[0])
                        if audio.problem:
                            notify("warning", audio.problem)
                    Client(sock, radio, audio, config, demo).run(stop)
                except (EOFError, ConnectionError):
                    pass
                except (OSError, StationError, ValueError, RuntimeError) as exc:
                    print(f"{peer[0]} · {exc}", flush=True)
                    if notify is not None:
                        notify("warning", str(exc))
                    try:
                        send_json(sock, "error", message=str(exc))
                    except OSError:
                        pass
                finally:
                    try:
                        if audio is not None:
                            audio.close()
                    finally:
                        if radio is not None:
                            radio.close()
                        if authenticated and notify is not None:
                            notify("disconnected", endpoint)


def new_config():
    return dict(bind="127.0.0.1", client_ip=None, port=8751, token=secrets.token_urlsafe(27), com="COM5",
                baud=38400, stop_bits=1, rx_device=None, tx_device=None, allow_tx=False)


def main():
    parser = argparse.ArgumentParser(description="FTX-1 Roam · Serveur Windows")
    parser.add_argument("--config", type=Path, default=Path("station.json"))
    parser.add_argument("--init", action="store_true", help="Crée une configuration avec un code privé.")
    parser.add_argument("--devices", action="store_true", help="Affiche les ports COM et périphériques audio.")
    parser.add_argument("--demo", action="store_true", help="Simule la radio et l'audio, sans ouvrir de port COM.")
    options = parser.parse_args()
    if options.init:
        config = new_config()
        with options.config.open("x", encoding="utf-8") as file:
            json.dump(config, file, indent=2)
            file.write("\n")
        print(f"Configuration créée dans {options.config.resolve()}.")
        return
    if options.devices:
        import sounddevice as sd
        from serial.tools.list_ports import comports

        for port in comports():
            print(f"{port.device}: {port.description}")
        for index, info in enumerate(sd.query_devices()):
            api = sd.query_hostapis(info["hostapi"])["name"]
            print(f"{index}: {info['name']} [{api}] RX={info['max_input_channels']} TX={info['max_output_channels']}")
        return
    serve(json.loads(options.config.read_text(encoding="utf-8-sig")), options.demo)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except (OSError, ValueError, StationError, KeyError, TypeError) as exc:
        print(f"Erreur : {exc}", file=sys.stderr)
        sys.exit(1)
