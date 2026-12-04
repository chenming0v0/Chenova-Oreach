# SPDX-License-Identifier: AGPL-3.0-only
"""只读检查独立v2模型、示例与JSON Schema；不执行任何编译器。"""
import copy
import json
import re
from pathlib import Path

from generate_stream_models import ROOT, generate


def main():
    from jsonschema import Draft202012Validator
    for path, text in generate().items():
        assert path.read_bytes() == text.encode('utf-8'), f'v2生成物漂移：{path}'
    schema = json.loads((ROOT / 'schema/stream-v2.schema.json').read_text(encoding='utf-8'))
    legacy = json.loads((ROOT / 'schema/media-v1.schema.json').read_text(encoding='utf-8'))
    Draft202012Validator.check_schema(schema)
    for name in ('MediaTarget', 'StreamOptions', 'SchemaVersion', 'MediaSessionId', 'Generation', 'VideoCodec', 'AudioMode'):
        assert schema['$defs'][name] == legacy['$defs'][name], f'v1引用内容被改写：{name}'
    validator = Draft202012Validator(schema)
    samples = json.loads((ROOT / 'schema/stream-v2-examples.json').read_text(encoding='utf-8'))
    rejected = 0

    def reject(value):
        nonlocal rejected
        assert not validator.is_valid(value), '非法v2文档未被Schema拒绝'
        rejected += 1

    for sample in samples:
        validator.validate(sample)
        wrong = copy.deepcopy(sample)
        wrong['value']['schema_version'] = 1
        reject(wrong)
        wrong = copy.deepcopy(sample)
        wrong['value']['unexpected'] = True
        reject(wrong)
        definition = schema['$defs'][sample['type']]
        for field in definition['required']:
            wrong = copy.deepcopy(sample)
            del wrong['value'][field]
            reject(wrong)
        if sample['value'].get('request_id') is not None:
            for request in ('', 'A' * 32, '0' * 31, 'g' * 32):
                wrong = copy.deepcopy(sample)
                wrong['value']['request_id'] = request
                reject(wrong)
        wrong = copy.deepcopy(sample)
        wrong['value']['target']['schema_version'] = 2
        reject(wrong)
        wrong = copy.deepcopy(sample)
        wrong['value']['target']['generation'] = 0
        reject(wrong)
    proof = (ROOT / 'src/stream_backend.rs').read_text(encoding='utf-8')
    assert 'Deserialize' not in '\n'.join(line for line in proof.splitlines() if not line.lstrip().startswith('///'))
    assert 'Arc::ptr_eq(&self.route, route)' in proof
    assert re.search(r'pub fn consume_for\s*\(\s*self\s*,', proof)
    assert not any(token in proof for token in ('std::thread::spawn', 'tokio::spawn'))
    print(json.dumps({'schema_examples': len(samples), 'schema_rejections': rejected,
                      'legacy_definitions_unchanged': True, 'proofs_not_deserializable': True,
                      'compiled': False, 'media_executed': False}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
