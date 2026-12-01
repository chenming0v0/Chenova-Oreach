# SPDX-License-Identifier: AGPL-3.0-only
"""核验指定旧失败产物，只发布原图字节与白名单失败摘要。"""
import hashlib
import json
from pathlib import PurePosixPath
import shutil
import stat
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REPOSITORY = 'chenming0v0/Chenova-Oreach'
REPOSITORY_ID = 1475747495
FIXTURE = {
    'repository': REPOSITORY,
    'head_sha': '71a4df200c0598da40a419c9f1cc0418111d10b6',
    'run_id': 46735646567, 'run_attempt': 1, 'artifact_id': 15541757614,
    'artifact_name': 'media-interactive-evidence-46735646567-1',
    'zip_size': 21221028,
    'zip_sha256': '61eec952833657973c0999c6a4ef4a360afad281b85c98b47eb234a11ad23c5c',
    'image_member': 'media-interactive-evidence/live-1.bmp',
    'image_sha256': '5adfe104168265f0976de25326ce556e06cb50c476593a58b26b1622a337d624',
    'evidence_sha256': 'c9ade2297ec4ca7a10d00824b816b54e1075fd400d9cfc72720e7da271ab395a',
}
EXPECTED = {'nonce': 'oreach-ee1039891fd0fcd2', 'input_text': 'round1-0daa749e5d'}
TOOL_SHA256 = 'ccd044d6cf16eaaad151260e1fcc5e3e1504cd1b8644e940b4f7ae3e315dd0d3'
MODEL_SHA256 = '7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2'
LOCK_SHA256 = 'e05f03d524277c7b48d224906ba22dfbe55060bbfa1bd6408e707dc9d27fc232'
API_ROOT = 'https://api.github.com/repos/' + REPOSITORY


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n',
                    encoding='utf-8', newline='\n')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_metadata(run, artifact):
    require(run['id'] == FIXTURE['run_id']
            and run['run_attempt'] == FIXTURE['run_attempt']
            and run['head_sha'] == FIXTURE['head_sha']
            and run['status'] == 'completed' and run['conclusion'] == 'failure',
            '旧 run/attempt/head 或失败状态不符')
    for key in ('repository', 'head_repository'):
        require(run[key]['id'] == REPOSITORY_ID and run[key]['full_name'] == REPOSITORY,
                '旧 run 不是指定同仓来源')
    require(artifact['id'] == FIXTURE['artifact_id']
            and artifact['name'] == FIXTURE['artifact_name']
            and artifact['size_in_bytes'] == FIXTURE['zip_size']
            and artifact['digest'] == 'sha256:' + FIXTURE['zip_sha256']
            and artifact['expired'] is False, '指定 artifact 身份、摘要或有效期不符')
    parent = artifact['workflow_run']
    require(parent['id'] == FIXTURE['run_id'] and parent['head_sha'] == FIXTURE['head_sha']
            and parent['repository_id'] == REPOSITORY_ID
            and parent['head_repository_id'] == REPOSITORY_ID,
            'artifact 关联 run/head/repository 不符')
    return {'fixture': dict(FIXTURE), 'api_run': {
        'id': run['id'], 'run_attempt': run['run_attempt'], 'head_sha': run['head_sha'],
        'repository_id': REPOSITORY_ID, 'status': run['status'], 'conclusion': run['conclusion']},
        'api_artifact': {key: artifact[key] for key in
                         ('id', 'name', 'size_in_bytes', 'digest', 'expired', 'workflow_run')}}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, newurl):
        return None


def api_request(suffix, token):
    return urllib.request.Request(API_ROOT + suffix, headers={
        'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28', 'User-Agent': 'Oreach-fixed-ocr-fixture'})


def download_archive(token, target, output):
    """鉴权仅发给固定 GitHub API；签名下载地址不落盘、不携带 token。"""
    opener = urllib.request.build_opener(NoRedirect())
    try:
        with opener.open(api_request(
                f"/actions/runs/{FIXTURE['run_id']}/attempts/{FIXTURE['run_attempt']}", token),
                timeout=60) as response:
            run = json.load(response)
        with opener.open(api_request(f"/actions/artifacts/{FIXTURE['artifact_id']}", token),
                         timeout=60) as response:
            artifact = json.load(response)
        provenance = validate_metadata(run, artifact)
        write_json(output / 'source.json', provenance)
        try:
            with opener.open(api_request(f"/actions/artifacts/{FIXTURE['artifact_id']}/zip", token),
                             timeout=60):
                raise ValueError('artifact API 未返回预期签名下载跳转')
        except urllib.error.HTTPError as error:
            if error.code != 302:
                raise
            location = error.headers.get('Location', '')
            error.close()
        url = urllib.parse.urlsplit(location)
        require(url.scheme == 'https' and url.hostname is not None
                and url.hostname.endswith('.blob.core.windows.net')
                and not url.username and not url.password and url.port in (None, 443),
                'artifact 签名下载来源不符')
        # 新请求无 Authorization；不跟随二次跳转，防止把凭据转发到对象存储。
        with opener.open(urllib.request.Request(location), timeout=120) as response:
            with target.open('wb') as stream:
                shutil.copyfileobj(response, stream)
    except urllib.error.URLError as error:
        # HTTPError 的 URL 可能含签名票据，公开错误只保留错误类别/状态码。
        raise RuntimeError(f'固定 artifact 下载失败：{type(error).__name__}, '
                           f'HTTP={getattr(error, "code", None)}') from None
    return provenance


def validate_members(archive):
    seen = set()
    for member in archive.infolist():
        name = member.orig_filename
        parts = name.rstrip('/').split('/')
        require(name and not PurePosixPath(name).is_absolute()
                and '\\' not in name and ':' not in name
                and all(part not in ('', '.', '..') for part in parts)
                and not stat.S_ISLNK(member.external_attr >> 16), 'ZIP 包含不安全成员路径')
        normalized = name.rstrip('/').casefold()
        require(normalized not in seen, 'ZIP 包含重复成员路径')
        seen.add(normalized)


def validate_identity(document):
    require(document['source_sha'] == FIXTURE['head_sha']
            and str(document['run_id']) == str(FIXTURE['run_id'])
            and str(document['run_attempt']) == str(FIXTURE['run_attempt']),
            '归档内部 source/run/attempt 不符')


def read_fixture(archive_path, output):
    data = archive_path.read_bytes()
    require(len(data) == FIXTURE['zip_size']
            and hashlib.sha256(data).hexdigest() == FIXTURE['zip_sha256'],
            '固定 ZIP 长度或 SHA-256 不符')
    with zipfile.ZipFile(archive_path) as archive:
        validate_members(archive)
        require(archive.testzip() is None, '固定 ZIP CRC 不符')
        raw_evidence = archive.read('media-interactive-evidence/live-evidence.json')
        require(hashlib.sha256(raw_evidence).hexdigest() == FIXTURE['evidence_sha256'],
                '旧失败证据 SHA-256 不符')
        evidence = json.loads(raw_evidence)
        build = json.loads(archive.read('media-interactive-evidence/BUILD-INFO.json'))
        tooling = json.loads(archive.read('media-interactive-preparation/tooling-manifest.json'))
        for document in (evidence, build, tooling):
            validate_identity(document)
        require(build['repository'] == REPOSITORY, '归档内部 repository 不符')
        require(evidence['status'] == 'failed' and evidence['rounds'] == [],
                '旧产物不是指定首轮失败')
        observation = evidence['last_os_observation']
        require(observation['nonce'] == EXPECTED['nonce']
                and observation['text'] == EXPECTED['input_text'], '固定预期文本与旧证据不符')
        require(tooling['executable_sha256'] == TOOL_SHA256
                and tooling['english_model_sha256'] == MODEL_SHA256, '旧 OCR 工具或模型不符')
        image = archive.read(FIXTURE['image_member'])
        require(hashlib.sha256(image).hexdigest() == FIXTURE['image_sha256']
                and evidence['artifacts']['live-1.bmp'] == FIXTURE['image_sha256'],
                '原始图片 SHA-256 不符')
    # 不解压整包：只写固定名字的 BMP，原始像素和文件头逐字节保留。
    fixture_dir = output / 'fixture'
    fixture_dir.mkdir()
    picture = fixture_dir / 'live-1.bmp'
    picture.write_bytes(image)
    summary = {'fixture': dict(FIXTURE), 'zip_crc_verified': True,
               'status': evidence['status'], 'stage': evidence['stage'], 'error': evidence['error'],
               'rounds': evidence['rounds'], 'expected': dict(EXPECTED),
               'expectation_source': 'original live-evidence.json / last_os_observation',
               'original_ocr_runs': [{key: record[key] for key in
                   ('round', 'command', 'returncode', 'input_image', 'input_image_sha256',
                    'stdout', 'stderr')} for record in evidence['ocr_runs']],
               'original_observation': {key: observation[key] for key in
                   ('nonce', 'text', 'button_clicks', 'buttons_down', 'keys_down', 'editor_focused')},
               'original_tooling': {key: tooling[key] for key in
                   ('version', 'executable_sha256', 'english_model_sha256', 'languages')}}
    write_json(output / 'original-failure.json', summary)
    return picture
