import importlib.util
import os
import socket
import threading
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "srtla-ipv6-test-bridge.py"
spec = importlib.util.spec_from_file_location("srtla_bridge", str(SCRIPT))
bridge_module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge_module)


class BridgeTest(unittest.TestCase):
    def setUp(self):
        self.target = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.target.bind(("127.0.0.1", 0))
        self.target.settimeout(1)
        try:
            self.bridge = bridge_module.Bridge(("::1", 0), self.target.getsockname(),
                                               max_peers=2, idle_seconds=1)
        except OSError as error:
            self.target.close()
            self.skipTest("IPv6 loopback unavailable: {}".format(error))
        self.address = self.bridge.listener.getsockname()
        self.stopped = threading.Event()
        self.thread = threading.Thread(target=self.run_bridge)
        self.thread.start()
        self.clients = []

    def run_bridge(self):
        while not self.stopped.is_set():
            self.bridge.run_once(0.01)

    def tearDown(self):
        self.stopped.set()
        self.thread.join()
        self.bridge.close()
        self.target.close()
        for client in self.clients:
            client.close()

    def client(self):
        client = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
        client.bind(("::1", 0))
        client.settimeout(1)
        self.clients.append(client)
        return client

    def test_distinct_peers_and_replies(self):
        first, second = self.client(), self.client()
        first.sendto(b"first", self.address)
        first_data, first_peer = self.target.recvfrom(1024)
        second.sendto(b"second", self.address)
        second_data, second_peer = self.target.recvfrom(1024)
        self.assertEqual((first_data, second_data), (b"first", b"second"))
        self.assertNotEqual(first_peer, second_peer)
        self.target.sendto(b"reply 2", second_peer)
        self.target.sendto(b"reply 1", first_peer)
        self.assertEqual(first.recv(1024), b"reply 1")
        self.assertEqual(second.recv(1024), b"reply 2")

    def test_repeated_full_sized_datagrams(self):
        clients = [self.client(), self.client()]
        for sequence in range(150):
            for index, client in enumerate(clients):
                payload = bytes([index, sequence]) + bytes(1314)
                client.sendto(payload, self.address)
                received, peer = self.target.recvfrom(2048)
                self.assertEqual(received, payload)
                self.target.sendto(received, peer)
                self.assertEqual(client.recv(2048), payload)

    def test_peer_limit_and_expiry(self):
        first, second, third = self.client(), self.client(), self.client()
        for client in (first, second):
            client.sendto(b"open", self.address)
            self.target.recvfrom(1024)
        third.sendto(b"rejected", self.address)
        self.target.settimeout(0.1)
        with self.assertRaises(socket.timeout):
            self.target.recvfrom(1024)
        time.sleep(1.1)
        third.sendto(b"accepted", self.address)
        self.target.settimeout(1)
        self.assertEqual(self.target.recvfrom(1024)[0], b"accepted")

    def test_oversized_datagram_is_not_forwarded(self):
        client = self.client()
        client.sendto(b"x" * (bridge_module.MAX_DATAGRAM + 1), self.address)
        self.target.settimeout(0.1)
        with self.assertRaises(socket.timeout):
            self.target.recvfrom(4096)
        client.sendto(b"valid", self.address)
        self.target.settimeout(1)
        self.assertEqual(self.target.recvfrom(1024)[0], b"valid")


class ReceiverIntegrationTest(unittest.TestCase):
    @unittest.skipUnless(os.environ.get("SRTLA_TEST_RECEIVER_PORT"),
                         "requires an isolated local SRTLA receiver")
    def test_registration_and_keepalives_for_two_ipv6_peers(self):
        port = int(os.environ["SRTLA_TEST_RECEIVER_PORT"])
        bridge = bridge_module.Bridge(("::1", 0), ("127.0.0.1", port))
        stopped = threading.Event()

        def run_bridge():
            while not stopped.is_set():
                bridge.run_once(0.01)

        thread = threading.Thread(target=run_bridge)
        clients = [socket.socket(socket.AF_INET6, socket.SOCK_DGRAM) for _ in range(2)]
        thread.start()
        try:
            for client in clients:
                client.bind(("::1", 0))
                client.settimeout(2)
            address = bridge.listener.getsockname()
            clients[0].sendto(b"\x92\x00" + bytes(256), address)
            reg2 = clients[0].recv(512)
            self.assertEqual((len(reg2), reg2[:2]), (258, b"\x92\x01"))
            for client in clients:
                client.sendto(reg2, address)
                self.assertEqual(client.recv(512)[:2], b"\x92\x02")
            for client in clients:
                keepalive = b"\x90\x00" + bytes(30)
                client.sendto(keepalive, address)
                self.assertEqual(client.recv(512), keepalive)
        finally:
            stopped.set()
            thread.join()
            bridge.close()
            for client in clients:
                client.close()


if __name__ == "__main__":
    unittest.main()
