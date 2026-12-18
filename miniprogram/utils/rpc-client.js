// RPC 客户端（通道层）—— web `packages/rpc/src/channelClient.ts` +
// `channels.shared.ts` 的 JS 移植，对齐 ZCode v4.2.0 真实线缆协议。
//
// 线缆事实（ZCode/packages/rpc/src/channels.shared.ts:18-32）：
//   RequestType : 100=Promise, 101=PromiseCancel, 102=EventListen, 103=EventDispose
//   ResponseType: 200=Initialize, 201=PromiseSuccess, 202=PromiseError,
//                 203=PromiseErrorObj, 204=EventFire（按请求 id 分发）, 205=EventError
//
// 双传输模式：
//   - LAN（rawPayload=false，默认）：13B SocketProtocol 帧头（type=1 Regular；非 Regular
//     如 KeepAlive/Ack 自动跳过），支持分片/黏包缓冲重组；
//   - Relay V2（rawPayload=true）：直接收发 `serialize(header) + serialize(body)` 纯载荷
//     （无 13B 帧头，由 RelayFrameAssembler 完成分片重组）。
//
// 边界纪律（AGENTS.md §5-5）：所有 call() 经唯一出口强制过 ReadOnlyGate.inspect，
// 直写/越权命令在发包前直接 reject（零字节出线）。

const rpc = require('./rpc-serialization.js');
const readOnlyGate = require('./readonly-gate.js');

const ERROR_PASSTHROUGH_KEYS = [
  'code', 'kind', 'status', 'retryAfterMs', 'data',
  'detail', 'details', 'taskId', 'traceId', 'retryable', 'profileId',
];

function buildPromiseError(body) {
  const data = body && typeof body === 'object' ? body : null;
  const message = data && typeof data.message === 'string' && data.message
    ? data.message
    : (typeof body === 'string' && body ? body : 'RPC 调用失败');
  const err = new Error(message);
  if (data) {
    if (typeof data.name === 'string' && data.name) err.name = data.name;
    if (Array.isArray(data.stack)) err.stack = data.stack.join('\n');
    ERROR_PASSTHROUGH_KEYS.forEach(function (k) {
      if (data[k] !== undefined) err[k] = data[k];
    });
  }
  return err;
}

function createRpcClient(transport, options) {
  const opts = options || {};
  const timeoutMs = opts.timeoutMs || 30000;
  const rawPayload = opts.rawPayload === true;
  const requireInitialize = opts.requireInitialize === true;
  const enforceReadOnlyGate = opts.enforceReadOnlyGate !== false;

  let nextId = 1;
  let buffer = new Uint8Array(0);
  const pending = new Map(); // id → { resolve, reject, timer }
  const eventHandlers = new Map(); // id → { handler, onError, channel, event }
  const initWaiters = []; // { resolve, reject, timer }
  const deferredSends = []; // waiting for Initialize([200]) when requireInitialize=true
  let initialized = !requireInitialize;
  let closed = false;

  function emitWire(header, body) {
    const payload = rpc.buildRpcPayload(header, body);
    const bytes = rawPayload ? payload : rpc.writeFrame(payload);
    transport.send(bytes);
  }

  function flushDeferredSends() {
    while (deferredSends.length > 0 && !closed) {
      const fn = deferredSends.shift();
      try { fn(); } catch (err) { console.error('[朱批] deferred rpc send failed', err); }
    }
  }

  function resolveInitWaiters() {
    while (initWaiters.length > 0) {
      const w = initWaiters.shift();
      if (w.timer) clearTimeout(w.timer);
      w.resolve();
    }
  }

  function rejectInitWaiters(error) {
    while (initWaiters.length > 0) {
      const w = initWaiters.shift();
      if (w.timer) clearTimeout(w.timer);
      w.reject(error);
    }
  }

  transport.onMessage(function (data) {
    const incoming = data instanceof Uint8Array ? data : new Uint8Array(data);
    if (rawPayload) {
      handlePayload(incoming);
      return;
    }
    buffer = concat(buffer, incoming);
    // WS 帧可能分片/黏包：循环按 13 字节头解析
    for (;;) {
      if (buffer.length < rpc.FRAME_HEADER_SIZE) return;
      const frameType = buffer[0];
      const view = new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
      const length = view.getUint32(9);
      if (buffer.length < rpc.FRAME_HEADER_SIZE + length) return;
      const payload = buffer.subarray(rpc.FRAME_HEADER_SIZE, rpc.FRAME_HEADER_SIZE + length);
      buffer = buffer.subarray(rpc.FRAME_HEADER_SIZE + length);
      // 仅 Regular(1) 承载 RPC 载荷；KeepAlive(9)/Ack(3) 等控制帧静默跳过
      if (frameType === 1) {
        handlePayload(payload);
      }
    }
  });

  transport.onClose(function () {
    if (closed) return;
    closed = true;
    const error = new Error('连接已关闭');
    error.name = 'ConnectionClosed';
    pending.forEach(function (entry) {
      clearTimeout(entry.timer);
      entry.reject(error);
    });
    pending.clear();
    eventHandlers.clear();
    deferredSends.length = 0;
    rejectInitWaiters(error);
  });

  function handlePayload(payloadBytes) {
    let parsed;
    try {
      parsed = rpc.parseFramePayload(payloadBytes);
    } catch (err) {
      return;
    }
    if (!parsed || !Array.isArray(parsed.header) || parsed.header.length < 1) return;
    const type = parsed.header[0];
    const id = parsed.header[1];

    switch (type) {
      case rpc.RESPONSE_INITIALIZE: {
        initialized = true;
        resolveInitWaiters();
        flushDeferredSends();
        return;
      }
      case rpc.RESPONSE_PROMISE_SUCCESS: {
        const entry = pending.get(id);
        if (!entry) return; // 迟到响应：静默丢弃
        pending.delete(id);
        clearTimeout(entry.timer);
        entry.resolve(parsed.body);
        return;
      }
      case rpc.RESPONSE_PROMISE_ERROR: {
        const entry = pending.get(id);
        if (!entry) return;
        pending.delete(id);
        clearTimeout(entry.timer);
        entry.reject(buildPromiseError(parsed.body));
        return;
      }
      case rpc.RESPONSE_PROMISE_ERROR_OBJ: {
        const entry = pending.get(id);
        if (!entry) return;
        pending.delete(id);
        clearTimeout(entry.timer);
        const err = buildPromiseError(parsed.body);
        err.data = parsed.body;
        entry.reject(err);
        return;
      }
      case rpc.RESPONSE_EVENT_FIRE: {
        // channels.shared.ts:58 / channelClient.ts:173-175：EventFire([204, id]) 按请求 id 分发
        const sub = eventHandlers.get(id);
        if (!sub) return;
        try {
          sub.handler(parsed.body);
        } catch (err) {
          console.error('[朱批] event handler failed', err);
        }
        return;
      }
      case rpc.RESPONSE_EVENT_ERROR: {
        // channels.shared.ts:60-63 / channelClient.ts:176-185：终结该订阅并通知错误
        const sub = eventHandlers.get(id);
        if (!sub) return;
        eventHandlers.delete(id);
        const err = buildPromiseError(parsed.body);
        if (typeof sub.onError === 'function') {
          try { sub.onError(err); } catch (e) { console.error('[朱批] event onError failed', e); }
        }
        return;
      }
      default:
        // 反向请求（100..103）或未知类型忽略，绝不误匹配
        return;
    }
  }

  return {
    /** 一次 promise RPC；args = 位置参数数组。强制经 ReadOnlyGate 出口校验。 */
    call: function (channel, command, args, timeoutOverride) {
      if (closed) return Promise.reject(new Error('连接已关闭'));
      if (enforceReadOnlyGate) {
        const verdict = readOnlyGate.inspect(channel, command, args);
        if (verdict.isBlocked) {
          const blockedErr = new Error('移动端只读边界拦截：' + verdict.reason);
          blockedErr.name = 'ReadOnlyBlocked';
          blockedErr.code = 'READ_ONLY_BLOCKED';
          return Promise.reject(blockedErr);
        }
      }
      const id = nextId;
      nextId += 1;
      const body = args === undefined ? [] : args;
      return new Promise(function (resolve, reject) {
        const timer = setTimeout(function () {
          pending.delete(id);
          try {
            if (!closed && initialized) emitWire([rpc.REQUEST_PROMISE_CANCEL, id], undefined);
          } catch (e) { /* 取消帧尽力而为 */ }
          reject(new Error('RPC 超时：' + channel + '.' + command));
        }, timeoutOverride || timeoutMs);
        pending.set(id, { resolve: resolve, reject: reject, timer: timer });

        function sendNow() {
          if (closed || !pending.has(id)) return;
          try {
            emitWire([rpc.REQUEST_PROMISE, id, channel, command], body);
          } catch (err) {
            clearTimeout(timer);
            pending.delete(id);
            reject(err);
          }
        }

        if (initialized) {
          sendNow();
        } else {
          deferredSends.push(sendNow);
        }
      });
    },

    /** 订阅事件（按唯一 id 分发 EventFire[204] / EventError[205]）；退订发 EventDispose[103]。 */
    listen: function (channel, event, arg, handler, onError) {
      const id = nextId;
      nextId += 1;
      const body = arg === undefined ? [] : arg;
      eventHandlers.set(id, { handler: handler, onError: onError, channel: channel, event: event });

      function sendListen() {
        if (closed || !eventHandlers.has(id)) return;
        try {
          emitWire([rpc.EVENT_LISTEN, id, channel, event], body);
        } catch (err) {
          console.error('[朱批] eventListen send failed', err);
        }
      }

      if (initialized) {
        sendListen();
      } else {
        deferredSends.push(sendListen);
      }

      return function unsubscribe() {
        if (!eventHandlers.has(id)) return;
        eventHandlers.delete(id);
        if (!closed && initialized) {
          try {
            emitWire([rpc.EVENT_DISPOSE, id], undefined);
          } catch (err) {
            /* 退订尽力而为 */
          }
        }
      };
    },

    /** 等待服务端 [200] Initialize 帧（requireInitialize=true 场景，如 Relay 桥）。 */
    waitForInitialize: function (waitTimeoutMs) {
      if (initialized) return Promise.resolve();
      if (closed) return Promise.reject(new Error('连接在 Initialize 前已关闭'));
      return new Promise(function (resolve, reject) {
        const ms = waitTimeoutMs || 10000;
        const entry = { resolve: resolve, reject: reject, timer: null };
        entry.timer = setTimeout(function () {
          const idx = initWaiters.indexOf(entry);
          if (idx >= 0) initWaiters.splice(idx, 1);
          reject(new Error('等待 RPC Initialize([200]) 超时'));
        }, ms);
        initWaiters.push(entry);
      });
    },

    isInitialized: function () { return initialized; },

    /** 是否已关闭（重连判定用）。 */
    isClosed: function () { return closed; },

    close: function () {
      if (transport && typeof transport.close === 'function') {
        transport.close();
      }
    },
  };
}

function concat(a, b) {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

module.exports = { createRpcClient: createRpcClient };
