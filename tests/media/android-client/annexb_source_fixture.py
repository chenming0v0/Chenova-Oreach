# SPDX-License-Identifier: AGPL-3.0-only
"""Python 文件夹具：解释 AnnexBUnits 的有限语法树，只计算字节切片，不加载 JVM/媒体。"""
from types import SimpleNamespace


class Returned(Exception):
    def __init__(self, value):
        self.value = value


class Continued(Exception):
    pass


class Borrowed:
    def __init__(self, data):
        self.data = data

    def duplicate(self):
        return Borrowed(self.data)

    def remaining(self):
        return len(self.data)

    def get(self, target):
        target[:] = self.data


class Bytes:
    def __init__(self, capacity):
        self.data = bytearray()

    def write(self, data, start, length):
        self.data.extend(data[start:start + length])

    def toByteArray(self):
        return bytes(self.data)


class Parameters(list):
    def add(self, value):
        self.append(value)


class SourceFixture:
    def __init__(self, source, parser):
        self.source = source
        self.methods = {}
        self.visited = set()
        nodes = [parser.parse(source).root_node]
        while nodes:
            node = nodes.pop()
            if node.type == 'method_declaration':
                name = self.text(node.child_by_field_name('name'))
                self.methods.setdefault(name, []).append(node)
            nodes.extend(node.named_children)

    def text(self, node):
        return self.source[node.start_byte:node.end_byte].decode()

    def call(self, name, *args):
        candidates = self.methods[name]
        node = next(method for method in candidates
                    if len(method.child_by_field_name('parameters').named_children) == len(args))
        params = node.child_by_field_name('parameters').named_children
        env = {self.text(p.child_by_field_name('name')): v for p, v in zip(params, args)}
        env.update(Arrays=SimpleNamespace(copyOfRange=lambda d, a, b: bytes(d[a:b])),
                   MoonBridge=SimpleNamespace(BUFFER_TYPE_VPS=3, BUFFER_TYPE_SPS=1, BUFFER_TYPE_PPS=2))
        try:
            self.evaluate(node.child_by_field_name('body'), env)
        except Returned as result:
            return result.value
        raise AssertionError('函数没有返回值: ' + name)

    def assign(self, node, value, env):
        if node.type == 'identifier':
            env[self.text(node)] = value
        elif node.type == 'field_access':
            setattr(self.evaluate(node.child_by_field_name('object'), env),
                    self.text(node.child_by_field_name('field')), value)
        else:
            raise AssertionError('不支持赋值节点: ' + node.type)
        return value

    def evaluate(self, node, env):
        kind = node.type
        self.visited.add(kind)
        child = lambda field: self.evaluate(node.child_by_field_name(field), env)
        parts = node.named_children
        if kind in ('line_comment', 'block_comment'):
            return None
        if kind in ('block', 'expression_statement', 'parenthesized_expression'):
            value = None
            for part in parts:
                value = self.evaluate(part, env)
            return value
        if kind == 'identifier':
            return env[self.text(node)]
        if kind in ('decimal_integer_literal', 'hex_integer_literal'):
            return int(self.text(node), 0)
        if kind in ('true', 'false'):
            return kind == 'true'
        if kind == 'string_literal':
            return self.text(node)[1:-1]
        if kind == 'local_variable_declaration':
            for part in parts:
                if part.type == 'variable_declarator':
                    env[self.text(part.child_by_field_name('name'))] = self.evaluate(part.child_by_field_name('value'), env)
            return None
        if kind == 'field_access':
            value, field = child('object'), self.text(node.child_by_field_name('field'))
            return len(value) if field == 'length' else getattr(value, field)
        if kind == 'array_access':
            return child('array')[child('index')]
        if kind == 'array_creation_expression':
            dimension = next(n for n in parts if n.type == 'dimensions_expr')
            return bytearray(self.evaluate(dimension.named_children[0], env))
        if kind == 'binary_expression':
            left = child('left')
            operator = self.text(node.child_by_field_name('operator'))
            if operator == '||':
                return left or child('right')
            if operator == '&&':
                return left and child('right')
            right = child('right')
            operations = {'+': lambda: left + right, '-': lambda: left - right,
                          '<': lambda: left < right, '<=': lambda: left <= right,
                          '>=': lambda: left >= right, '>>': lambda: left >> right,
                          '==': lambda: left == right, '!=': lambda: left != right,
                          '&': lambda: left & right}
            return operations[operator]()
        if kind == 'ternary_expression':
            return child('consequence') if child('condition') else child('alternative')
        if kind == 'unary_expression':
            operator = self.text(node.child_by_field_name('operator'))
            return not child('operand') if operator == '!' else -child('operand')
        if kind == 'assignment_expression':
            left = node.child_by_field_name('left')
            value = child('right')
            if self.text(node.child_by_field_name('operator')) == '|=':
                value |= self.evaluate(left, env)
            return self.assign(left, value, env)
        if kind == 'update_expression':
            value = self.evaluate(parts[0], env) + 1
            return self.assign(parts[0], value, env)
        if kind == 'if_statement':
            branch = node.child_by_field_name('consequence' if child('condition') else 'alternative')
            return self.evaluate(branch, env) if branch else None
        if kind in ('for_statement', 'while_statement'):
            if kind == 'for_statement':
                child('init')
            iterations = 0
            while child('condition'):
                iterations += 1
                assert iterations < 100000, '夹具循环没有收敛'
                try:
                    child('body')
                except Continued:
                    pass
                if kind == 'for_statement':
                    child('update')
            return None
        if kind == 'continue_statement':
            raise Continued()
        if kind == 'return_statement':
            raise Returned(self.evaluate(parts[0], env))
        if kind == 'throw_statement':
            raise self.evaluate(parts[0], env)
        if kind in ('method_invocation', 'object_creation_expression'):
            args = [self.evaluate(n, env) for n in node.child_by_field_name('arguments').named_children]
            if kind == 'method_invocation':
                name = self.text(node.child_by_field_name('name'))
                obj = node.child_by_field_name('object')
                if obj:
                    receiver = self.evaluate(obj, env)
                    if name == 'equals': return receiver == args[0]
                    return getattr(receiver, name)(*args)
                return self.call(name, *args)
            name = self.text(node.child_by_field_name('type'))
            constructors = {'AnnexBUnits': lambda: SimpleNamespace(parameters=Parameters(), picture=None, idr=False),
                            'Parameter': lambda data, typ: SimpleNamespace(bytes=data, type=typ),
                            'ByteArrayOutputStream': Bytes, 'IllegalArgumentException': ValueError}
            return constructors[name](*args)
        raise AssertionError('未经审查的 Java 语法节点: ' + kind)


def check_fixtures(source, parser, fixtures):
    model = SourceFixture(source, parser)
    for fixture in fixtures:
        data = bytes.fromhex(fixture['au'])
        codec = fixture.get('codec', 'h264')
        try:
            result = model.call('copy', Borrowed(data), codec, fixture.get('keyframe', False))
        except ValueError:
            assert fixture.get('reject'), fixture['name']
            continue
        assert not fixture.get('reject'), fixture['name']
        assert result.picture.hex() == fixture['picture'], fixture['name']
        assert result.idr == fixture['idr'], fixture['name']
        assert [[p.type, p.bytes.hex()] for p in result.parameters] == fixture['parameters'], fixture['name']
    return len(fixtures)
