# SPDX-License-Identifier: AGPL-3.0-only
"""S1 子进程监管：先请求原入口关闭，再回收本次拥有的完整进程树。"""
import json
import subprocess
import time
from contextlib import ExitStack
from pathlib import Path


def dump(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


class ProcessTree:
    def __init__(self):
        import psutil
        self.psutil = psutil
        self.owned = {}

    def remember(self, process):
        try:
            root = self.psutil.Process(process.pid)
            for item in [root, *root.children(recursive=True)]:
                self.owned[item.pid] = item.create_time()
        except self.psutil.NoSuchProcess:
            pass

    def live(self):
        result = []
        for pid, created in self.owned.items():
            try:
                item = self.psutil.Process(pid)
                if item.create_time() == created and item.is_running():
                    result.append(item)
            except self.psutil.NoSuchProcess:
                pass
        return result

    def close(self):
        forced = []
        for item in reversed(self.live()):
            try:
                item.kill()
                forced.append(item.pid)
            except self.psutil.NoSuchProcess:
                pass
        _, alive = self.psutil.wait_procs(self.live(), timeout=10)
        if alive:
            raise RuntimeError('本次进程未回收：' + str([p.pid for p in alive]))
        return forced


def supervise(specs, exchange, output, timeout=420, grace=30, auxiliary=None):
    """specs 中只有本次 JVM；辅助 OS 窗口在 finally 独立回收，不参与媒体成功判定。"""
    report = dict(status='failed', processes={}, forced=[], cleanup_errors=[])
    tree = ProcessTree()
    processes = {}
    started = time.monotonic()
    abort = Path(exchange) / 'abort'
    with ExitStack() as stack:
        try:
            for role, spec in specs.items():
                log = stack.enter_context(Path(spec['log']).open('w', encoding='utf-8'))
                process = subprocess.Popen(spec['command'], cwd=spec['cwd'], env=spec['env'],
                                           stdout=log, stderr=subprocess.STDOUT)
                processes[role] = process
                tree.remember(process)
                report['processes'][role] = dict(pid=process.pid, exit_code=None)
                dump(Path(output) / 'processes.json', report)
            deadline = started + timeout
            while True:
                for process in processes.values():
                    tree.remember(process)
                codes = {role: process.poll() for role, process in processes.items()}
                if any(code is not None and code != 0 for code in codes.values()):
                    raise RuntimeError('子进程失败：' + str(codes))
                if auxiliary is not None and auxiliary.poll() is not None:
                    raise RuntimeError('真实 OS 输入反馈窗口提前退出')
                if all(code == 0 for code in codes.values()):
                    report['status'] = 'processes_completed'
                    break
                if time.monotonic() >= deadline:
                    raise TimeoutError('双端执行超时')
                time.sleep(.1)
        except BaseException as error:
            report['error'] = repr(error)
        finally:
            # 即使第二个进程启动失败，也通知已启动的一端走原有 Stop/ACK flush 链。
            try:
                if report['status'] != 'processes_completed':
                    abort.write_text('stop\n', encoding='utf-8')
                deadline = time.monotonic() + grace
                while any(p.poll() is None for p in processes.values()) and time.monotonic() < deadline:
                    for process in processes.values():
                        tree.remember(process)
                    time.sleep(.1)
            except Exception as error:
                report['cleanup_errors'].append(repr(error))
            try:
                report['forced'] = tree.close()
            except Exception as error:
                report['cleanup_errors'].append(repr(error))
            for role, process in processes.items():
                try:
                    report['processes'][role]['exit_code'] = process.wait(timeout=10)
                except Exception as error:
                    report['cleanup_errors'].append(role + ': ' + repr(error))
            if report['forced'] or report['cleanup_errors']:
                report['status'] = 'failed'
            report['elapsed_seconds'] = time.monotonic() - started
            dump(Path(output) / 'processes.json', report)
    return report
