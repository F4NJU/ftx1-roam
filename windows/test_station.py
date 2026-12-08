import json
import socket
import struct
from threading import Thread
import time
import unittest

from station import AUDIO_BYTES, Client, DemoAudio, DemoRadio, authenticate, send, send_json


SECRET = "local-test-key-000000000000000000"


class StationTest(unittest.TestCase):
    def setUp(self):
        self.client, self.server = socket.socketpair()
        self.client.settimeout(4)
        self.input = self.client.makefile("rb")
        self.radio = DemoRadio()
        self.audio = DemoAudio()
        self.errors = []

    def tearDown(self):
        self.input.close()
        self.client.close()
        if hasattr(self, "thread"):
            self.thread.join(6)
            self.assertFalse(self.thread.is_alive())
        self.server.close()
        self.assertEqual(self.errors, [])

    def start(self, demo=True):
        def run():
            try:
                with self.server:
                    authenticate(self.server, SECRET)
                    Client(self.server, self.radio, self.audio, {"allow_tx": False}, demo).run()
            except (EOFError, ConnectionError):
                pass
            except Exception as exc:
                self.errors.append(exc)

        self.thread = Thread(target=run, daemon=True)
        self.thread.start()

    def read(self):
        header = self.input.read(3)
        if not header:
            raise EOFError
        kind, length = struct.unpack("!BH", header)
        data = self.input.read(length)
        return kind, json.loads(data) if kind == 1 else data

    def wait_for(self, kind, condition=lambda payload: True):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            received, data = self.read()
            if received == kind and condition(data):
                return data
        self.fail("Response not received")

    def login(self, demo=True):
        self.start(demo)
        send_json(self.client, "hello", version=1, token=SECRET)
        return self.wait_for(1, lambda data: data["type"] == "hello")

    def mic(self):
        send(self.client, 2, bytes(AUDIO_BYTES))

    def press(self):
        send_json(self.client, "ptt", pressed=True)
        self.mic()
        self.wait_for(1, lambda data: data["type"] == "tx" and data["active"])
        self.assertEqual(self.radio.tx, "1")

    def test_authentication(self):
        self.start()
        send_json(self.client, "hello", version=1, token="wrong")
        self.assertEqual(self.read()[1]["type"], "error")
        with self.assertRaises(EOFError):
            self.read()
        self.assertEqual(self.radio.tx, "0")

    def test_vfos_modes_and_receive_audio(self):
        self.login()
        send_json(self.client, "frequency", vfo="B", value=433500000)
        send_json(self.client, "mode", vfo="A", value="1")
        state = self.wait_for(1, lambda data: data["type"] == "state"
                              and data["vfos"]["B"]["hz"] == 433500000
                              and data["vfos"]["A"]["mode"] == "1")
        self.assertEqual(state["vfos"]["A"]["hz"], 14250000)
        send_json(self.client, "listen", enabled=True)
        audio = self.wait_for(2)
        self.assertEqual(len(audio), AUDIO_BYTES)
        self.assertNotEqual(audio, bytes(AUDIO_BYTES))

    def test_sub_meter_reply_can_differ_from_manual(self):
        query = self.radio.query
        self.radio.query = lambda command, pattern: (
            "SM0000;" if command == "SM1;" else query(command, pattern)
        )
        self.login()
        state = self.wait_for(1, lambda data: data["type"] == "state")
        self.assertIsNotNone(state["vfos"]["A"]["meter"])
        self.assertIsNone(state["vfos"]["B"]["meter"])

    def test_ptt_stays_off_without_microphone_and_when_disabled(self):
        hello = self.login(demo=False)
        self.assertFalse(hello["tx_available"])
        send_json(self.client, "ptt", pressed=True)
        self.mic()
        self.wait_for(1, lambda data: data["type"] == "error")
        self.assertEqual(self.radio.tx, "0")

    def test_ptt_releases_on_command(self):
        self.login()
        self.press()
        send_json(self.client, "ptt", pressed=False)
        self.wait_for(1, lambda data: data["type"] == "tx" and not data["active"])
        self.assertEqual(self.radio.tx, "0")

    def test_ptt_needs_audio_and_releases_when_it_stops(self):
        self.login()
        send_json(self.client, "ptt", pressed=True)
        self.wait_for(1, lambda data: data["type"] == "tx" and "notice" in data)
        self.assertEqual(self.radio.tx, "0")
        self.press()
        send_json(self.client, "ping")
        self.wait_for(1, lambda data: data["type"] == "tx" and "notice" in data)
        self.assertEqual(self.radio.tx, "0")
        self.mic()  # A late frame cannot re-key the radio.
        send_json(self.client, "ping")
        self.wait_for(1, lambda data: data["type"] == "pong")
        self.assertEqual(self.radio.tx, "0")

    def test_ptt_releases_on_disconnect(self):
        self.login()
        self.press()
        self.client.shutdown(socket.SHUT_RDWR)
        self.thread.join(1)
        self.assertEqual(self.radio.tx, "0")


if __name__ == "__main__":
    unittest.main()
