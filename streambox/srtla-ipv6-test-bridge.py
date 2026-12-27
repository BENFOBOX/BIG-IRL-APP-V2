#!/usr/bin/env python3
"""Experimental, bounded IPv6-to-IPv4 UDP bridge for SRTLA testing."""

import argparse
import selectors
import socket
import time


MAX_DATAGRAM = 2048


class Bridge:
    def __init__(self, listen, target, max_peers=8, idle_seconds=120):
        if not 1 <= max_peers <= 64 or not 1 <= idle_seconds <= 3600:
            raise ValueError("Invalid peer limit or idle timeout")
        self.selector = selectors.DefaultSelector()
        self.listener = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
        try:
            self.listener.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
            self.listener.bind(listen)
            self.listener.setblocking(False)
            self.selector.register(self.listener, selectors.EVENT_READ, None)
        except Exception:
            self.listener.close()
            self.selector.close()
            raise
        self.target = target
        self.max_peers = max_peers
        self.idle_seconds = idle_seconds
        self.peers = {}
        self.dropped = 0

    def close_peer(self, address):
        peer, _ = self.peers.pop(address)
        self.selector.unregister(peer)
        peer.close()

    def close(self):
        for address in list(self.peers):
            self.close_peer(address)
        self.selector.unregister(self.listener)
        self.listener.close()
        self.selector.close()

    def run_once(self, timeout=1):
        for key, _ in self.selector.select(timeout):
            try:
                data, _, flags, address = key.fileobj.recvmsg(MAX_DATAGRAM)
                if flags & socket.MSG_TRUNC:
                    self.dropped += 1
                    continue
                if key.data is None:
                    if address not in self.peers:
                        if len(self.peers) >= self.max_peers:
                            self.dropped += 1
                            continue
                        peer = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                        try:
                            peer.setblocking(False)
                            peer.connect(self.target)
                            self.selector.register(peer, selectors.EVENT_READ, address)
                        except OSError:
                            peer.close()
                            raise
                        self.peers[address] = (peer, time.monotonic())
                    peer, _ = self.peers[address]
                    self.peers[address] = (peer, time.monotonic())
                    peer.send(data)
                else:
                    address = key.data
                    peer, _ = self.peers[address]
                    self.peers[address] = (peer, time.monotonic())
                    self.listener.sendto(data, address)
            except OSError:
                self.dropped += 1
        cutoff = time.monotonic() - self.idle_seconds
        for address, (_, last_seen) in list(self.peers.items()):
            if last_seen < cutoff:
                self.close_peer(address)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--listen-host", default="::1")
    parser.add_argument("--listen-port", type=int, default=10012)
    parser.add_argument("--target-port", type=int, default=10013)
    parser.add_argument("--max-peers", type=int, default=8)
    parser.add_argument("--idle-seconds", type=int, default=120)
    args = parser.parse_args()
    if not 1 <= args.listen_port <= 65535 or not 1 <= args.target_port <= 65535:
        parser.error("Ports must be between 1 and 65535")
    bridge = Bridge((args.listen_host, args.listen_port), ("127.0.0.1", args.target_port),
                    args.max_peers, args.idle_seconds)
    try:
        while True:
            bridge.run_once()
    except KeyboardInterrupt:
        print("Bridge stopped; dropped datagrams:", bridge.dropped)
    finally:
        bridge.close()


if __name__ == "__main__":
    main()
