// RPC 客户端对拍（node miniprogram/tests/rpc-client.test.js）——对齐 ZCode v4.2.0 channels.shared.ts 200..205 响应码 + ReadOnlyGate。
const assert = require('assert');
const rpc = require('../utils/rpc-serialization.js');
const clientFactory = require('../utils/rpc-client.js');

let passed = 0;
let failed = 0;
const cases = [];

function test(name, fn) {
  cases.push([name, fn]);
}

function fakeSocket() {
  const sent = [];
  const messageCbs = [];
  const closeCbs = [];
  return {
    sent: sent,
    send: function (bytes) { sent.push(bytes); },
    onMessage: function (cb) { messageCbs.push(cb); },
    onClose: function (cb) { closeCbs.push(cb); },
    deliver: function (bytes) { messageCbs.forEach(function (cb) { cb(bytes); }); },
    closeFromServer: function () { closeCbs.forEach(function (cb) { cb(); }); },
  };
}

test('call：请求帧 = [100, id, channel, command] + args；服务端 201 PromiseSuccess resolve', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  const promise = client.call('project', 'readTree', [{ includeDeleted: true }]);
  assert.strictEqual(socket.sent.length, 1);
  const parsed = rpc.parseFramePayload(socket.sent[0].subarray(13));
  assert.deepStrictEqual(parsed.header, [100, 1, 'project', 'readTree']);
  assert.deepStrictEqual(parsed.body, [{ includeDeleted: true }]);
  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 1, { projects: [] }));
  return promise.then(function (value) {
    assert.deepStrictEqual(value, { projects: [] });
  });
});

test('call：202 PromiseError / 203 PromiseErrorObj 完整透传错误 message/name/code', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  const p1 = client.call('zcode-agent', 'readSession', [{ sessionId: 'x' }]);
  const p2 = client.call('zcode-agent', 'readSession', [{ sessionId: 'y' }]);
  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_ERROR, 1, {
    name: 'SessionNotFound',
    message: 'session x not found',
    code: 'SESSION_NOT_FOUND',
    traceId: 'trace-1',
  }));
  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_ERROR_OBJ, 2, {
    message: 'raw obj fault',
    detail: 'bad state',
  }));
  return Promise.all([
    p1.then(function () { throw new Error('应 reject'); }, function (err) {
      assert.strictEqual(err.message, 'session x not found');
      assert.strictEqual(err.name, 'SessionNotFound');
      assert.strictEqual(err.code, 'SESSION_NOT_FOUND');
      assert.strictEqual(err.traceId, 'trace-1');
    }),
    p2.then(function () { throw new Error('应 reject'); }, function (err) {
      assert.strictEqual(err.message, 'raw obj fault');
      assert.strictEqual(err.data.detail, 'bad state');
    }),
  ]);
});

test('call：误用旧 100 请求码当回包会被忽略（不误匹配反向请求）', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket, { timeoutMs: 50 });
  const p = client.call('zcode-agent', 'ping');
  // 模拟服务端发来的反向请求 [100, 1, ...]，不应错当成回执
  socket.deliver(rpc.buildRequestFrame(1, 'reverse', 'noop', []));
  return p.then(
    function () { throw new Error('不应被反向请求误 resolve'); },
    function (err) { assert.ok(/超时/.test(err.message)); },
  );
});

test('call：迟到响应静默丢弃（不误投后继请求）', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket, { timeoutMs: 40 });
  const p1 = client.call('zcode-agent', 'slow');
  return p1.then(
    function () { throw new Error('应超时'); },
    function (err) {
      assert.ok(/超时/.test(err.message));
      socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 1, 'late'));
      const p2 = client.call('zcode-agent', 'next');
      socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 2, 'ok2'));
      return p2.then(function (value) {
        assert.strictEqual(value, 'ok2');
      });
    },
  );
});

test('call：socket 关闭 reject 所有 pending', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  const p1 = client.call('a', 'b');
  const p2 = client.call('a', 'c');
  socket.closeFromServer();
  return Promise.all([
    p1.then(function () { throw new Error('应 reject'); }, function (e) { return e; }),
    p2.then(function () { throw new Error('应 reject'); }, function (e) { return e; }),
  ]).then(function (errors) {
    assert.ok(errors.every(function (e) { return /已关闭/.test(e.message); }));
    assert.strictEqual(client.isClosed(), true);
  });
});

test('listen：EventListen(102) → EventFire(204) 按 id 分发；EventError(205) 回调；退订发 EventDispose(103)', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  const received = [];
  const errors = [];
  const unsubscribe = client.listen('zcode-agent', 'onDynamicConversationFrame', { workspacePath: '/ws' }, function (body) {
    received.push(body);
  }, function (err) {
    errors.push(err);
  });
  const reg = rpc.parseFramePayload(socket.sent[0].subarray(13));
  assert.deepStrictEqual(reg.header, [102, 1, 'zcode-agent', 'onDynamicConversationFrame']);

  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_EVENT_FIRE, 1, { topic: 'conversation/s1' }));
  assert.strictEqual(received.length, 1);
  assert.deepStrictEqual(received[0], { topic: 'conversation/s1' });

  unsubscribe();
  const dispose = rpc.parseFramePayload(socket.sent[1].subarray(13));
  assert.deepStrictEqual(dispose.header, [103, 1]);
  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_EVENT_FIRE, 1, { topic: 'conversation/s1' }));
  assert.strictEqual(received.length, 1);

  // 第二个订阅测试 205 EventError
  client.listen('zcode-agent', 'onDynamicConversationFrame', { workspacePath: '/ws' }, function () {}, function (err) {
    errors.push(err);
  });
  socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_EVENT_ERROR, 2, { name: 'SubFailed', message: 'denied' }));
  assert.strictEqual(errors.length, 1);
  assert.strictEqual(errors[0].message, 'denied');
});

test('Initialize(200) + rawPayload 模式：排队直到 [200] 到达后发送并收包', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket, { rawPayload: true, requireInitialize: true });
  assert.strictEqual(client.isInitialized(), false);
  const waitInit = client.waitForInitialize(1000);
  const p = client.call('zcode-agent', 'helloConversationV4', []);
  assert.strictEqual(socket.sent.length, 0, 'Initialize 前不得发包');
  socket.deliver(rpc.buildResponsePayload(rpc.RESPONSE_INITIALIZE));
  return waitInit.then(function () {
    assert.strictEqual(client.isInitialized(), true);
    assert.strictEqual(socket.sent.length, 1, 'Initialize 后刷出排队请求');
    const req = rpc.parseFramePayload(socket.sent[0]);
    assert.deepStrictEqual(req.header, [100, 1, 'zcode-agent', 'helloConversationV4']);
    socket.deliver(rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, 1, { protocolVersion: 3 }));
    return p;
  }).then(function (val) {
    assert.strictEqual(val.protocolVersion, 3);
  });
});

test('黏包/分片 + KeepAlive 控制帧跳过：两帧粘连一次投递仍分别解析', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  const p1 = client.call('a', 'one');
  const p2 = client.call('a', 'two');
  const keepAlive = new Uint8Array(13);
  keepAlive[0] = 9; // KeepAlive
  const reply1 = rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 1, 'r1');
  const reply2 = rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 2, 'r2');
  socket.deliver(rpc.concat(rpc.concat(keepAlive, reply1), reply2));
  return Promise.all([p1, p2]).then(function (values) {
    assert.deepStrictEqual(values, ['r1', 'r2']);
  });
});

test('ReadOnlyGate：唯一 RPC 出口拦截直写命令（零字节出线）并放行合法读/命令', function () {
  const socket = fakeSocket();
  const client = clientFactory.createRpcClient(socket);
  return Promise.all([
    client.call('file', 'writeTextFile', [{ path: '/etc/a', content: 'x' }]).then(
      function () { throw new Error('file.writeTextFile 应被拦截'); },
      function (err) { assert.strictEqual(err.code, 'READ_ONLY_BLOCKED'); },
    ),
    client.call('setting', 'saveUserInstructions', [{ content: 'pwn' }]).then(
      function () { throw new Error('setting.saveUserInstructions 应被拦截'); },
      function (err) { assert.strictEqual(err.code, 'READ_ONLY_BLOCKED'); },
    ),
    client.call('git-checkpoint', 'restoreBetweenCheckpoints', [{}]).then(
      function () { throw new Error('git-checkpoint.restoreBetweenCheckpoints 应被拦截'); },
      function (err) { assert.strictEqual(err.code, 'READ_ONLY_BLOCKED'); },
    ),
    client.call('zcode-agent', 'sendConversationCommandV4', [{
      workspacePath: '/ws',
      envelope: { type: 'applyFileRewind', payload: {} },
    }]).then(
      function () { throw new Error('applyFileRewind 应被拦截'); },
      function (err) { assert.strictEqual(err.code, 'READ_ONLY_BLOCKED'); },
    ),
  ]).then(function () {
    assert.strictEqual(socket.sent.length, 0, '被拦截命令绝不出线');
    // mcp-sync.listWorkspaceMcpServerStatuses 必须放行
    const pAllowed = client.call('mcp-sync', 'listWorkspaceMcpServerStatuses', [{ workspacePath: '/ws' }]);
    assert.strictEqual(socket.sent.length, 1);
    socket.deliver(rpc.buildResponseFrame(rpc.RESPONSE_PROMISE_SUCCESS, 1, []));
    return pAllowed;
  });
});

(function run(i) {
  if (i >= cases.length) {
    console.log(passed + ' 项通过');
    if (failed > 0) {
      console.error(failed + ' 项失败');
      process.exitCode = 1;
    }
    return;
  }
  const pair = cases[i];
  Promise.resolve()
    .then(pair[1])
    .then(function () {
      passed += 1;
      console.log('  ok', pair[0]);
    })
    .catch(function (err) {
      failed += 1;
      console.error('  FAIL', pair[0], err.message);
    })
    .then(function () { run(i + 1); });
})(0);
