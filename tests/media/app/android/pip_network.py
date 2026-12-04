#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""云端 AVD 的正式随机 UDP socket 接线；保持应用候选、授权及传输字节不变。"""
import ipaddress
import json
import re
import shlex

from formal_evidence import require


def udp_ports(text, uid):
    """只取本应用绑定所有 IPv4 网卡的 UDP socket，排除解码器的本地回环代理。"""
    ports = set()
    for line in text.splitlines()[1:]:
        fields = line.split()
        if len(fields) < 10:
            continue
        address, port = fields[1].split(':')
        if address == '00000000' and int(fields[7]) == uid and int(port, 16) > 0:
            ports.add(int(port, 16))
    return ports


class PipNetwork:
    def __init__(self, args, adb, package):
        self.args, self.adb, self.package = args, adb, package
        self.probe = None
        self.rules, self.redirects, self.rooted = [], [], []
        self.uids = {}
        self.document = {'status': 'pending', 'method': 'avd_udp_redir_host_uid_dnat', 'mappings': []}

    def save(self):
        (self.args.output / 'pip-network.json').write_text(
            json.dumps(self.document, indent=2) + '\n', encoding='utf-8')

    def command(self, serial, *args):
        try:
            result = self.adb(serial, *args, capture_output=True, text=True, timeout=15)
        except Exception as failure:
            with (self.args.output / 'pip-network-commands.txt').open('a', encoding='utf-8') as log:
                log.write(f'{serial} {shlex.join(args)}\n{failure}\n')
                log.write(str(getattr(failure, 'stdout', '') or '') + '\n' + str(getattr(failure, 'stderr', '') or '') + '\n')
            raise
        with (self.args.output / 'pip-network-commands.txt').open('a', encoding='utf-8') as log:
            log.write(f'{serial} {shlex.join(args)}\n{result.stdout}{result.stderr}\n')
        return result.stdout

    def prepare(self):
        try:
            require(self.args.advertise_ip == '10.0.2.2', 'PiP AVD route requires the existing 10.0.2.2 gateway')
            for role, serial in (('host', self.args.host), ('client', self.args.client)):
                require(re.fullmatch(r'emulator-\d+', serial), 'PiP NAT wiring requires hosted AVD serials')
                original_uid = self.command(serial, 'shell', 'id', '-u').strip()
                if original_uid != '0':
                    self.command(serial, 'root')
                    self.rooted.append(serial)
                    self.command(serial, 'wait-for-device')
                require(self.command(serial, 'shell', 'id', '-u').strip() == '0', 'AVD image does not allow adb root')
                self.uids[role] = int(self.command(serial, 'shell', 'run-as', self.package, 'id', '-u').strip())
                self.command(serial, 'shell', 'ip', '-4', 'addr', 'show')
                self.command(serial, 'shell', 'ip', '-4', 'route', 'show', 'table', 'all')
            self.command(self.args.host, 'shell', 'iptables', '-t', 'nat', '-S', 'OUTPUT')
            self.document.update(status='prepared', uids=self.uids)
        except Exception as failure:
            self.document.update(status='blocked', error=str(failure))
            raise
        finally:
            self.save()

    def configure(self, probe):
        address = ipaddress.IPv4Address(probe['bind_ip'])
        require(address in ipaddress.ip_network('10.0.2.0/24') and str(address) != '10.0.2.2',
                'formal client selected an unexpected AVD interface: ' + str(address))
        require(probe['uid'] == self.uids['client'] and probe['activity'] == 'MainActivity', 'wrong network probe owner')
        self.probe = probe
        self.document.update(status='configured', probe=probe)
        self.save()

    def tick(self):
        if self.probe is None:
            return
        # 实际 ephemeral port 在正式连接请求中创建，每轮从内核 socket 表读取。
        text = self.adb(self.args.client, 'shell', 'cat', '/proc/net/udp',
                        capture_output=True, text=True, timeout=10).stdout
        (self.args.output / 'pip-client-udp.txt').write_text(text, encoding='utf-8')
        known = {entry['guest_port'] for entry in self.document['mappings']}
        for port in sorted(udp_ports(text, self.uids['client']) - known):
            (self.args.output / f'pip-client-udp-{port}.txt').write_text(text, encoding='utf-8')
            external = self.args.client_port + len(self.redirects)
            require(0 < external <= 65535 and external != self.args.host_port, 'PiP redirect port collision')
            reply = self.command(self.args.client, 'emu', 'redir', 'add', f'udp:{external}:{port}')
            require('OK' in reply and 'KO:' not in reply, 'emulator refused dynamic UDP redirect')
            self.redirects.append(external)
            rule = ['-m', 'owner', '--uid-owner', str(self.uids['host']), '-p', 'udp',
                    '-d', self.probe['bind_ip'] + '/32', '--dport', str(port),
                    '-j', 'DNAT', '--to-destination', f'10.0.2.2:{external}']
            self.command(self.args.host, 'shell', 'iptables', '-t', 'nat', '-I', 'OUTPUT', '1', *rule)
            self.rules.append(rule)
            self.document['mappings'].append({'guest_ip': self.probe['bind_ip'], 'guest_port': port,
                                              'runner_port': external, 'uid': self.uids['client']})
            self.save()

    def close(self):
        errors = []
        if self.rules:
            try:
                counters = self.command(self.args.host, 'shell', 'iptables', '-t', 'nat', '-L', 'OUTPUT', '-n', '-v', '-x')
                (self.args.output / 'pip-host-nat-counters.txt').write_text(counters, encoding='utf-8')
            except Exception as failure:
                errors.append('NAT counters: ' + str(failure))
        for rule in reversed(self.rules):
            try:
                self.command(self.args.host, 'shell', 'iptables', '-t', 'nat', '-D', 'OUTPUT', *rule)
            except Exception as failure:
                errors.append('NAT cleanup: ' + str(failure))
        for port in reversed(self.redirects):
            try:
                reply = self.command(self.args.client, 'emu', 'redir', 'del', f'udp:{port}')
                require('OK' in reply and 'KO:' not in reply, 'emulator refused redirect cleanup')
            except Exception as failure:
                errors.append('redirect cleanup: ' + str(failure))
        for serial in reversed(self.rooted):
            try:
                self.command(serial, 'unroot')
                self.command(serial, 'wait-for-device')
            except Exception as failure:
                errors.append('adbd restore: ' + str(failure))
        self.document['cleanup_errors'] = errors
        self.save()
        return errors
