// 中继 V2 对拍（node miniprogram/tests/relay-v2.test.js）——对齐 ZCode v4.2.0 真实 Relay V2 线缆协议：
// S1 信任域名白名单 / auth_init / pair_status==="matched" + waiting 心跳 /
// bootstrap-request / workspace-list-request / workspace-bridge-open /
// rpc-frame 分片重组（P5 reset 归零 / P6 未齐不回 ACK / CRC32 校验）/ [200] Initialize / v4 握手。
const assert = require('assert');
const relay = require('../utils/relay-v2.js');
const rpc = require('../utils/rpc-serialization.js');

let passed = 0;
let failed = 0;
const cases = [];

function test(name, fn) { cases.push([name, fn]); }

/** 真实 ZCode v4.2.0 Relay V2 替身服务端（JSON 文本帧 + rpc-frame + 200..205 响应）。 */
function makeRelayV2Stub(opts) {
  const options = opts || {};
  const sockets = [];
  const receivedAcks = [];
  let bridgeId = '';
  let serverMsgSeq = 1;
  let serverPhysSeq = 1;
  const serverAssembler = relay.createFrameAssembler();

  function sendData(socket, payload) {
    socket.deliver(JSON.stringify({ type: 'data', payload: payload, server_ts: Math.floor(Date.now() / 1000) }));
  }

  function sendRpcOverRelay(socket, rawPayloadBytes) {
    const identity = { bridgeSessionId: bridgeId, bridgeGeneration: 1, recoveryId: 'rec-01' };
    const frames = relay.encodeRpcFrames(rawPayloadBytes, identity, serverPhysSeq, serverMsgSeq);
    serverMsgSeq += 1;
    serverPhysSeq += frames.length;
    frames.forEach(function (f) { sendData(socket, f); });
  }

  const socketFactory = function (params) {
    const socket = {
      url: params.url,
      sent: [],
      messageCbs: [],
      closeCbs: [],
      closed: false,
      send: function (payload) {
        socket.sent.push(payload);
        assert.strictEqual(typeof payload, 'string', 'Relay V2 WS 层必须仅发送 JSON 文本帧');
        const msg = JSON.parse(payload);
        if (msg.type === 'auth_init') {
          assert.strictEqual(msg.role, undefined, 'V2 auth_init 不带 role');
          assert.ok(Number.isInteger(msg.client_ts), 'client_ts 为整数秒');
          if (options.waitingOnce) {
            options.waitingOnce = false;
            socket.deliver(JSON.stringify({ type: 'auth_ack', pair_status: 'waiting' }));
          } else {
            socket.deliver(JSON.stringify({ type: 'auth_ack', pair_status: 'matched' }));
          }
          return;
        }
        if (msg.type === 'pair_status_query') {
          assert.strictEqual(msg.device_sid, undefined, 'pair_status_query 不带 device_sid');
          assert.ok(Number.isInteger(msg.client_ts));
          socket.deliver(JSON.stringify({ type: 'pair_status_response', pair_status: 'matched' }));
          return;
        }
        if (msg.type === 'data' && msg.payload) {
          const p = msg.payload;
          if (p.zcode_type === 'bootstrap-request') {
            sendData(socket, {
              zcode_type: 'bootstrap-response',
              requestId: p.requestId,
              result: {
                desktopAppVersion: '4.2.0',
                initialViewState: { activeWorkspaceKey: 'ws-key-1', activeTaskId: 'task-1' },
                tasks: [{ sessionId: 'relay-1', workspacePath: '/Users/dev/zcode' }],
              },
            });
          } else if (p.zcode_type === 'workspace-list-request') {
            sendData(socket, {
              zcode_type: 'workspace-list-response',
              requestId: p.requestId,
              result: {
                activeWorkspaceKey: 'ws-key-1',
                activeTaskId: 'task-1',
                workspaces: [{
                  workspaceKey: 'ws-key-1',
                  path: '/Users/dev/zcode',
                  workspaceIdentity: 'ws-ident-1',
                  name: 'zcode',
                  kind: 'local',
                }],
              },
            });
          } else if (p.zcode_type === 'workspace-bridge-open') {
            bridgeId = p.bridgeSessionId;
            sendData(socket, {
              zcode_type: 'workspace-bridge-ready',
              requestId: p.requestId,
              bridge: {
                bridgeSessionId: bridgeId,
                bridgeGeneration: p.bridgeGeneration || 1,
                recoveryId: 'rec-01',
                workspaceKey: p.workspaceKey,
                workspacePath: '/Users/dev/zcode',
                workspaceIdentity: 'ws-ident-1',
                kind: 'local',
              },
            });
            // 桥就绪后立即推 [200] Initialize（无 13B 头，走 rpc-frame）
            sendRpcOverRelay(socket, rpc.buildResponsePayload(rpc.RESPONSE_INITIALIZE));
          } else if (p.zcode_type === 'rpc-frame-ack') {
            receivedAcks.push(p.ackMessageSeq);
          } else if (p.zcode_type === 'rpc-frame') {
            const frag = relay.decodeRpcFrame(p);
            const acc = serverAssembler.accept(frag);
            if (acc.kind === 'completed') {
              sendData(socket, relay.makeRpcFrameAck(
                { bridgeSessionId: bridgeId, bridgeGeneration: 1, recoveryId: 'rec-01' },
                acc.messageSeq,
              ));
              const parsed = rpc.parseFramePayload(acc.data);
              if (parsed && parsed.header[0] === rpc.REQUEST_PROMISE) {
                const reqId = parsed.header[1];
                const command = parsed.header[3];
                if (command === 'helloConversationV4') {
                  sendRpcOverRelay(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, {
                    protocolVersion: 3,
                    connectionId: 'conn-r1',
                    clientMode: 'web-remote-replayable',
                    capabilities: { workflowRunDeltas: true, pluginDiscovery: true },
                    auth: { userId: 'u-relay' },
                  }));
                } else if (command === 'initializeConversationV4') {
                  options.clientHello = parsed.body[0];
                  sendRpcOverRelay(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, { ok: true }));
                } else if (command === 'listTaskList') {
                  sendRpcOverRelay(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, {
                    items: [{ sessionId: 'relay-1', title: '中继会话' }],
                  }));
                } else {
                  sendRpcOverRelay(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, { ok: true }));
                }
              }
            }
          }
        }
      },
      onMessage: function (cb) { socket.messageCbs.push(cb); },
      onClose: function (cb) { socket.closeCbs.push(cb); },
      close: function () { socket.closed = true; },
      deliver: function (payload) { socket.messageCbs.forEach(function (cb) { cb(payload); }); },
    };
    sockets.push(socket);
    return socket;
  };
  return { socketFactory: socketFactory, sockets: sockets, receivedAcks: receivedAcks };
}

test('S1：parseRelayLink 仅放行官方信任域名，恶意域名绝不发 JWT', function () {
  assert.ok(relay.isTrustedRelayHost('zcode.z.ai'));
  assert.ok(relay.isTrustedRelayHost('relay.zcode.z.ai'));
  assert.ok(relay.isTrustedRelayHost('zcode.bigmodel.cn'));
  assert.strictEqual(relay.isTrustedRelayHost('evil.example.com'), false);
  assert.strictEqual(relay.isTrustedRelayHost('zcode.z.ai.evil.com'), false);
  assert.strictEqual(relay.parseRelayLink('https://evil.example.com/remote/v4?sid=t_1'), null);

  let tokenCalled = false;
  return relay.connectRelayV2({
    relayLink: {
      wssUrl: 'wss://evil.example.com/api/v1/remote/ws2',
      httpOrigin: 'https://evil.example.com',
      host: 'evil.example.com',
      deviceSid: 't_1',
    },
    jwt: 'secret-jwt',
    httpPost: function () { tokenCalled = true; return Promise.resolve({ status: 200, body: {} }); },
    socketFactory: function () { throw new Error('不应建连'); },
  }).then(
    function () { throw new Error('应拒绝非白名单域名'); },
    function (err) {
      assert.strictEqual(tokenCalled, false, '非信任域名绝不能发出 Bearer JWT');
      assert.ok(/不受信任/.test(err.message));
    },
  );
});

test('parseRelayLink：V2 链接全字段解析，V1 hash / token= / 非 https 均拒', function () {
  const link = relay.parseRelayLink(
    'https://zcode.z.ai/remote/v4?sid=t_ABC123&mid=m_456&name=MacBook%20Pro&app_version=4.2.0',
  );
  assert.ok(link);
  assert.strictEqual(link.deviceSid, 't_ABC123');
  assert.strictEqual(link.deviceMid, 'm_456');
  assert.strictEqual(link.machineName, 'MacBook Pro');
  assert.strictEqual(link.desktopAppVersion, '4.2.0');
  assert.strictEqual(link.protocolVersion, 2);
  assert.strictEqual(link.wssUrl, 'wss://zcode.z.ai/api/v1/remote/ws2');
  assert.strictEqual(relay.parseRelayLink('https://zcode.z.ai/remote/v4?sid=t_A&hash=abc123'), null);
  assert.strictEqual(relay.parseRelayLink('https://zcode.z.ai/remote/v4?sid=t_A&token=leak'), null);
  assert.strictEqual(relay.parseRelayLink('http://zcode.z.ai/remote/v4?sid=a'), null);
});

test('RelayFrameAssembler：P5 reset 归零 highestCompletedMessageSeq + P6 分片未齐绝不回 ACK + CRC 失败不回 ACK', function () {
  const identity = { bridgeSessionId: 'b1', bridgeGeneration: 1, recoveryId: 'r1' };
  const payload = rpc.utf8Encode('hello-world-multi-fragment');
  const fullCrc = rpc.crc32Hex(payload);
  const f0 = {
    bridgeSessionId: 'b1', messageSeq: 1, fragmentIndex: 0, fragmentCount: 2,
    messageBytes: payload.length, crcValue: fullCrc, data: payload.subarray(0, 10),
  };
  const f1 = {
    bridgeSessionId: 'b1', messageSeq: 1, fragmentIndex: 1, fragmentCount: 2,
    messageBytes: payload.length, crcValue: fullCrc, data: payload.subarray(10),
  };
  const assembler = relay.createFrameAssembler();
  const r0 = assembler.accept(f0);
  assert.strictEqual(r0.kind, 'incomplete');
  assert.strictEqual(r0.ackMessageSeq, null, 'P6：分片未齐绝不回 ACK');
  const r1 = assembler.accept(f1);
  assert.strictEqual(r1.kind, 'completed');
  assert.strictEqual(r1.messageSeq, 1);
  assert.strictEqual(rpc.utf8Decode(r1.data), 'hello-world-multi-fragment');
  // 重复帧 → duplicate 回 ACK
  assert.strictEqual(assembler.accept(f0).kind, 'duplicate');
  // P5：reset 后 messageSeq=1 不再被当成历史重复帧吞掉
  assembler.reset();
  assert.strictEqual(assembler.getHighestCompletedMessageSeq(), 0);
  assert.strictEqual(assembler.accept(f0).kind, 'incomplete');
  assert.strictEqual(assembler.accept(f1).kind, 'completed');

  // 坏 CRC → fault，绝不回 ACK
  const bad = {
    bridgeSessionId: 'b1', messageSeq: 2, fragmentIndex: 0, fragmentCount: 1,
    messageBytes: payload.length, crcValue: '00000000', data: payload,
  };
  const rBad = assembler.accept(bad);
  assert.strictEqual(rBad.kind, 'fault');
  assert.strictEqual(rBad.reason, 'crc-mismatch');
  assert.strictEqual(rBad.ackMessageSeq, undefined);
  void identity;
});

test('端到端 Relay V2：waiting → pair_status_query 心跳 → matched → bootstrap → bridge-open → [200] → v4 握手 → rpc-frame', function () {
  const stubOpts = { waitingOnce: true };
  const stub = makeRelayV2Stub(stubOpts);
  const httpPost = function (url, jwt, bodyObj) {
    assert.strictEqual(url, 'https://zcode.z.ai/api/v1/remote/token');
    assert.strictEqual(jwt, 'jwt-test');
    assert.deepStrictEqual(bodyObj, { role: 'terminal' });
    return Promise.resolve({ status: 200, body: { code: 0, data: { token: 'one-time' } } });
  };
  const link = relay.parseRelayLink('https://zcode.z.ai/remote/v4?sid=t_ABC&mid=m_456');
  return relay.connectRelayV2({
    relayLink: link,
    jwt: 'jwt-test',
    platform: 'miniprogram',
    heartbeatIntervalMs: 20,
    waitingTimeoutMs: 2000,
    socketFactory: stub.socketFactory,
    httpPost: httpPost,
  }).then(function (result) {
    assert.ok(/^zcode-mobile-[a-z0-9]{8}$/.test(result.clientId), '必须分配真实 clientId（非空串）');
    assert.strictEqual(result.workspace.path, '/Users/dev/zcode', '必须从 bridge-ready 取真实工作区路径');
    assert.strictEqual(result.workspace.workspaceIdentity, 'ws-ident-1');
    assert.deepStrictEqual(
      stubOpts.clientHello.capabilities,
      { workflowRunDeltas: true, pluginDiscoveryUi: true },
      'P3：v4 握手回显 pluginDiscoveryUi',
    );
    return result.client.call('zcode-task', 'listTaskList', [{ scope: 'all' }]).then(function (val) {
      assert.strictEqual(val.items[0].sessionId, 'relay-1');
      assert.ok(stub.receivedAcks.length >= 3, '每条下行 rpc-frame 完整重组后回 ACK');
      result.close();
    });
  });
});

(function run(i) {
  if (i >= cases.length) {
    console.log(passed + ' 项通过');
    if (failed > 0) { console.error(failed + ' 项失败'); process.exitCode = 1; }
    return;
  }
  const pair = cases[i];
  Promise.resolve()
    .then(pair[1])
    .then(function () { passed += 1; console.log('  ok', pair[0]); })
    .catch(function (err) { failed += 1; console.error('  FAIL', pair[0], err.message); })
    .then(function () { run(i + 1); });
})(0);
