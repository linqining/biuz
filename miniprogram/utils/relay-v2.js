// 中继 V2 传输与桥层（真机数据路径）—— 对齐 ZCode v4.2.0 + iOS/Android
// RelayFrameCodec / RelayTransport / RelayChannelClient 全协议栈。
//
// 协议事实：
// 1. 安全边界（S1）：仅允许受信任中继域名（zcode.z.ai / bigmodel.cn / chatglm.cn 及其子域），
//    非白名单域名在发出 `Bearer <jwt>` 至 `/api/v1/remote/token` 前直接拒收；
// 2. 令牌与建连：`POST {origin}/api/v1/remote/token {role:"terminal"}` → 一次性 token →
//    `wss://{host}/api/v1/remote/ws2?token=<one-time>&mid=<mid>`；
// 3. 鉴权与配对：发文本 JSON `auth_init`（无 role，client_ts 为整数秒）→
//    收 `auth_ack` / `pair_status_response`，**仅 `pair_status === "matched"`** 才进入 paired；
//    `waiting` 态周期发 `pair_status_query`（client_ts 秒、**不带 device_sid**）并启动 5s 心跳；
// 4. 应用层握手（JSON `data` 文本帧）：
//    `bootstrap-request` → `bootstrap-response` →
//    `workspace-list-request` → `workspace-list-response` →
//    `workspace-bridge-open` → `workspace-bridge-ready`；
// 5. 桥内可靠分片层（`rpc-frame` / `rpc-frame-ack`）：
//    载荷为纯 RPCSerialization 字节（无 13B 头），支持 ≤64 片分片、CRC32 校验；
//    P5：`reset()` 同步归零 `highestCompletedMessageSeq = 0`；
//    P6：分片未齐（incomplete）或校验失败（fault）**绝不提前回 ACK**；
// 6. 桥内 RPC 通道等待桌面下行 `[200] Initialize`，再完成 v4 `helloConversationV4` +
//    `initializeConversationV4`（含 `pluginDiscoveryUi: true` 回显）后对外就绪。

const rpc = require('./rpc-serialization.js');
const rpcClientFactory = require('./rpc-client.js');
const rpcConnection = require('./rpc-connection.js');

const MAX_PHYSICAL_FRAME_BYTES = 1048576; // 1 MiB（core.ts maxFrameBytes）
const MAX_MESSAGE_BYTES = 16 * 1024 * 1024; // 16 MiB
const MAX_FRAGMENTS = 64;
const ASSEMBLY_TIMEOUT_MS = 30000;
const HEARTBEAT_INTERVAL_MS = 5000;
const WAITING_TIMEOUT_MS = 30000;

const TRUSTED_RELAY_DOMAINS = [
  'zcode.z.ai',
  'zcode-relay.z.ai',
  'zcode.bigmodel.cn',
  'zcode.chatglm.cn',
  'bigmodel.cn',
  'chatglm.cn',
];

/** S1：校验中继 host 是否在官方信任白名单内（防恶意链接套取 Bearer JWT）。 */
function isTrustedRelayHost(host) {
  if (!host || typeof host !== 'string') return false;
  const cleanHost = host.trim().toLowerCase().split(':')[0];
  if (!cleanHost) return false;
  for (let i = 0; i < TRUSTED_RELAY_DOMAINS.length; i++) {
    const domain = TRUSTED_RELAY_DOMAINS[i];
    if (cleanHost === domain || cleanHost.endsWith('.' + domain)) {
      return true;
    }
  }
  return false;
}

/** 中继链接解析：https + 受信任域名 + path=/remote/ + 无 token=；sid 必带；无 hash = V2。 */
function parseRelayLink(input, options) {
  const trimmed = String(input == null ? '' : input).trim();
  if (!trimmed) return null;
  const pieces = trimmed.split(/\s+/).filter(Boolean);
  for (let i = 0; i < pieces.length; i++) {
    const config = parseRelayLinkToken(pieces[i], options);
    if (config) return config;
  }
  return parseRelayLinkToken(trimmed, options);
}

function parseRelayLinkToken(piece, options) {
  const m = /^https:\/\/([^/?#\s]+)(\/[^?#]*)?(\?[^#\s]*)?$/i.exec(piece);
  if (!m) return null;
  const host = m[1];
  const allowUntrusted = options && options.allowUntrustedHostForTest === true;
  if (!allowUntrusted && !isTrustedRelayHost(host)) return null;
  const path = (m[2] || '').toLowerCase();
  if (path.indexOf('/remote/') !== 0) return null;
  const query = m[3] || '';
  if (query.toLowerCase().indexOf('token=') >= 0) return null;
  const params = {};
  query.replace(/^\?/, '').split('&').forEach(function (pair) {
    if (!pair) return;
    const eq = pair.indexOf('=');
    const k = (eq >= 0 ? pair.slice(0, eq) : pair).toLowerCase();
    const v = eq >= 0 ? pair.slice(eq + 1) : '';
    try {
      params[k] = decodeURIComponent(v);
    } catch (e) {
      params[k] = v;
    }
  });
  const sid = params.sid;
  if (!sid) return null;
  const hash = params.hash;
  if (hash) return null; // 本传输仅走 V2（无 hash）
  const mid = params.mid || null;
  return {
    wssUrl: 'wss://' + host + '/api/v1/remote/ws2',
    httpOrigin: 'https://' + host,
    host: host,
    machineName: params.name || null,
    deviceSid: sid,
    deviceMid: mid,
    desktopAppVersion: params.app_version || null,
    protocolVersion: 2,
  };
}

/** V2 建连 URL：替换 token/mid 查询项后追加本次一次性 token。 */
function buildSocketUrl(baseWssUrl, token, mid) {
  let base = baseWssUrl;
  if (base.indexOf('://') < 0) base = 'wss://' + base;
  const queryIndex = base.indexOf('?');
  const kept = [];
  if (queryIndex >= 0) {
    base.slice(queryIndex + 1).split('&').forEach(function (pair) {
      const key = pair.split('=')[0].toLowerCase();
      if (pair && key !== 'token' && key !== 'mid') kept.push(pair);
    });
  }
  kept.push('token=' + encodeURIComponent(token));
  if (mid) kept.push('mid=' + encodeURIComponent(mid));
  const clean = queryIndex >= 0 ? base.slice(0, queryIndex) : base;
  return clean + '?' + kept.join('&');
}

/** V2 auth_init：无 role，meta 身份，client_ts 为整数秒。 */
function buildAuthInitText(config, clientTsSeconds, platform, appVersion, clientName) {
  return JSON.stringify({
    type: 'auth_init',
    device_sid: config.deviceSid,
    meta: { platform: platform, version: appVersion, name: clientName },
    client_ts: clientTsSeconds,
  });
}

/** V2 pair_status_query 心跳帧：client_ts 为整数秒，不带 device_sid（V2 规范）。 */
function buildPairStatusQueryText(clientTsSeconds) {
  return JSON.stringify({
    type: 'pair_status_query',
    client_ts: clientTsSeconds,
  });
}

/** 令牌回执解析：{code:0, data:{token}}；否则 null。 */
function parseTokenResponse(body) {
  let json;
  try {
    json = typeof body === 'string' ? JSON.parse(body) : body;
  } catch (err) {
    return null;
  }
  if (!json || typeof json !== 'object') return null;
  if (json.code != null && json.code !== 0) return null;
  const token = json.data && typeof json.data === 'object'
    ? String(json.data.token || '').trim() : '';
  return token || null;
}

// ---- rpc-frame 编解码与分片重组器（RelayFrameCodec.kt 逐条同构） ----

function fragmentFrameCount(messageBytes, pieceBytes) {
  if (pieceBytes <= 0) return Infinity;
  return Math.ceil(messageBytes / pieceBytes);
}

function envelopeBytes(perPieceBytes) {
  const base64Len = 4 * Math.ceil(perPieceBytes / 3);
  return base64Len + 220;
}

/** 把一条纯 RPC 载荷编码为严格 schema 的 rpc-frame JSON 对象数组。 */
function encodeRpcFrames(bytes, identity, firstPhysicalSeq, messageSeq) {
  const payload = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  if (!payload.length || payload.length > MAX_MESSAGE_BYTES || firstPhysicalSeq < 1 || messageSeq < 1) {
    return null;
  }
  const messageBytes = payload.length;
  const checksum = { algorithm: 'crc32', value: rpc.crc32Hex(payload) };
  let pieceBytes = messageBytes;
  while (
    fragmentFrameCount(messageBytes, pieceBytes) > MAX_FRAGMENTS ||
    envelopeBytes(pieceBytes) > MAX_PHYSICAL_FRAME_BYTES
  ) {
    pieceBytes = Math.max(1, Math.floor(pieceBytes / 2));
    if (pieceBytes === 1) break;
  }
  const count = fragmentFrameCount(messageBytes, pieceBytes);
  const frames = [];
  let physicalSeq = firstPhysicalSeq;
  let offset = 0;
  for (let index = 0; index < count; index++) {
    const end = Math.min(offset + pieceBytes, messageBytes);
    const chunk = payload.subarray(offset, end);
    offset = end;
    const frame = {
      zcode_type: 'rpc-frame',
      bridgeSessionId: identity.bridgeSessionId,
      seq: physicalSeq,
      messageSeq: messageSeq,
      fragmentIndex: index,
      fragmentCount: count,
      messageBytes: messageBytes,
      checksum: checksum,
      dataBase64: rpc.base64Encode(chunk),
    };
    if (identity.bridgeGeneration != null) frame.bridgeGeneration = identity.bridgeGeneration;
    if (identity.recoveryId) frame.recoveryId = identity.recoveryId;
    frames.push(frame);
    physicalSeq += 1;
  }
  return frames;
}

function decodeRpcFrame(payload) {
  if (!payload || typeof payload !== 'object' || payload.zcode_type !== 'rpc-frame') return null;
  if (typeof payload.bridgeSessionId !== 'string' || !payload.bridgeSessionId) return null;
  const messageSeq = payload.messageSeq;
  const fragmentIndex = payload.fragmentIndex;
  const fragmentCount = payload.fragmentCount;
  const messageBytes = payload.messageBytes;
  if (!Number.isInteger(messageSeq) || messageSeq < 1) return null;
  if (!Number.isInteger(fragmentIndex) || fragmentIndex < 0) return null;
  if (!Number.isInteger(fragmentCount) || fragmentCount < 1 || fragmentIndex >= fragmentCount || fragmentCount > MAX_FRAGMENTS) {
    return null;
  }
  if (!Number.isInteger(messageBytes) || messageBytes < 1 || messageBytes > MAX_MESSAGE_BYTES) {
    return null;
  }
  const crcValue = payload.checksum && typeof payload.checksum === 'object' ? payload.checksum.value : null;
  if (typeof crcValue !== 'string' || !crcValue) return null;
  if (typeof payload.dataBase64 !== 'string') return null;
  const data = rpc.base64Decode(payload.dataBase64);
  return {
    bridgeSessionId: payload.bridgeSessionId,
    bridgeGeneration: Number.isInteger(payload.bridgeGeneration) ? payload.bridgeGeneration : null,
    recoveryId: typeof payload.recoveryId === 'string' ? payload.recoveryId : null,
    messageSeq: messageSeq,
    fragmentIndex: fragmentIndex,
    fragmentCount: fragmentCount,
    messageBytes: messageBytes,
    crcValue: crcValue,
    data: data,
  };
}

function makeRpcFrameAck(identity, ackMessageSeq) {
  const frame = {
    zcode_type: 'rpc-frame-ack',
    bridgeSessionId: identity.bridgeSessionId,
    ackMessageSeq: ackMessageSeq,
  };
  if (identity.bridgeGeneration != null) frame.bridgeGeneration = identity.bridgeGeneration;
  if (identity.recoveryId) frame.recoveryId = identity.recoveryId;
  return frame;
}

/** 下行分片重组器（P5 reset 归零 highestCompletedMessageSeq；P6 分片未齐绝不回 ACK）。 */
function createFrameAssembler() {
  const pending = new Map();
  let highestCompletedMessageSeq = 0;

  return {
    reset: function () {
      pending.clear();
      highestCompletedMessageSeq = 0;
    },
    getHighestCompletedMessageSeq: function () {
      return highestCompletedMessageSeq;
    },
    accept: function (fragment, nowMs) {
      const now = nowMs === undefined ? Date.now() : nowMs;
      if (fragment.messageSeq <= highestCompletedMessageSeq) {
        return { kind: 'duplicate', ackMessageSeq: fragment.messageSeq };
      }
      if (fragment.fragmentIndex >= fragment.fragmentCount) {
        return { kind: 'fault', reason: 'fragment-index-out-of-range' };
      }
      let item = pending.get(fragment.messageSeq);
      if (item && now - item.startedAt > ASSEMBLY_TIMEOUT_MS) {
        pending.delete(fragment.messageSeq);
        item = null;
      }
      if (!item) {
        item = { fragments: new Map(), received: 0, startedAt: now };
        pending.set(fragment.messageSeq, item);
      }
      if (!item.fragments.has(fragment.fragmentIndex)) {
        item.fragments.set(fragment.fragmentIndex, fragment.data);
        item.received += 1;
      }
      if (item.received !== fragment.fragmentCount) {
        // P6：分片未齐绝不提前回 ACK（防 futureAck 炸桥）
        return { kind: 'incomplete', ackMessageSeq: null };
      }
      pending.delete(fragment.messageSeq);
      let totalLen = 0;
      const chunks = [];
      for (let i = 0; i < fragment.fragmentCount; i++) {
        const chunk = item.fragments.get(i);
        if (!chunk) return { kind: 'fault', reason: 'missing-fragment-' + i };
        chunks.push(chunk);
        totalLen += chunk.length;
      }
      if (totalLen !== fragment.messageBytes) {
        return { kind: 'fault', reason: 'message-bytes-mismatch' };
      }
      const logical = new Uint8Array(totalLen);
      let pos = 0;
      for (let i = 0; i < chunks.length; i++) {
        logical.set(chunks[i], pos);
        pos += chunks[i].length;
      }
      const computedCrc = rpc.crc32Hex(logical);
      if (computedCrc !== fragment.crcValue.toLowerCase()) {
        return { kind: 'fault', reason: 'crc-mismatch' };
      }
      highestCompletedMessageSeq = fragment.messageSeq;
      return { kind: 'completed', data: logical, messageSeq: fragment.messageSeq };
    },
  };
}

function makeHexId(len) {
  const hex = '0123456789abcdef';
  let out = '';
  for (let i = 0; i < (len || 32); i++) {
    out += hex[Math.floor(Math.random() * 16)];
  }
  return out;
}

function parseWorkspaceList(rawList) {
  if (!Array.isArray(rawList)) return [];
  return rawList.map(function (item) {
    if (!item || typeof item !== 'object') return null;
    const key = item.workspaceKey || item.workspaceIdentity || item.path;
    if (!key) return null;
    return {
      workspaceKey: String(key),
      path: item.path ? String(item.path) : String(key),
      workspaceIdentity: item.workspaceIdentity ? String(item.workspaceIdentity) : '',
      name: item.name ? String(item.name) : '',
      kind: item.kind ? String(item.kind) : 'local',
      remoteSessionId: item.remoteSessionId ? String(item.remoteSessionId) : '',
    };
  }).filter(function (w) { return !!w; });
}

/**
 * 完整 Relay V2 建连编排：
 *   信任域名校验 → POST /api/v1/remote/token → WS /ws2 → auth_init →
 *   等待 pair_status==="matched"（waiting 态发 pair_status_query 心跳）→
 *   bootstrap-request → workspace-list-request → workspace-bridge-open →
 *   workspace-bridge-ready → 绑定 rpc-frame 通道 → 等 [200] Initialize →
 *   v4 helloConversationV4 + initializeConversationV4（含 pluginDiscoveryUi）。
 */
function connectRelayV2(params) {
  const allowUntrusted = params && params.allowUntrustedHostForTest === true;
  const config = typeof params.relayLink === 'string'
    ? parseRelayLink(params.relayLink, { allowUntrustedHostForTest: allowUntrusted })
    : params.relayLink;
  if (!config) {
    return Promise.reject(new Error('中继链接无效或域名不在官方白名单内（需 https + 官方域名 + /remote/ + sid，V2 无 hash）'));
  }
  const hostToCheck = config.host || String(config.httpOrigin || '').replace(/^https?:\/\//i, '').split('/')[0];
  if (!allowUntrusted && !isTrustedRelayHost(hostToCheck)) {
    return Promise.reject(new Error('不受信任的中继域名，已拒绝发送登录凭据：' + hostToCheck));
  }
  if (!params.jwt) return Promise.reject(new Error('云中继需要登录 Z.ai 账号（缺 JWT）'));

  const httpPost = params.httpPost;
  const socketFactory = params.socketFactory;
  const platform = params.platform || 'miniprogram';
  const appVersion = params.appVersion || '1.0.0';
  const clientName = params.clientName || '朱批';
  const clientId = params.clientId || rpcConnection.makeClientId();
  const heartbeatMs = params.heartbeatIntervalMs != null ? params.heartbeatIntervalMs : HEARTBEAT_INTERVAL_MS;
  const waitingTimeoutMs = params.waitingTimeoutMs != null ? params.waitingTimeoutMs : WAITING_TIMEOUT_MS;
  const appTimeoutMs = params.appTimeoutMs != null ? params.appTimeoutMs : 15000;

  return httpPost(config.httpOrigin + '/api/v1/remote/token', params.jwt, { role: 'terminal' })
    .then(function (response) {
      if (response.status === 401) {
        throw new Error('云中继登录已失效，请重新登录 Z.ai 账号');
      }
      if (response.status < 200 || response.status > 299) {
        throw new Error('中继 token 请求失败（HTTP ' + response.status + '）');
      }
      const token = parseTokenResponse(response.body);
      if (!token) throw new Error('中继 token 回执无效');
      return token;
    })
    .then(function (token) {
      return new Promise(function (resolve, reject) {
        const socket = socketFactory({ url: buildSocketUrl(config.wssUrl, token, config.deviceMid) });
        const rpcMessageCbs = [];
        const pendingRpcPayloads = []; // 缓冲在 rpcClient 挂载前随 bridge-ready 紧跟到达的 [200] Initialize 等帧
        const closeCbs = [];
        const appWaiters = new Map(); // requestId → { resolve, reject, timer }
        let bridgeOpenWaiter = null; // { bridgeSessionId, resolve, reject, timer }
        let heartbeatTimer = null;
        let waitingTimer = null;
        let paired = false;
        let closed = false;
        let pairSettled = false;

        let bridgeIdentity = null;
        let nextPhysicalSeq = 1;
        let nextMessageSeq = 1;
        const assembler = createFrameAssembler();

        function clearTimers() {
          if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
          if (waitingTimer) { clearTimeout(waitingTimer); waitingTimer = null; }
        }

        function sendJson(obj) {
          socket.send(JSON.stringify(obj));
        }

        function startHeartbeat() {
          if (heartbeatTimer || heartbeatMs <= 0 || closed) return;
          heartbeatTimer = setInterval(function () {
            if (closed) { clearTimers(); return; }
            try {
              socket.send(buildPairStatusQueryText(Math.floor(Date.now() / 1000)));
            } catch (e) { /* 下次重连兜底 */ }
          }, heartbeatMs);
        }

        function failAllWaiters(err) {
          appWaiters.forEach(function (w) {
            if (w.timer) clearTimeout(w.timer);
            w.reject(err);
          });
          appWaiters.clear();
          if (bridgeOpenWaiter) {
            if (bridgeOpenWaiter.timer) clearTimeout(bridgeOpenWaiter.timer);
            const bw = bridgeOpenWaiter;
            bridgeOpenWaiter = null;
            bw.reject(err);
          }
        }

        function requestAppPayload(payloadObj, zcodeType, bridgeSessionId) {
          if (closed) return Promise.reject(new Error('中继连接已关闭'));
          if (!paired) return Promise.reject(new Error('中继尚未配对（需 pair_status=matched）'));
          const requestId = payloadObj.requestId || makeHexId(16);
          const req = Object.assign({}, payloadObj, { zcode_type: zcodeType, requestId: requestId });
          return new Promise(function (res, rej) {
            const timer = setTimeout(function () {
              if (bridgeSessionId) {
                if (bridgeOpenWaiter && bridgeOpenWaiter.bridgeSessionId === bridgeSessionId) {
                  bridgeOpenWaiter = null;
                  rej(new Error(zcodeType + ' 响应超时'));
                }
              } else if (appWaiters.has(requestId)) {
                appWaiters.delete(requestId);
                rej(new Error(zcodeType + ' 响应超时'));
              }
            }, appTimeoutMs);

            if (bridgeSessionId) {
              bridgeOpenWaiter = { bridgeSessionId: bridgeSessionId, resolve: res, reject: rej, timer: timer };
            } else {
              appWaiters.set(requestId, { resolve: res, reject: rej, timer: timer });
            }
            try {
              sendJson({
                type: 'data',
                payload: req,
                client_ts: Math.floor(Date.now() / 1000),
              });
            } catch (err) {
              clearTimeout(timer);
              if (bridgeSessionId) bridgeOpenWaiter = null;
              else appWaiters.delete(requestId);
              rej(err);
            }
          });
        }

        function sendRpcPayloadOverBridge(bytes) {
          if (closed || !bridgeIdentity) {
            throw new Error('中继桥未就绪，无法发送 RPC 载荷');
          }
          const msgSeq = nextMessageSeq;
          nextMessageSeq += 1;
          const frames = encodeRpcFrames(bytes, bridgeIdentity, nextPhysicalSeq, msgSeq);
          if (!frames) throw new Error('RPC 载荷编码失败（空或超 16MiB）');
          nextPhysicalSeq += frames.length;
          const nowSec = Math.floor(Date.now() / 1000);
          for (let i = 0; i < frames.length; i++) {
            sendJson({ type: 'data', payload: frames[i], client_ts: nowSec });
          }
        }

        function handleDataPayload(payload) {
          if (!payload || typeof payload !== 'object') return;
          const ztype = payload.zcode_type;
          if (ztype === 'rpc-frame') {
            if (!bridgeIdentity) return;
            const frag = decodeRpcFrame(payload);
            if (!frag || frag.bridgeSessionId !== bridgeIdentity.bridgeSessionId) return;
            const outcome = assembler.accept(frag);
            if (outcome.kind === 'completed') {
              // 仅完整重组且 CRC32 通过后才发 rpc-frame-ack
              sendJson({
                type: 'data',
                payload: makeRpcFrameAck(bridgeIdentity, outcome.messageSeq),
                client_ts: Math.floor(Date.now() / 1000),
              });
              if (rpcMessageCbs.length === 0) {
                pendingRpcPayloads.push(outcome.data);
              } else {
                rpcMessageCbs.forEach(function (cb) {
                  try { cb(outcome.data); } catch (e) { console.error('[朱批] relay rpc cb', e); }
                });
              }
            } else if (outcome.kind === 'duplicate') {
              sendJson({
                type: 'data',
                payload: makeRpcFrameAck(bridgeIdentity, outcome.ackMessageSeq),
                client_ts: Math.floor(Date.now() / 1000),
              });
            } else if (outcome.kind === 'fault') {
              // P6：校验失败绝不回 ACK，直接报错退化并关闭桥
              const faultErr = new Error('中继帧校验失败（' + outcome.reason + '）');
              failAllWaiters(faultErr);
              closeBridge();
            }
            return;
          }
          if (ztype === 'rpc-frame-ack') {
            return;
          }
          if (ztype === 'workspace-bridge-ready') {
            if (bridgeOpenWaiter) {
              const bridge = payload.bridge && typeof payload.bridge === 'object' ? payload.bridge : null;
              const expectedId = (bridge && bridge.bridgeSessionId) || payload.bridgeSessionId;
              if (!expectedId || expectedId === bridgeOpenWaiter.bridgeSessionId) {
                // 同步绑定桥身份并归零重组器，确保紧随 bridge-ready 到达的 [200] Initialize rpc-frame 不被早丢
                if (bridge && bridge.bridgeSessionId) {
                  bridgeIdentity = {
                    bridgeSessionId: String(bridge.bridgeSessionId),
                    bridgeGeneration: Number.isInteger(bridge.bridgeGeneration) ? bridge.bridgeGeneration : 1,
                    recoveryId: bridge.recoveryId ? String(bridge.recoveryId) : null,
                  };
                  nextPhysicalSeq = 1;
                  nextMessageSeq = 1;
                  assembler.reset();
                }
                const bw = bridgeOpenWaiter;
                bridgeOpenWaiter = null;
                if (bw.timer) clearTimeout(bw.timer);
                bw.resolve(payload);
              }
            }
            return;
          }
          if (ztype === 'app-error' || ztype === 'workspace-bridge-error') {
            const msg = [payload.reason, payload.error].filter(Boolean).join(': ') || (ztype + ' 错误');
            const err = new Error(msg);
            if (payload.requestId && appWaiters.has(payload.requestId)) {
              const w = appWaiters.get(payload.requestId);
              appWaiters.delete(payload.requestId);
              if (w.timer) clearTimeout(w.timer);
              w.reject(err);
              return;
            }
            if (bridgeOpenWaiter && (!payload.bridgeSessionId || payload.bridgeSessionId === bridgeOpenWaiter.bridgeSessionId)) {
              const bw = bridgeOpenWaiter;
              bridgeOpenWaiter = null;
              if (bw.timer) clearTimeout(bw.timer);
              bw.reject(err);
              return;
            }
            return;
          }
          if (payload.requestId && appWaiters.has(payload.requestId)) {
            const w = appWaiters.get(payload.requestId);
            appWaiters.delete(payload.requestId);
            if (w.timer) clearTimeout(w.timer);
            w.resolve(payload);
          }
        }

        function closeBridge() {
          if (closed) return;
          closed = true;
          clearTimers();
          failAllWaiters(new Error('中继连接已关闭'));
          try { socket.close(); } catch (e) { /* 幂等 */ }
          closeCbs.forEach(function (cb) {
            try { cb(); } catch (e) { /* 忽略 */ }
          });
        }

        function onPairedMatched() {
          if (paired) return;
          paired = true;
          if (waitingTimer) { clearTimeout(waitingTimer); waitingTimer = null; }
          startHeartbeat();

          // 1. bootstrap-request → 2. workspace-list-request → 3. workspace-bridge-open
          let desktopVersion = config.desktopAppVersion || '';
          let initialViewState = null;
          let bootstrapTasks = [];
          let workspaces = [];
          let activeWorkspaceKey = '';
          let activeTaskId = '';

          requestAppPayload({}, 'bootstrap-request')
            .then(function (bootResp) {
              const res = (bootResp && bootResp.result) || {};
              if (res.desktopAppVersion) desktopVersion = String(res.desktopAppVersion);
              initialViewState = res.initialViewState || null;
              bootstrapTasks = Array.isArray(res.tasks) ? res.tasks : [];
              return requestAppPayload({}, 'workspace-list-request').catch(function () { return null; });
            })
            .then(function (wsResp) {
              const listRes = (wsResp && wsResp.result) || {};
              workspaces = parseWorkspaceList(listRes.workspaces);
              activeWorkspaceKey = listRes.activeWorkspaceKey
                || (initialViewState && initialViewState.activeWorkspaceKey)
                || (workspaces[0] && workspaces[0].workspaceKey)
                || '';
              activeTaskId = listRes.activeTaskId
                || (initialViewState && initialViewState.activeTaskId)
                || '';
              if (!activeWorkspaceKey) {
                throw new Error('中继 bootstrap 未提供 activeWorkspaceKey');
              }
              const bridgeSessionId = makeHexId(32);
              const openPayload = {
                bridgeSessionId: bridgeSessionId,
                bridgeGeneration: 1,
                workspaceKey: activeWorkspaceKey,
              };
              if (activeTaskId) openPayload.taskId = activeTaskId;
              return requestAppPayload(openPayload, 'workspace-bridge-open', bridgeSessionId);
            })
            .then(function (readyResp) {
              const bridge = readyResp && readyResp.bridge;
              if (!bridge || !bridge.bridgeSessionId) {
                throw new Error('workspace-bridge-ready 缺 bridge 字段');
              }
              // 若 bridgeIdentity 尚未由 handleDataPayload 同步绑定，此处兜底绑定
              if (!bridgeIdentity || bridgeIdentity.bridgeSessionId !== String(bridge.bridgeSessionId)) {
                bridgeIdentity = {
                  bridgeSessionId: String(bridge.bridgeSessionId),
                  bridgeGeneration: Number.isInteger(bridge.bridgeGeneration) ? bridge.bridgeGeneration : 1,
                  recoveryId: bridge.recoveryId ? String(bridge.recoveryId) : null,
                };
                nextPhysicalSeq = 1;
                nextMessageSeq = 1;
                assembler.reset();
              }

              const matchedWs = workspaces.filter(function (w) {
                return w.workspaceKey === (bridge.workspaceKey || activeWorkspaceKey)
                  || w.path === bridge.workspacePath;
              })[0];
              const workspacePath = String(bridge.workspacePath || (matchedWs && matchedWs.path) || activeWorkspaceKey);
              const workspaceIdentity = String(
                bridge.workspaceIdentity || (matchedWs && matchedWs.workspaceIdentity) || '',
              );

              // 创建桥内纯载荷 RPC 客户端（无 13B 头），等待桌面下行 [200] Initialize
              const bridgeTransport = {
                send: function (bytes) { sendRpcPayloadOverBridge(bytes); },
                onMessage: function (cb) {
                  rpcMessageCbs.push(cb);
                  while (pendingRpcPayloads.length > 0) {
                    const buffered = pendingRpcPayloads.shift();
                    try { cb(buffered); } catch (e) { console.error('[朱批] relay buffered rpc cb', e); }
                  }
                },
                onClose: function (cb) { closeCbs.push(cb); },
                close: function () { closeBridge(); },
              };
              const client = rpcClientFactory.createRpcClient(bridgeTransport, {
                rawPayload: true,
                requireInitialize: true,
                timeoutMs: params.rpcTimeoutMs || 30000,
              });

              return client.waitForInitialize(appTimeoutMs)
                .then(function () {
                  return client.call('zcode-agent', 'helloConversationV4', []);
                })
                .then(function (helloValue) {
                  const hello = rpcConnection.parseHello(helloValue);
                  if (!hello) throw new Error('hello 解析失败');
                  if (hello.protocolVersion !== rpcConnection.WIRE_PROTOCOL_VERSION) {
                    throw new Error('协议版本不符：v4 wire v' + hello.protocolVersion);
                  }
                  if (hello.clientMode !== 'web-remote-replayable') {
                    throw new Error('clientMode=' + hello.clientMode);
                  }
                  const fields = {
                    kind: 'clientHello',
                    protocolVersion: rpcConnection.WIRE_PROTOCOL_VERSION,
                    clientId: clientId,
                    clientKind: 'mobileApp',
                    appVersion: appVersion,
                  };
                  const caps = {};
                  if (hello.capabilities.workflowRunDeltas === true) caps.workflowRunDeltas = true;
                  if (hello.capabilities.pluginDiscovery === true) caps.pluginDiscoveryUi = true;
                  if (Object.keys(caps).length > 0) fields.capabilities = caps;
                  return client.call('zcode-agent', 'initializeConversationV4', [fields])
                    .then(function () {
                      return {
                        config: config,
                        client: client,
                        clientId: clientId,
                        hello: hello,
                        desktopAppVersion: desktopVersion,
                        workspace: {
                          path: workspacePath,
                          label: (matchedWs && matchedWs.name) || '',
                          workspaceIdentity: workspaceIdentity,
                        },
                        workspaces: workspaces,
                        bootstrapTasks: bootstrapTasks,
                        bridgeIdentity: bridgeIdentity,
                        close: closeBridge,
                      };
                    });
                });
            })
            .then(function (connected) {
              if (!pairSettled) {
                pairSettled = true;
                resolve(connected);
              }
            })
            .catch(function (err) {
              closeBridge();
              if (!pairSettled) {
                pairSettled = true;
                reject(err);
              }
            });
        }

        socket.onMessage(function (data) {
          if (typeof data !== 'string') return; // Relay V2 WS 层仅走 JSON 文本帧
          let msg;
          try { msg = JSON.parse(data); } catch (e) { return; }
          if (!msg || typeof msg !== 'object') return;
          const msgType = msg.type;
          if (msgType === 'auth_ack' || msgType === 'pair_status_response') {
            const status = msg.pair_status;
            if (status === 'matched') {
              onPairedMatched();
            } else if (status === 'waiting') {
              startHeartbeat();
              if (!waitingTimer && waitingTimeoutMs > 0) {
                waitingTimer = setTimeout(function () {
                  closeBridge();
                  if (!pairSettled) {
                    pairSettled = true;
                    reject(new Error('等待桌面端配对超时（pair_status=waiting）'));
                  }
                }, waitingTimeoutMs);
              }
            } else {
              closeBridge();
              if (!pairSettled) {
                pairSettled = true;
                reject(new Error('中继配对失败（pair_status=' + String(status || 'unknown') + '）'));
              }
            }
          } else if (msgType === 'auth_error' || msgType === 'error') {
            const errMsg = msg.message || msg.code || '中继认证失败';
            closeBridge();
            if (!pairSettled) {
              pairSettled = true;
              reject(new Error(errMsg));
            }
          } else if (msgType === 'data') {
            handleDataPayload(msg.payload);
          }
        });

        socket.onClose(function () {
          const wasClosed = closed;
          closed = true;
          clearTimers();
          failAllWaiters(new Error('中继连接已关闭'));
          if (!wasClosed) {
            closeCbs.forEach(function (cb) {
              try { cb(); } catch (e) { /* 忽略 */ }
            });
          }
          if (!pairSettled) {
            pairSettled = true;
            reject(new Error('中继连接已关闭（配对/握手未完成）'));
          }
        });

        socket.send(buildAuthInitText(
          config, Math.floor(Date.now() / 1000), platform, appVersion, clientName,
        ));
      });
    });
}

module.exports = {
  TRUSTED_RELAY_DOMAINS: TRUSTED_RELAY_DOMAINS,
  MAX_PHYSICAL_FRAME_BYTES: MAX_PHYSICAL_FRAME_BYTES,
  MAX_MESSAGE_BYTES: MAX_MESSAGE_BYTES,
  MAX_FRAGMENTS: MAX_FRAGMENTS,
  isTrustedRelayHost: isTrustedRelayHost,
  parseRelayLink: parseRelayLink,
  buildSocketUrl: buildSocketUrl,
  buildAuthInitText: buildAuthInitText,
  buildPairStatusQueryText: buildPairStatusQueryText,
  parseTokenResponse: parseTokenResponse,
  encodeRpcFrames: encodeRpcFrames,
  decodeRpcFrame: decodeRpcFrame,
  makeRpcFrameAck: makeRpcFrameAck,
  createFrameAssembler: createFrameAssembler,
  connectRelayV2: connectRelayV2,
};
