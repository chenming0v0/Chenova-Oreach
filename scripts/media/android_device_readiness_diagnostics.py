# SPDX-License-Identifier: AGPL-3.0-only
"""API34 Google APIs AVD 的纯文本诊断；本模块不执行设备命令。"""
from dataclasses import dataclass
import hashlib
import re
import xml.etree.ElementTree as ET

LAUNCHER = 'com.google.android.apps.nexuslauncher'
SETTINGS = 'com.android.settings'
PRODUCT = 'io.github.chenming0v0.oreach'
LAUNCHER_DIALOG = "Pixel Launcher isn't responding"
SYSTEM_PROCESSES = {'android', 'system_server', 'com.android.systemui', SETTINGS,
                    'com.google.android.gms', 'com.google.android.gms.persistent'}


@dataclass(frozen=True)
class Fault:
    kind: str
    process: str
    pid: str
    signature: str


def faults_from_log(text):
    """同时读取 ActivityManager、events 和 Java/native 崩溃，保留事件身份。"""
    lines = text.splitlines()
    faults = []
    for index, line in enumerate(lines):
        kind, process, pid = None, '', ''
        match = re.search(r'\bActivityManager:\s+ANR in ([\w.:]+)(?:\s|$)', line)
        if match:
            kind, process = 'anr', match[1]
            following = '\n'.join(lines[index + 1:index + 4])
            pid_match = re.search(r'\bActivityManager:\s+PID:\s*(\d+)\b', following)
            pid = pid_match[1] if pid_match else ''
        match = re.search(r'\b(am_anr|am_crash)\s*:\s*\[\d+,(\d+),([^,]+),', line)
        if match:
            kind, pid, process = ('anr' if match[1] == 'am_anr' else 'crash'), match[2], match[3]
        if re.search(r'\bAndroidRuntime:\s+FATAL EXCEPTION:', line):
            kind = 'crash'
            following = '\n'.join(lines[index + 1:index + 6])
            match = re.search(r'\bAndroidRuntime:\s+Process:\s*([^,]+),\s*PID:\s*(\d+)', following)
            process, pid = (match[1], match[2]) if match else ('unknown', '')
        if re.search(r'\blibc\s*:\s*Fatal signal ', line):
            kind, process = 'crash', 'unknown'
        if kind:
            faults.append(Fault(kind, process, pid, hashlib.sha256(line.encode()).hexdigest()))
    return faults


def properties(text):
    return dict(re.findall(r'^\[([^\]]+)\]: \[(.*)\]\s*$', text, re.MULTILINE))


def current_focus(text):
    matches = re.findall(r'^\s*mCurrentFocus=Window\{[^\n]*?\bu0 (.+?)\}\s*$', text, re.MULTILINE)
    if len(matches) == 1:
        return matches[0]
    if not matches and re.search(r'^\s*mCurrentFocus=null\s*$', text, re.MULTILINE):
        return ''
    raise ValueError('Missing or ambiguous current focus')


def process_ids(text, process):
    return {match[1] for line in text.splitlines()
            if (match := re.fullmatch(r'\s*(\d+)\s+' + re.escape(process) + r'\s*', line))}


def focus_package(focus):
    match = re.fullmatch(r'([\w.]+)/[\w.$]+', focus)
    return match[1] if match else ''


def diagnose_context(window, processes, logcat):
    """缺少 UI XML 时仍先拒绝已记录的故障与未知前台窗口。"""
    faults = faults_from_log(logcat)
    result = {'kind': 'clear', 'reason': '', 'focus': '',
              'faults': [vars(fault) for fault in faults], 'interactive_packages': []}
    # 产品故障优先报告，系统故障也不能被冷启动重采样掩盖。
    other = [fault for fault in faults if fault.process != LAUNCHER or fault.kind != 'anr']
    if other:
        if any(fault.process.startswith(PRODUCT) for fault in other):
            reason = 'product_failure'
        elif any(fault.process in SYSTEM_PROCESSES for fault in other):
            reason = 'system_failure_requires_fresh_boot'
        else:
            reason = 'unhandled_process_failure'
        return dict(result, kind='blocked', reason=reason)
    focus = result['focus'] = current_focus(window)
    if focus.startswith('Application Not Responding:'):
        if focus != f'Application Not Responding: {LAUNCHER}':
            return dict(result, kind='blocked', reason='unverified_dialog')
    elif focus and focus_package(focus) not in {LAUNCHER, SETTINGS} and not focus_package(focus).startswith(PRODUCT):
        return dict(result, kind='blocked', reason='unhandled_foreground_window')
    return result


def diagnose(xml, window, processes, logcat):
    result = diagnose_context(window, processes, logcat)
    if result['kind'] == 'blocked':
        return result
    focus = result['focus']
    if xml is None:
        if focus.startswith('Application Not Responding:'):
            return dict(result, kind='blocked', reason='unverified_dialog')
        return dict(result, kind='unavailable', reason='ui_hierarchy_unavailable')
    root = ET.fromstring(xml)
    if root.tag != 'hierarchy' or not list(root.iter('node')):
        raise ValueError('UI hierarchy is empty or invalid')
    nodes = list(root.iter('node'))
    faults = faults_from_log(logcat)
    result['interactive_packages'] = sorted({node.get('package', '') for node in nodes
        if node.get('enabled') == 'true' and node.get('clickable') == 'true'
        and node.get('visible-to-user', 'true') == 'true'})
    titles = [node for node in nodes if node.get('resource-id', '').endswith('/alertTitle')]
    errors = [node for node in nodes if '/aerr_' in node.get('resource-id', '')]
    if titles or errors or focus.startswith('Application Not Responding:'):
        exact_title = len(titles) == 1 and titles[0].get('package') == 'android' and titles[0].get('text') == LAUNCHER_DIALOG
        controls = {node.get('resource-id') for node in errors
                    if node.get('package') == 'android' and node.get('enabled') == 'true'}
        pids = process_ids(processes, LAUNCHER)
        exact_process = len(pids) == 1 and any(fault.pid in pids for fault in faults)
        if (exact_title and controls == {'android:id/aerr_close', 'android:id/aerr_wait'}
                and focus == f'Application Not Responding: {LAUNCHER}' and exact_process):
            return dict(result, kind='launcher_anr', reason='verified_launcher_anr', pid=next(iter(pids)))
        return dict(result, kind='blocked', reason='unverified_dialog')
    package = focus_package(focus)
    # 授权和未知前台窗口在发送 HOME/启动 Settings 之前阻断。
    if focus and package not in {LAUNCHER, SETTINGS} and not package.startswith(PRODUCT):
        return dict(result, kind='blocked', reason='unhandled_foreground_window')
    return result
