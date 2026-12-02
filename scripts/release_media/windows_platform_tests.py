# SPDX-License-Identifier: AGPL-3.0-only
"""266：验收正式 desktopApp JUnit XML，单独记录双机媒体条件跳过。"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from common import REPO, dump, identity, match_identity, producer_identity, read, require_cloud, sha256

SURFACE_CLASS = 'io.github.chenming0v0.oreach.desktop.media.shared.WindowsRemoteSurfaceTest'
SURFACE_METHODS = {
    'authenticatedGeometryAndIndependentFocusReachTheSameSurface',
    'absentGeometryDisablesNativePointerWithoutPreventingMediaStart',
    'closingGateDrainsBeforeRevokingSendAndSurvivesEffectCancellation',
}
STREAM_CLASS = 'io.github.chenming0v0.oreach.desktop.media.shared.WindowsStreamConfigurationTest'
STREAM_METHODS = {
    'defaultCapabilityHasBothRolesBoundToThisAttemptWithoutConfirmation',
    'currentHostRejectsEveryHigherCandidateBeforeNativeStart',
    'codecRecordsCannotCombineResolutionRateCodecOrBitDepth',
    'highHostOfferAndIntegerOrFiniteDecoderMaximaDoNotSupplyExactModeEvidence',
    'preferenceIsFrozenBeforeDispatcherEntry',
    'savingAcrossEveryStartupWaitOnlyAffectsTheNextApproval',
    'activeChangeAndInvalidSaveLeavePresentationAndResourcesIntact',
    'capabilitiesAreRefreshedAndUnavailableDecoderCannotStart',
    'foreignTrustedOfferFailsWithoutNativeStart',
    'nativeStartFailureKeepsRequestAndErrorUntilFullRelease',
    'cancellationDuringCapabilityReadCannotPublishCapabilityOrStart',
    'lateAcceptedTargetIsOnlyUsedForCleanup',
    'busyUnregisterDoesNotCloseConfigurationUntilRetryCompletes',
    'rejectedEntryReleasesConfigurationReservationAndHostDoesNotBeginClientAttempt',
    'runtimeFailureCannotTurnARequestIntoConfirmedStream',
    'currentAutoSampleSourceAllowsOnlyDefaultAndNeverClaimsConfigureAccepted',
    'currentSourceRejectsInflatedIncompleteAndUnsupportedEnvelopes',
    'missingOldAndForeignProbeSourcesCannotSupplyCandidateEvidence',
    'sampleCandidateHolesAndLaterSuccessCannotEnableHighModes',
    'failedAutoProbeReplacesOldSuccessAndHighRejectionNeverStartsNative',
    'nativeProbeFailureExplainsWhyCurrentCapabilitiesWereInvalidated',
    'realConfigEnvelopeAllowsOnlyItsContinuousPrefixAndKeepsHostEvidence',
    'realConfigSourceRejectsMalformedAndMultipleEnvelopes',
    'realConfigHighStartUsesRequestedFpsWithoutConfirmingThroughput',
    'realConfigCannotBypassHostLimitOrARefreshedFailure',
    'realConfigTruncationAndUnknownVersionsCannotFillMissingModes',
}
CURRENT_STREAM_CLASS = 'io.github.chenming0v0.oreach.desktop.media.shared.WindowsCurrentStreamConfigurationTest'
CURRENT_STREAM_METHODS = {
    'controllerDelegatesTheSameOwnerAndDefaultUnsupportedHasNoRequests',
    'actualInitialOptionsRemainBoundWhenNextPreferenceChanges',
    'foreignSessionAndUnconfirmedRevisionCannotAttach',
    'retirementBeforeLateStatusCannotReviveTheOwner',
    'legacyStatusFailureStaysOutOfTheMediaStopPath',
    'platformKeepsSurfaceVolumeAndFullscreenAcrossUnsupported',
}
INPUT_QUEUE_CLASS = 'io.github.chenming0v0.oreach.desktop.media.client.DesktopInputQueueTest'
INPUT_QUEUE_METHODS = {
    'queuedInputCannotCrossPauseAndResumeAndFreshBatchSurvives',
    'pauseWaitsForInFlightBatchAndRejectsAlreadyQueuedInput',
    'stopDuringPauseReleasesWithoutReopeningRetiredInput',
    'retiredTargetDropsPendingInputWithoutReportingFailure',
    'queuedReleaseAllCannotCrossEpochButStopStillReleases',
    'legacyQueueKeepsCoalescingBatchLimitAndFinalRelease',
    'failedSendStillReleasesOriginalTargetOnDrain',
    'drainAndReleaseClosesEnqueueWithoutPriorStopCall',
}
INPUT_MAPPER_CLASS = 'io.github.chenming0v0.oreach.desktop.media.client.DesktopInputMapperTest'
INPUT_MAPPER_METHODS = {
    'resumedEpochAllowsHeldKeyAndDropsPausedKey',
    'legacyMapperPreservesUnicodeChunksAndFinalRelease',
}
CLOUD_CASE = ('io.github.chenming0v0.oreach.desktop.media.app.NativeMediaWindowCloudTest',
              'realWindowApprovalCancellationPresentationAndReconnect')
CLOUD_REASON = '需要两台真实云端Windows、交互桌面及host/client交换环境；未启用OREACH_MEDIA_APP_CLOUD=true，不能计为真实媒体通过。'


def expected_tests(source):
    """当前平台测试为普通JUnit4方法；源码清单要求完整执行，并核对必须保留的方法。"""
    expected, files = set(), {}
    for path in sorted(source.rglob('*.kt')):
        text = path.read_text(encoding='utf-8')
        annotations = re.findall(r'@Test\b', text)
        if not annotations:
            continue
        methods = re.findall(r'@Test\s+fun\s+(\w+)\s*\(', text)
        package = re.search(r'^package\s+([\w.]+)', text, re.MULTILINE)
        if len(methods) != len(annotations) or not package or not re.search(r'\bclass\s+' + path.stem + r'\b', text):
            raise ValueError('无法完整识别平台测试清单：' + str(path))
        cases = {(package.group(1) + '.' + path.stem, method) for method in methods}
        if len(cases) != len(methods) or expected & cases:
            raise ValueError('源码测试名称重复：' + str(path))
        expected.update(cases)
        files[path.relative_to(source).as_posix()] = sha256(path)
    required = ({(SURFACE_CLASS, method) for method in SURFACE_METHODS} | {CLOUD_CASE}
                | {(STREAM_CLASS, method) for method in STREAM_METHODS}
                | {(CURRENT_STREAM_CLASS, method) for method in CURRENT_STREAM_METHODS}
                | {(INPUT_QUEUE_CLASS, method) for method in INPUT_QUEUE_METHODS}
                | {(INPUT_MAPPER_CLASS, method) for method in INPUT_MAPPER_METHODS})
    if not required <= expected:
        raise ValueError('源码缺少正式画面、流配置、原生输入或双机媒体必需测试')
    return expected, files


def inspect_results(results, expected, cloud_enabled):
    cases, files, errors = {}, {}, []
    paths = sorted(results.glob('TEST-*.xml'))
    if not paths:
        errors.append('缺少desktopApp JUnit XML；未执行、编译失败或测试被过滤均不能通过')
    for path in paths:
        files[path.name] = sha256(path)
        try:
            root = ET.parse(path).getroot()
            if root.tag not in ('testsuite', 'testsuites'):
                raise ValueError('根节点不是JUnit testsuite/testsuites')
            suites = list(root.iter('testsuite'))
            if not suites:
                raise ValueError('JUnit没有测试套件')
            for suite in suites:
                counts = dict(tests=0, failures=0, errors=0, skipped=0)
                for case in suite.findall('testcase'):
                    counts['tests'] += 1
                    classname, name = case.get('classname', ''), case.get('name', '').removesuffix('()')
                    key = (classname, name)
                    failure, error, skip = case.find('failure'), case.find('error'), case.find('skipped')
                    counts['failures'] += int(failure is not None)
                    counts['errors'] += int(error is not None)
                    counts['skipped'] += int(skip is not None)
                    status = 'failed' if failure is not None or error is not None else 'skipped' if skip is not None else 'passed'
                    record = dict(classname=classname, name=name, status=status, xml=path.name)
                    if key in cases:
                        errors.append('XML测试记录重复：' + '.'.join(key))
                    cases[key] = record
                    if status == 'failed':
                        errors.append('平台测试失败：' + '.'.join(key))
                    if status == 'skipped':
                        record['message'] = skip.get('message', '') or (skip.text or '').strip()
                        if key == CLOUD_CASE and not cloud_enabled:
                            record['reason'] = CLOUD_REASON
                        else:
                            errors.append('不允许跳过：' + '.'.join(key))
                    if key == CLOUD_CASE and status == 'passed' and not cloud_enabled:
                        errors.append('未启用双机环境却报告真实媒体通过')
                for field, count in counts.items():
                    if int(suite.get(field, '-1')) != count:
                        errors.append(f'{path.name}的{field}计数与testcase不符')
        except (ET.ParseError, ValueError, OSError) as error:
            errors.append(f'{path.name}无法验收：{error}')
    for key in sorted(expected - cases.keys()):
        errors.append('XML缺少源码测试：' + '.'.join(key))
    for key in sorted(cases.keys() - expected):
        errors.append('XML包含源码清单外测试：' + '.'.join(key))
    for method in sorted(SURFACE_METHODS):
        if cases.get((SURFACE_CLASS, method), {}).get('status') != 'passed':
            errors.append('正式画面必需测试未实际通过：' + method)
    for method in sorted(STREAM_METHODS):
        if cases.get((STREAM_CLASS, method), {}).get('status') != 'passed':
            errors.append('正式流配置必需测试未实际通过：' + method)
    for classname, methods in ((CURRENT_STREAM_CLASS, CURRENT_STREAM_METHODS),
                               (INPUT_QUEUE_CLASS, INPUT_QUEUE_METHODS), (INPUT_MAPPER_CLASS, INPUT_MAPPER_METHODS)):
        for method in sorted(methods):
            if cases.get((classname, method), {}).get('status') != 'passed':
                errors.append('当前流与原生输入必需测试未实际通过：' + classname + '.' + method)
    return dict(totals={status: sum(case['status'] == status for case in cases.values())
                        for status in ('passed', 'failed', 'skipped')},
                cases=[cases[key] for key in sorted(cases)], xml_sha256=files, errors=errors)


def audit(args):
    report = dict(schema=1, status='failed', task=':desktopApp:test',
                  gradle_outcome=os.environ.get('PLATFORM_TEST_OUTCOME', 'unknown'),
                  source_sha=os.environ.get('GITHUB_SHA'), repository=os.environ.get('GITHUB_REPOSITORY'),
                  run_id=os.environ.get('GITHUB_RUN_ID'), run_attempt=os.environ.get('GITHUB_RUN_ATTEMPT'),
                  job=os.environ.get('GITHUB_JOB'),
                  producer_requested=dict(run_id=args.producer_run, run_attempt=args.producer_attempt),
                  cloud_media_enabled=os.environ.get('OREACH_MEDIA_APP_CLOUD') == 'true',
                  cloud_media_status='not_observed', errors=[])
    report['run_url'] = (f"{os.environ.get('GITHUB_SERVER_URL', 'https://github.com')}/{report['repository']}"
                         f"/actions/runs/{report['run_id']}/attempts/{report['run_attempt']}")
    errors = report['errors']
    try:
        require_cloud()
        consumer = identity()
        report['consumer'] = consumer
        report['checked_out_sha'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=REPO, text=True).strip()
        if report['checked_out_sha'] != consumer['source_sha']:
            raise ValueError('实际checkout与工作流SHA不一致')
        producer = read(args.producer)
        report['producer'] = producer
        match_identity(producer, producer_identity(producer, args.producer_run, args.producer_attempt))
        report['producer_manifest_sha256'] = sha256(args.producer)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as error:
        errors.append('来源校验失败：' + str(error))
    if report['gradle_outcome'] != 'success':
        errors.append('正式desktopApp Gradle测试步骤未成功：' + report['gradle_outcome'])
    try:
        expected, files = expected_tests(args.source)
        report['test_sources_sha256'] = files
        report['expected_tests'] = len(expected)
        inspected = inspect_results(args.results, expected, report['cloud_media_enabled'])
        errors.extend(inspected.pop('errors'))
        report.update(inspected)
        cloud = next((case for case in report['cases'] if (case['classname'], case['name']) == CLOUD_CASE), None)
        if cloud:
            report['cloud_media_status'] = cloud['status']
    except (ValueError, OSError) as error:
        errors.append('JUnit验收失败：' + str(error))
    html = args.reports / 'index.html'
    if html.is_file():
        report['html_index_sha256'] = sha256(html)
    else:
        errors.append('缺少desktopApp HTML测试报告')
    report['status'] = 'failed' if errors else 'passed'
    dump(args.output, report)
    summary = [f"### 正式Windows平台测试门禁：{report['status']}",
               f"源码：`{report['source_sha']}`；run/attempt：{report['run_id']}/{report['run_attempt']}",
               f"producer：{args.producer_run}/{args.producer_attempt}",
               f"JUnit：{report.get('totals', {})}",
               f"双机真实媒体用例：{report['cloud_media_status']}"]
    if report['cloud_media_status'] == 'skipped':
        summary.append(CLOUD_REASON)
    summary.extend('- ' + error for error in errors)
    text = '\n\n'.join(summary) + '\n'
    args.output.with_suffix('.md').write_text(text, encoding='utf-8', newline='\n')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as target:
            target.write(text)
    print(text)
    return 1 if errors else 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, default=REPO / 'desktopApp/src/test/kotlin')
    parser.add_argument('--results', type=Path, default=REPO / 'desktopApp/build/test-results/test')
    parser.add_argument('--reports', type=Path, default=REPO / 'desktopApp/build/reports/tests/test')
    parser.add_argument('--producer', type=Path, default=REPO / 'build/release-incoming/producer.json')
    parser.add_argument('--producer-run', required=True)
    parser.add_argument('--producer-attempt', required=True)
    parser.add_argument('--output', type=Path, default=REPO / 'dist/checks/windows-platform-tests/gate.json')
    raise SystemExit(audit(parser.parse_args()))
