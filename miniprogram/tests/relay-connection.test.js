// 中继 V2 全链对拍（node miniprogram/tests/relay-connection.test.js）——
// connectRelayDesktop：token → ws2 → auth_init → matched → bootstrap → bridge-open →
// rpc-frame + [200] Initialize + v4 握手 → sessions 点亮 + 设备目录含 onlineConnections。
const assert = require('assert');
const rpc = require('../utils/rpc-serialization.js');
const relay = require('../utils/relay-v2.js');

let passed = 0;
let failed = 0;
const cases = [];

function test(name, fn) { cases.push([name, fn]); }

function makeRelayDesktopFactory() {
  const sockets = [];
  let bridgeId = '';
  let serverMsgSeq = 1;
  let serverPhysSeq = 1;
  const assembler = relay.createFrameAssembler();

  function sendData(socket, payload) {
    socket.deliver(JSON.stringify({ type: 'data', payload: payload, server_ts: Math.floor(Date.now() / 1000) }));
  }
  function sendRpc(socket, rawPayload) {
    const id = { bridgeSessionId: bridgeId, bridgeGeneration: 1, recoveryId: 'rec-c1' };
    const frames = relay.encodeRpcFrames(rawPayload, id, serverPhysSeq, serverMsgSeq);
    serverMsgSeq += 1;
    serverPhysSeq += frames.length;
    frames.forEach(function (f) { sendData(socket, f); });
  }

  const factory = function (params) {
    const socket = {
      url: params.url, sent: [], messageCbs: [], closeCbs: [],
      send: function (payload) {
        socket.sent.push(payload);
        const msg = JSON.parse(payload);
        if (msg.type === 'auth_init') {
          socket.deliver(JSON.stringify({ type: 'auth_ack', pair_status: 'matched' }));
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
                initialViewState: { activeWorkspaceKey: 'ws-main' },
                tasks: [],
              },
            });
          } else if (p.zcode_type === 'workspace-list-request') {
            sendData(socket, {
              zcode_type: 'workspace-list-response',
              requestId: p.requestId,
              result: {
                activeWorkspaceKey: 'ws-main',
                workspaces: [{ workspaceKey: 'ws-main', path: '/Users/dev/project', workspaceIdentity: 'ws-id-main' }],
              },
            });
          } else if (p.zcode_type === 'workspace-bridge-open') {
            bridgeId = p.bridgeSessionId;
            sendData(socket, {
              zcode_type: 'workspace-bridge-ready',
              requestId: p.requestId,
              bridge: {
                bridgeSessionId: bridgeId,
                bridgeGeneration: 1,
                recoveryId: 'rec-c1',
                workspaceKey: 'ws-main',
                workspacePath: '/Users/dev/project',
                workspaceIdentity: 'ws-id-main',
              },
            });
            sendRpc(socket, rpc.buildResponsePayload(rpc.RESPONSE_INITIALIZE));
          } else if (p.zcode_type === 'rpc-frame') {
            const frag = relay.decodeRpcFrame(p);
            const acc = assembler.accept(frag);
            if (acc.kind === 'completed') {
              sendData(socket, relay.makeRpcFrameAck(
                { bridgeSessionId: bridgeId, bridgeGeneration: 1, recoveryId: 'rec-c1' },
                acc.messageSeq,
              ));
              const parsed = rpc.parseFramePayload(acc.data);
              if (parsed && parsed.header[0] === rpc.REQUEST_PROMISE) {
                const reqId = parsed.header[1];
                const command = parsed.header[3];
                if (command === 'helloConversationV4') {
                  sendRpc(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, {
                    protocolVersion: 3, connectionId: 'c-1', clientMode: 'web-remote-replayable',
                    capabilities: { workflowRunDeltas: true }, auth: { userId: 'u-1' },
                  }));
                } else if (command === 'initializeConversationV4') {
                  sendRpc(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, { ok: true }));
                } else if (command === 'listTaskList') {
                  sendRpc(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, {
                    items: [{ sessionId: 'relay-s1', title: '中继会话', updatedAt: 5 }],
                  }));
                } else {
                  sendRpc(socket, rpc.buildResponsePayload(rpc.RESPONSE_PROMISE_SUCCESS, reqId, { ok: true }));
                }
              }
            }
          }
        }
      },
      onMessage: function (cb) { socket.messageCbs.push(cb); },
      onClose: function (cb) { socket.closeCbs.push(cb); },
      close: function () {},
      deliver: function (payload) { socket.messageCbs.forEach(function (cb) { cb(payload); }); },
    };
    sockets.push(socket);
    return socket;
  };
  factory.sockets = sockets;
  return factory;
}

function fakeHttpPost() {
  const calls = [];
  const fn = function (url, jwt, bodyObj) {
    calls.push({ url: url, jwt: jwt, bodyObj: bodyObj });
    if (url.indexOf('/api/v1/remote/token') >= 0) {
      return Promise.resolve({ status: 200, body: { code: 0, data: { token: 'one-time' } } });
    }
    return Promise.resolve({ status: 404, body: {} });
  };
  fn.calls = calls;
  return fn;
}

function fakeHttpGetJson() {
  return function (url) {
    if (url.indexOf('/api/v1/remote/device') >= 0) {
      return Promise.resolve({
        status: 200,
        body: {
          code: 0,
          data: [
            {
              device_sid: 't_relay_1',
              device_mid: 'm_relay',
              online: true,
              meta: { name: 'MacBook Pro', platform: 'darwin', version: '4.2.0' },
            },
          ],
        },
      });
    }
    return Promise.resolve({ status: 404, body: {} });
  };
}

const connection_module = require('../utils/connection.js');

test('connectRelayDesktop：完整 Relay V2 建连 → sessions 点亮 + 设备目录含 onlineConnections', function () {
  const factory = makeRelayDesktopFactory();
  const httpPost = fakeHttpPost();
  const httpGetJson = fakeHttpGetJson();
  return connection_module.connectRelayDesktop({
    relayLink: 'https://zcode.z.ai/remote/v4?sid=t_ABC&mid=m_456',
    jwt: 'jwt-relay',
    persist: false,
    heartbeatIntervalMs: 0,
    socketFactory: factory,
    httpPost: httpPost,
    httpGetJson: httpGetJson,
  }).then(function (active) {
    assert.strictEqual(httpPost.calls.length, 1);
    assert.strictEqual(httpPost.calls[0].jwt, 'jwt-relay');
    assert.ok(/^zcode-mobile-[a-z0-9]{8}$/.test(active.clientId), '真实 clientId');
    assert.strictEqual(active.workspace.path, '/Users/dev/project', '真实 workspace.path（不再是 deviceMid）');
    assert.strictEqual(active.workspace.workspaceIdentity, 'ws-id-main');
    const store = require('../utils/store.js');
    const devicesStore = require('../utils/devices-store.js');
    return new Promise(function (resolve) {
      const deadline = Date.now() + 2000;
      (function poll() {
        const s = store.getState();
        if (s.status === 'connected' || Date.now() >= deadline) { resolve(s); return; }
        setTimeout(poll, 30);
      })();
    }).then(function (s) {
      assert.strictEqual(s.status, 'connected');
      assert.strictEqual(s.rows.length, 1);
      assert.strictEqual(s.rows[0].id, 'relay-s1');
      // 设备目录必须带 onlineConnections 供 device-model 与 devices.js 显示在线并可点
      return new Promise(function (resolve) {
        const unsub = devicesStore.subscribe(function (ds) {
          if (ds.status === 'connected') { unsub(); resolve(ds); }
        });
        devicesStore.refresh();
      });
    }).then(function (ds) {
      assert.strictEqual(ds.devices.length, 1);
      assert.strictEqual(ds.devices[0].online, true);
      assert.strictEqual(ds.devices[0].onlineConnections.length, 1);
      assert.strictEqual(ds.devices[0].onlineConnections[0].device_sid, 't_relay_1');
      connection_module.disconnect();
    });
  });
});

test('connectRelayDesktop：JWT 缺失如实拒', function () {
  return connection_module.connectRelayDesktop({
    relayLink: 'https://zcode.z.ai/remote/v4?sid=t_A',
    persist: false,
    socketFactory: makeRelayDesktopFactory(),
    httpPost: fakeHttpPost(),
  }).then(
    function () { throw new Error('应拒'); },
    function (err) { assert.ok(/JWT/.test(err.message), err.message); },
  );
});

test('connectRelayDesktop：token 401 → 重新登录文案', function () {
  return connection_module.connectRelayDesktop({
    relayLink: 'https://zcode.z.ai/remote/v4?sid=t_A',
    jwt: 'expired',
    persist: false,
    socketFactory: makeRelayDesktopFactory(),
    httpPost: function () { return Promise.resolve({ status: 401, body: {} }); },
  }).then(
    function () { throw new Error('应拒'); },
    function (err) { assert.ok(/重新登录/.test(err.message), err.message); },
  );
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
