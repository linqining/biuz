// 连接管理器（应用级）—— LAN 直连 + 云中继 V2 统一管理与全部 Store 数据源装配。
//
// 纪律（AGENTS.md §5-5 / §5-12 / §5-13）：
// - 所有 RPC 经 rpc-client（唯一出口，强制 ReadOnlyGate）；
// - LAN 与 Relay V2 共用 wireSources()，统一装配 commandFace（clientId / workspacePath /
//   workspaceIdentity / per-session 帧路由）；
// - 未连接/失败如实上屏，绝不填假数据。

const rpcConnection = require('./rpc-connection.js');
const relayV2 = require('./relay-v2.js');
const wxTransport = require('./wx-transport.js');
const credentialStore = require('./credential-store.js');
const store = require('./store.js');
const chatStore = require('./chat-store.js');
const filesStore = require('./files-store.js');
const diffStore = require('./diff-store.js');
const trajectoryStore = require('./trajectory-store.js');
const capabilityStore = require('./capability-store.js');
const capability = require('./capability.js');
const devicesStore = require('./devices-store.js');

let active = null; // { client, serverInfo, workspace, hello, clientId, mode, jwt?, httpOrigin?, httpGetJson? }

function getState() {
  return active;
}

function lastAddressState() {
  return credentialStore.readDesktopAddress();
}

function lastAddress() {
  const state = lastAddressState();
  return state.baseUrl ? { baseUrl: state.baseUrl, token: state.token } : null;
}

function saveAddress(baseUrl, token) {
  const result = credentialStore.saveDesktopAddressAsync(baseUrl, token || '');
  if (result && typeof result.then === 'function') {
    result.catch(function () { /* 不阻断连接；诊断面另有记录 */ });
  }
  return result;
}

/** 连接局域网桌面端并点亮全部 store + commandFace（修复原 LAN 未初始化 commandFace 缺陷）。 */
function connectDesktop(params) {
  const baseUrl = (params && params.baseUrl || '').trim();
  const token = (params && params.token || '').trim();
  if (!baseUrl) return Promise.reject(new Error('请先填写桌面端地址'));
  saveAddress(baseUrl, token);
  const socketFactory = (params && params.socketFactory) || wxTransport.wxSocketFactory;
  const httpGet = (params && params.httpGet) || wxTransport.wxHttpGet;
  return rpcConnection.connect({
    baseUrl: baseUrl,
    token: token,
    appVersion: '1.0.0',
    socketFactory: socketFactory,
    httpGet: httpGet,
  }).then(function (result) {
    disposeCommandFace();
    active = {
      client: result.client,
      serverInfo: result.serverInfo,
      workspace: result.workspace,
      hello: result.hello,
      clientId: result.clientId,
      deviceName: result.serverInfo.name || '桌面端',
      mode: 'lan',
      baseUrl: baseUrl,
    };
    store.setIdentity({
      deviceName: active.deviceName,
      accountName: (result.hello && result.hello.authUserId) || '',
    });
    wireSources(active);
    store.refresh();
    return active;
  });
}

function getRelayJwtState() {
  return credentialStore.readJwt();
}

function getRelayJwt() {
  const state = getRelayJwtState();
  return state.outcome === credentialStore.OUTCOME_OK ? state.value : '';
}

/**
 * 中继 V2 连接（真机数据路径）：
 * 信任域名校验 → POST /api/v1/remote/token → ws2 → auth_init → pair_status==="matched" →
 * bootstrap → workspace-list → workspace-bridge-open → rpc-frame + [200] Initialize →
 * v4 helloConversationV4 / initializeConversationV4（真实 clientId + 真实 workspace）。
 */
function connectRelayDesktop(params) {
  const opts = params || {};
  const allowUntrusted = opts.allowUntrustedHostForTest === true;
  const relayLinkInput = opts.relayLink;
  const parsed = typeof relayLinkInput === 'string'
    ? relayV2.parseRelayLink(relayLinkInput.trim(), { allowUntrustedHostForTest: allowUntrusted })
    : relayLinkInput;
  const jwt = (opts.jwt || '').trim() || getRelayJwt();
  if (!parsed) return Promise.reject(new Error('中继链接无效或域名不受信任（需 https + 官方域名 + /remote/ + sid）'));
  if (!jwt) return Promise.reject(new Error('云中继需要登录 Z.ai 账号（缺 JWT）'));
  const socketFactory = opts.socketFactory || wxTransport.wxSocketFactory;
  const httpPost = opts.httpPost || wxTransport.wxHttpPost;
  const httpGetJson = opts.httpGetJson || wxTransport.wxHttpGetJson;
  if (opts.persist !== false) saveAddress(parsed.httpOrigin, jwt);
  return relayV2.connectRelayV2({
    relayLink: parsed,
    jwt: jwt,
    platform: 'miniprogram',
    appVersion: '1.0.0',
    socketFactory: socketFactory,
    httpPost: httpPost,
    heartbeatIntervalMs: opts.heartbeatIntervalMs,
    waitingTimeoutMs: opts.waitingTimeoutMs,
    appTimeoutMs: opts.appTimeoutMs,
    allowUntrustedHostForTest: allowUntrusted,
  }).then(function (result) {
    disposeCommandFace();
    const deviceName = parsed.machineName || '云端中继';
    active = {
      client: result.client,
      serverInfo: {
        name: deviceName,
        version: result.desktopAppVersion || parsed.desktopAppVersion || '',
        workspaces: result.workspaces || [],
      },
      workspace: result.workspace,
      hello: result.hello || { authUserId: '' },
      clientId: result.clientId,
      deviceName: deviceName,
      mode: 'relay-v2',
      jwt: jwt,
      httpOrigin: parsed.httpOrigin,
      httpGetJson: httpGetJson,
      closeRelay: result.close,
    };
    store.setIdentity({
      deviceName: deviceName,
      accountName: (active.hello && active.hello.authUserId) || '',
    });
    wireSources(active);
    store.refresh();
    return active;
  });
}

// MARK: - 会话帧流与命令上下文（per-session 路由 + M2/M3 严格水位控制）

const commandFace = {
  client: null,
  workspacePath: '',
  workspaceIdentity: '',
  clientId: '',
  frameStreamKey: '',
  unsubscribeFrames: null,
  activeSessionId: '',
  // sessionId → { subscriptionId, watermarkSeq, logEpoch, revision }
  sessions: {},
};

const pendingListeners = new Set();

function getSessionState(sessionId) {
  if (!commandFace.sessions[sessionId]) {
    commandFace.sessions[sessionId] = {
      subscriptionId: '',
      watermarkSeq: 0,
      logEpoch: '',
      revision: 0,
      pendingInteractions: [],
    };
  }
  return commandFace.sessions[sessionId];
}

function subscribePendingInteractions(fn) {
  pendingListeners.add(fn);
  return function unsubscribe() {
    pendingListeners.delete(fn);
  };
}

function getCachedPendingInteractions(sessionId) {
  const sub = sessionId && commandFace.sessions[sessionId];
  return (sub && Array.isArray(sub.pendingInteractions)) ? sub.pendingInteractions : [];
}

/** M2：判断快照是否陈旧（同 logEpoch 且 snapshotSeq <= watermarkSeq 时丢弃）。 */
function shouldDropStaleSnapshot(subState, incomingLogEpoch, snapshotSeq) {
  if (!subState || subState.watermarkSeq <= 0) return false;
  if (typeof snapshotSeq !== 'number') return false;
  if (incomingLogEpoch && subState.logEpoch && incomingLogEpoch !== subState.logEpoch) {
    return false;
  }
  return snapshotSeq <= subState.watermarkSeq;
}

function resyncConversation(sessionId) {
  const face = commandFace;
  const subState = face.sessions[sessionId];
  if (!face.client || !subState || !subState.subscriptionId || !face.workspacePath) return;
  const req = {
    subscriptionId: subState.subscriptionId,
    base: null,
    workspacePath: face.workspacePath,
  };
  if (face.workspaceIdentity) req.workspaceIdentity = face.workspaceIdentity;
  face.client
    .call('zcode-agent', 'resyncConversationV4', [req])
    .catch(function (err) {
      console.error('[朱批] resync 失败', err);
    });
}

/**
 * 解析单帧 TopicWireFrame（宽容兼容包裹 payload 形态与直出形态）并按 sessionId 路由：
 * - 修复原闭包锁死首会话 bug；
 * - M2 丢弃陈旧快照；
 * - M3 严格半开区间连续性检查 `fromSeq === watermarkSeq`（断档触发 resync）。
 */
function handleConversationFrame(rawFrame) {
  if (!rawFrame || typeof rawFrame !== 'object') return;
  const inner = (rawFrame.payload && typeof rawFrame.payload === 'object' && !rawFrame.snapshot && !rawFrame.delta)
    ? rawFrame.payload
    : rawFrame;
  const topic = rawFrame.topic || inner.topic || '';
  if (typeof topic !== 'string' || topic.indexOf('conversation/') !== 0) return;
  const sessionId = topic.slice('conversation/'.length);
  if (!sessionId) return;
  const subState = commandFace.sessions[sessionId];
  if (!subState) return;

  const frameSubId = rawFrame.subscriptionId || inner.subscriptionId;
  if (subState.subscriptionId && frameSubId && frameSubId !== subState.subscriptionId) return;

  const snap = inner.snapshot && typeof inner.snapshot === 'object' ? inner.snapshot : null;
  const delta = inner.delta && typeof inner.delta === 'object' ? inner.delta : null;
  const incomingEpoch = String(
    inner.logEpoch || rawFrame.logEpoch
    || (snap && snap.logEpoch) || (delta && delta.logEpoch) || '',
  );

  if (snap) {
    const snapSeq = typeof inner.snapshotSeq === 'number'
      ? inner.snapshotSeq
      : (typeof inner.toSeq === 'number' ? inner.toSeq
        : (typeof snap.seq === 'number' ? snap.seq : null));
    if (shouldDropStaleSnapshot(subState, incomingEpoch, snapSeq)) return;
    if (incomingEpoch) subState.logEpoch = incomingEpoch;
    if (typeof snapSeq === 'number') subState.watermarkSeq = snapSeq;
    if (typeof snap.revision === 'number') subState.revision = snap.revision;
    else if (typeof inner.revision === 'number') subState.revision = inner.revision;
  } else if (delta || typeof inner.toSeq === 'number') {
    const fromSeq = typeof inner.fromSeq === 'number' ? inner.fromSeq : null;
    const toSeq = typeof inner.toSeq === 'number' ? inner.toSeq : null;
    if (incomingEpoch && subState.logEpoch && incomingEpoch !== subState.logEpoch) {
      resyncConversation(sessionId);
      return;
    }
    if (toSeq !== null && toSeq <= subState.watermarkSeq) return;
    // M3：严格半开区间 (fromSeq, toSeq]，连续条件为 fromSeq === watermarkSeq
    if (fromSeq !== null && subState.watermarkSeq > 0 && fromSeq !== subState.watermarkSeq) {
      resyncConversation(sessionId);
      return;
    }
    if (toSeq !== null) subState.watermarkSeq = toSeq;
    if (incomingEpoch && !subState.logEpoch) subState.logEpoch = incomingEpoch;
    if (delta && typeof delta.revision === 'number') subState.revision = delta.revision;
    else if (typeof inner.revision === 'number') subState.revision = inner.revision;
  }

  const source = snap || delta;
  if (!source) return;
  const state = source.state && typeof source.state === 'object' ? source.state : null;
  const raw = (state && state.pendingInteractions !== undefined)
    ? state.pendingInteractions
    : source.pendingInteractions;
  if (raw === undefined || raw === null) {
    if (snap && !delta) resyncConversation(sessionId);
    return;
  }
  const chatModel = require('./chat-model.js');
  const parsed = chatModel.parsePendingInteractions(raw);
  subState.pendingInteractions = parsed;
  pendingListeners.forEach(function (fn) {
    try { fn(sessionId, parsed); } catch (e) { /* 忽略监听异常 */ }
  });
  if (!commandFace.activeSessionId || commandFace.activeSessionId === sessionId) {
    chatStore.setPendingInteractions(parsed);
  }
}

/** conversation 帧流挂载（工作区级单例，按 frame.topic 路由到任意已订阅会话）。 */
function ensureConversationFrames() {
  const face = commandFace;
  if (!face.client || !face.workspacePath) return;
  const streamKey = face.workspaceIdentity || face.workspacePath;
  if (face.frameStreamKey === streamKey) return;
  if (face.unsubscribeFrames) {
    try { face.unsubscribeFrames(); } catch (e) { /* 忽略 */ }
  }
  face.frameStreamKey = streamKey;
  const arg = { workspacePath: face.workspacePath };
  if (face.workspaceIdentity) arg.workspaceIdentity = face.workspaceIdentity;
  face.unsubscribeFrames = face.client.listen(
    'zcode-agent',
    'onDynamicConversationFrame',
    arg,
    handleConversationFrame,
  );
}

function subscribeConversation(sessionId) {
  return _doSubscribeConversation(sessionId, true);
}

/** U-05 待批页后台预热订阅（不篡改当前 chat 活跃会话指针；已持有 subscriptionId 时幂等复用）。 */
function subscribeConversationSilent(sessionId) {
  const existing = sessionId && commandFace.sessions[sessionId];
  if (existing && existing.subscriptionId) {
    return Promise.resolve({ ok: true, subscriptionId: existing.subscriptionId });
  }
  return _doSubscribeConversation(sessionId, false);
}

function _doSubscribeConversation(sessionId, markActive) {
  const face = commandFace;
  if (!face.client || !sessionId || !face.workspacePath) {
    return Promise.resolve({ ok: false, failure: { kind: 'undelivered', text: '未连接桌面端' } });
  }
  if (markActive) face.activeSessionId = sessionId;
  const subState = getSessionState(sessionId);
  ensureConversationFrames();
  const req = {
    topic: 'conversation/' + sessionId,
    sessionId: sessionId,
    workspacePath: face.workspacePath,
  };
  if (face.workspaceIdentity) req.workspaceIdentity = face.workspaceIdentity;
  return face.client
    .call('zcode-agent', 'subscribeConversationV4', [req])
    .then(function (reply) {
      const subscriptionId = (reply && typeof reply === 'object')
        ? ((reply.ack && reply.ack.subscriptionId) || reply.subscriptionId)
        : null;
      if (!subscriptionId) {
        return { ok: false, failure: { kind: 'unknown', text: '订阅回执缺 subscriptionId（丢帧自愈链不可用）' } };
      }
      subState.subscriptionId = subscriptionId;
      return { ok: true, subscriptionId: subscriptionId };
    })
    .catch(function (err) {
      return { ok: false, failure: { kind: 'undelivered', text: (err && err.message) || String(err) } };
    });
}

function resolveInteraction(sessionId, interactionId, answer) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ ok: false, failure: { kind: 'undelivered', text: '未连接桌面端，批准需要在连接后操作' } });
  }
  const rpcCommand = require('./rpc-command.js');
  const args = rpcCommand.makeSendConversationArgs({
    clientId: face.clientId,
    type: 'resolveInteraction',
    payload: { interactionId: interactionId, answer: answer },
    sessionId: sessionId,
    workspacePath: face.workspacePath,
    workspaceIdentity: face.workspaceIdentity || undefined,
  });
  return face.client
    .call('zcode-agent', 'sendConversationCommandV4', args)
    .then(function (ack) {
      const status = rpcCommand.ackStatus(ack);
      if (rpcCommand.isAuthoritativeSuccess(status)) return { ok: true, status: status };
      if (rpcCommand.isFailureStatus(status)) {
        const detail = (ack && (ack.reasonCode || (ack.ack && ack.ack.reasonCode))) || status || '?';
        const message = (ack && (ack.message || (ack.ack && ack.ack.message))) || '';
        return { ok: false, failure: { kind: 'rejected', text: detail + (message ? ' ' + message : '') } };
      }
      return { ok: false, failure: { kind: 'unknown', text: '回执状态缺席（旧桌面），视为未定案' } };
    })
    .catch(function (err) {
      return { ok: false, failure: { kind: 'undelivered', text: (err && err.message) || '命令未送达' } };
    });
}

function snoozeInteractionAutoResolution(sessionId, interactionId) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ ok: false, failure: { kind: 'undelivered', text: '未连接桌面端' } });
  }
  const rpcCommand = require('./rpc-command.js');
  const args = rpcCommand.makeSendConversationArgs({
    clientId: face.clientId,
    type: 'snoozeInteractionAutoResolution',
    payload: { interactionId: interactionId },
    sessionId: sessionId,
    workspacePath: face.workspacePath,
    workspaceIdentity: face.workspaceIdentity || undefined,
  });
  return face.client
    .call('zcode-agent', 'sendConversationCommandV4', args)
    .then(function (ack) {
      const status = rpcCommand.ackStatus(ack);
      if (rpcCommand.isAuthoritativeSuccess(status)) return { ok: true, status: status };
      if (rpcCommand.isFailureStatus(status)) {
        const detail = (ack && (ack.reasonCode || (ack.ack && ack.ack.reasonCode))) || status || '?';
        return { ok: false, failure: { kind: 'rejected', text: detail } };
      }
      return { ok: false, failure: { kind: 'unknown', text: '回执状态缺席（旧桌面）' } };
    })
    .catch(function (err) {
      return { ok: false, failure: { kind: 'undelivered', text: (err && err.message) || '命令未送达' } };
    });
}

function searchWorkspaceFiles(query, limit) {
  const face = commandFace;
  if (!face.client) return Promise.resolve([]);
  const trimmed = String(query || '').trim();
  if (!trimmed) return Promise.resolve([]);
  const args = [{ rootPath: face.workspacePath, query: trimmed, limit: limit || 50 }];
  return face.client.call('file', 'searchWorkspaceFiles', args).then(function (value) {
    const entries = Array.isArray(value) ? value : [];
    return entries.map(function (entry) {
      if (!entry || typeof entry !== 'object') return null;
      const name = entry.name;
      const path = entry.path;
      if (!name || !path) return null;
      return { id: String(path), name: String(name), path: String(path) };
    }).filter(function (row) { return !!row; });
  }).catch(function () { return []; });
}

function workflowRunsFor(sessionId) {
  const face = commandFace;
  if (!face.client) return Promise.resolve([]);
  const req = {
    workspacePath: face.workspacePath,
    sessionId: sessionId,
    limit: 20,
  };
  if (face.workspaceIdentity) req.workspaceIdentity = face.workspaceIdentity;
  return face.client.call('zcode-agent', 'conversationWorkflowRunsV4', [req])
    .then(function (value) {
      const runs = (value && value.runs) ||
        (value && value.result && value.result.runs) ||
        (value && value.result && value.result.workflowRun) || null;
      const list = Array.isArray(runs) ? runs : (runs ? [runs] : []);
      return list.map(parseWorkflowRun).filter(function (r) { return !!r; });
    }).catch(function () { return []; });
}

function parseWorkflowRun(json) {
  const d = json && typeof json === 'object' ? json : null;
  if (!d) return null;
  const id = d.runId || d.workflowRunId || d.id;
  if (!id) return null;
  const concurrency = (d.concurrency && typeof d.concurrency === 'object') ? d.concurrency : {};
  return {
    id: String(id),
    name: d.name || d.workflowName || d.title || '工作流',
    rawStatus: d.status || 'pending',
    isLive: d.status === 'pending' || d.status === 'running',
    stopReason: d.stopReason || null,
    error: d.error || null,
    resultPreview: d.resultPreview || null,
    resumedFrom: d.resumedFrom || null,
    supersededBy: d.supersededBy || null,
    spentTokens: (d.usage && d.usage.spentTokens) || null,
    usageNodesUsed: (d.usage && d.usage.nodesUsed) || null,
    phaseCount: (d.phases && d.phases.length) || (d.phaseNames && d.phaseNames.length) || null,
    phases: (Array.isArray(d.phases) && d.phases.length > 0)
      ? d.phases.map(function (p) {
          if (!p || typeof p !== 'object' || !p.name) return null;
          return { name: String(p.name), status: String(p.status || 'pending') };
        }).filter(function (p) { return !!p; })
      : (Array.isArray(d.phaseNames)
        ? d.phaseNames.map(function (n) {
            return n ? { name: String(n), status: d.status || 'pending' } : null;
          }).filter(function (p) { return !!p; })
        : []),
    artifactsCount: (d.artifacts && d.artifacts.length) || 0,
    concurrencyLimit: concurrency.limit || null,
    concurrencyCap: concurrency.cap || null,
    concurrencyCooldownMs: concurrency.cooldownMs || null,
    failureCode: d.failureCode || null,
    workId: d.workId || String(id),
  };
}

function saveWorkflowRun(sessionId, runId, name, description, scope, overwrite) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ ok: false, text: '未连接桌面端' });
  }
  const fields = {
    workspacePath: face.workspacePath,
    runId: runId,
    name: name,
    meta: { description: description || '' },
    scope: scope || 'project',
  };
  if (sessionId) fields.sessionId = sessionId;
  if (face.workspaceIdentity) fields.workspaceIdentity = face.workspaceIdentity;
  if (overwrite) fields.overwrite = true;
  return face.client.call('zcode-agent', 'saveSavedWorkflowFromRun', [fields])
    .then(function (value) {
      const d = value || {};
      if (d.ok === true) {
        return {
          ok: true,
          name: d.name || name,
          scope: d.scope || scope,
          overwritten: d.overwritten === true,
        };
      }
      const reason = d.reason || 'unknown';
      if (reason === 'target_exists') return { ok: false, targetExists: true };
      return { ok: false, text: d.detail || reason };
    }).catch(function (err) {
      return { ok: false, text: (err && err.message) || '连接中断或超时' };
    });
}

function savedWorkflowForRun(sessionId, runId) {
  const face = commandFace;
  if (!face.client) return Promise.resolve(null);
  const req = {
    workspacePath: face.workspacePath,
    sessionId: sessionId,
    runId: runId,
  };
  if (face.workspaceIdentity) req.workspaceIdentity = face.workspaceIdentity;
  return face.client.call('zcode-agent', 'findSavedWorkflowForRun', [req])
    .then(function (value) {
      const entry = value && value.entry;
      if (!entry || !entry.name) return null;
      return { name: String(entry.name), scope: String(entry.scope || 'project') };
    }).catch(function () { return null; });
}

/**
 * 新建会话（v4 `createSession`，sessionId: null）。
 * firstText 非空时作为 `firstInput.text` 随建会话一并下发启动首轮；留空则建空草稿会话。
 */
function createSession(firstText) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ ok: false, text: '未连接桌面端' });
  }
  const rpcCommand = require('./rpc-command.js');
  const trimmed = typeof firstText === 'string' ? firstText.trim() : '';
  const payload = trimmed ? { firstInput: { text: trimmed } } : {};
  const createArgs = rpcCommand.makeSendConversationArgs({
    clientId: face.clientId,
    type: 'createSession',
    payload: payload,
    sessionId: null,
    workspacePath: face.workspacePath,
    workspaceIdentity: face.workspaceIdentity || undefined,
  });
  return face.client.call('zcode-agent', 'sendConversationCommandV4', createArgs)
    .then(function (createAck) {
      const status = rpcCommand.ackStatus(createAck);
      if (!rpcCommand.isAuthoritativeSuccess(status)) {
        return {
          ok: false,
          text: (createAck && (createAck.message || createAck.reasonCode)) || status || '创建会话失败',
        };
      }
      const res = rpcCommand.ackResult(createAck);
      const newSessionId = res && res.sessionId ? String(res.sessionId) : '';
      if (!newSessionId) {
        return { ok: false, text: '创建会话成功但未返回 sessionId' };
      }
      return { ok: true, sessionId: newSessionId };
    })
    .catch(function (err) {
      return { ok: false, text: (err && err.message) || '命令未送达' };
    });
}

/**
 * P7 两步启动已保存工作流：
 * Step 1: `createSession` (sessionId: null) → 取 ACK `result.sessionId`；
 * Step 2: `startSavedWorkflow` (sessionId: newSessionId, payload: { name, scope? })。
 */
function rerunWorkflow(name, scope) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ ok: false, text: '未连接桌面端' });
  }
  const rpcCommand = require('./rpc-command.js');
  const createArgs = rpcCommand.makeSendConversationArgs({
    clientId: face.clientId,
    type: 'createSession',
    payload: {},
    sessionId: null,
    workspacePath: face.workspacePath,
    workspaceIdentity: face.workspaceIdentity || undefined,
  });
  return face.client.call('zcode-agent', 'sendConversationCommandV4', createArgs)
    .then(function (createAck) {
      const createStatus = rpcCommand.ackStatus(createAck);
      if (!rpcCommand.isAuthoritativeSuccess(createStatus)) {
        return {
          ok: false,
          text: (createAck && (createAck.message || createAck.reasonCode)) || createStatus || '创建工作流会话失败',
        };
      }
      const res = rpcCommand.ackResult(createAck);
      const newSessionId = res && res.sessionId ? String(res.sessionId) : '';
      if (!newSessionId) {
        return { ok: false, text: '创建会话成功但未返回 sessionId' };
      }
      const startPayload = { name: name };
      if (scope) startPayload.scope = scope;
      const startArgs = rpcCommand.makeSendConversationArgs({
        clientId: face.clientId,
        type: 'startSavedWorkflow',
        payload: startPayload,
        sessionId: newSessionId,
        workspacePath: face.workspacePath,
        workspaceIdentity: face.workspaceIdentity || undefined,
      });
      return face.client.call('zcode-agent', 'sendConversationCommandV4', startArgs)
        .then(function (ack) {
          const status = rpcCommand.ackStatus(ack);
          if (rpcCommand.isAuthoritativeSuccess(status)) {
            return { ok: true, sessionId: newSessionId };
          }
          const detail = (ack && (ack.message || ack.reasonCode)) || status || '桌面端拒绝';
          return { ok: false, text: detail };
        });
    }).catch(function (err) {
      return { ok: false, text: (err && err.message) || '命令未送达' };
    });
}

/** P-10 已保存工作流清单（协议接口文档 §9.1 `listSavedWorkflows`，无参调用，多形态回执宽容）。 */
function listSavedWorkflows() {
  const face = commandFace;
  if (!face.client) return Promise.resolve([]);
  return face.client.call('zcode-agent', 'listSavedWorkflows', []).then(function (value) {
    const rawList = Array.isArray(value)
      ? value
      : ((value && (value.workflows || value.savedWorkflows || value.items)) || []);
    return (Array.isArray(rawList) ? rawList : []).map(function (w) {
      if (!w || typeof w !== 'object') return null;
      const name = w.name || w.workflowName || w.id;
      if (!name) return null;
      return {
        id: String(w.id || name),
        name: String(name),
        description: String(w.description || ''),
        scope: String(w.scope || 'project'),
      };
    }).filter(function (row) { return !!row; });
  }).catch(function () { return []; });
}

function listSkills() {
  const face = commandFace;
  if (!face.client) return Promise.resolve([]);
  const req = { workspacePath: face.workspacePath };
  if (face.workspaceIdentity) req.workspaceIdentity = face.workspaceIdentity;
  return face.client.call('skills', 'list', [req]).then(function (value) {
    const skills = (value && value.skills) || [];
    return skills.map(function (s) {
      if (!s || typeof s !== 'object' || !s.id) return null;
      return {
        id: String(s.id),
        name: String(s.name || s.id),
        description: String(s.description || ''),
      };
    }).filter(function (row) { return !!row; });
  }).catch(function () { return []; });
}

function readFileText(path, offset, length) {
  const face = commandFace;
  if (!face.client) return Promise.resolve(null);
  const fields = { path: path };
  if (offset > 0) fields.offset = offset;
  if (length) fields.length = length;
  return face.client.call('file', 'readTextFile', [fields]).then(function (value) {
    const d = value || {};
    if (typeof d.content !== 'string') return null;
    return {
      content: d.content,
      totalBytes: Number(d.totalBytes || 0),
      bytesRead: Number(d.bytesRead || 0),
    };
  }).catch(function () { return null; });
}

function commandCenterSearch(query) {
  const face = commandFace;
  if (!face.client) {
    return Promise.resolve({ sessions: [], files: [] });
  }
  const trimmed = String(query || '').trim();
  if (!trimmed) return Promise.resolve({ sessions: [], files: [] });
  const wsScope = { workspacePath: face.workspacePath };
  if (face.workspaceIdentity) wsScope.workspaceIdentity = face.workspaceIdentity;
  const listTaskArgs = [{
    kind: 'timeline',
    workspaceScopes: [wsScope],
    sortBy: 'updated',
    limit: 50,
    search: trimmed,
  }];
  const fileArgs = [{
    rootPath: face.workspacePath,
    query: trimmed,
    limit: 20,
  }];
  return Promise.all([
    face.client.call('zcode-task', 'listTaskList', listTaskArgs).catch(function () { return null; }),
    face.client.call('file', 'searchWorkspaceFiles', fileArgs).catch(function () { return null; }),
  ]).then(function (results) {
    const taskValue = results[0];
    const fileValue = results[1];
    const items = (taskValue && taskValue.items) || [];
    const sessions = items.map(function (item) {
      if (!item || typeof item !== 'object') return null;
      const id = item.sessionId || item.id || item.taskId;
      if (!id) return null;
      return {
        id: String(id),
        title: item.title || '未命名会话',
        projectName: item.projectName || null,
        updatedAt: Number(item.updatedAt || 0),
      };
    }).filter(function (row) { return !!row; });
    const fileEntries = (fileValue && Array.isArray(fileValue)) ? fileValue : [];
    const files = fileEntries.map(function (entry) {
      if (!entry || typeof entry !== 'object') return null;
      const name = entry.name;
      const path = entry.path;
      if (!name || !path) return null;
      return {
        id: String(path),
        name: String(name),
        path: String(path),
        isDirectory: entry.type === 'directory',
      };
    }).filter(function (row) { return !!row; });
    return { sessions: sessions, files: files };
  });
}

// P8：task-groups 频道使用 .strict() schema（contract.ts），严禁传 workspacePath/workspaceIdentity
function readTaskGroups() {
  const face = commandFace;
  if (!face.client) return Promise.resolve(null);
  return face.client.call('task-groups', 'read', []).then(function (value) {
    const d = value || {};
    const groups = (d.groups || []).map(function (g) {
      return { id: g.id, title: g.title, color: g.color || null };
    }).filter(function (g) { return g.id; });
    const members = (d.members || []).map(function (m) {
      return { groupId: m.groupId, taskId: m.taskId };
    }).filter(function (m) { return m.groupId && m.taskId; });
    return { groups: groups, members: members };
  }).catch(function () { return null; });
}

function saveTaskGroupColor(groupId, color) {
  const face = commandFace;
  if (!face.client) return Promise.resolve({ ok: false, text: '未连接桌面端' });
  return face.client.call('task-groups', 'save', [{ id: groupId, color: color }]).then(function () {
    return { ok: true };
  }).catch(function (err) {
    return { ok: false, text: (err && err.message) || '保存失败' };
  });
}

function pinTaskGroupToTop(groupId) {
  const face = commandFace;
  if (!face.client) return Promise.resolve({ ok: false, text: '未连接桌面端' });
  const args = [{
    node: { type: 'group', groupId: groupId },
    sourceGroupId: null,
    groupId: null,
  }];
  return face.client.call('task-groups', 'move', args).then(function () {
    return { ok: true };
  }).catch(function (err) {
    return { ok: false, text: (err && err.message) || '置顶失败' };
  });
}

function disposeCommandFace() {
  if (commandFace.unsubscribeFrames) {
    try { commandFace.unsubscribeFrames(); } catch (e) { /* 忽略 */ }
  }
  commandFace.client = null;
  commandFace.workspacePath = '';
  commandFace.workspaceIdentity = '';
  commandFace.clientId = '';
  commandFace.frameStreamKey = '';
  commandFace.unsubscribeFrames = null;
  commandFace.activeSessionId = '';
  commandFace.sessions = {};
}

/**
 * 将中继 `/api/v1/remote/device` 原始行归组为 device-model / devices.js 期望的结构：
 * 按 device_mid 聚合，在线连接收入 `onlineConnections: [{ device_sid, meta }]`。
 */
function mapRelayDeviceRows(rows) {
  const byMid = {};
  const order = [];
  (Array.isArray(rows) ? rows : []).forEach(function (row) {
    if (!row || typeof row !== 'object') return;
    const mid = row.device_mid || row.deviceMid || row.device_sid || row.deviceSid;
    if (!mid) return;
    const meta = (row.meta && typeof row.meta === 'object') ? row.meta : {};
    if (!byMid[mid]) {
      byMid[mid] = {
        deviceSid: row.device_sid || row.deviceSid || '',
        deviceMid: String(mid),
        name: meta.name || row.name || null,
        platform: meta.platform || row.platform || null,
        version: meta.version || row.version || null,
        online: false,
        onlineConnections: [],
      };
      order.push(mid);
    }
    const entry = byMid[mid];
    if (Array.isArray(row.onlineConnections) && row.onlineConnections.length) {
      row.onlineConnections.forEach(function (conn) {
        if (conn && (conn.device_sid || conn.deviceSid)) {
          entry.onlineConnections.push({
            device_sid: conn.device_sid || conn.deviceSid,
            meta: conn.meta || meta,
          });
        }
      });
    } else if (row.online === true && (row.device_sid || row.deviceSid)) {
      entry.onlineConnections.push({
        device_sid: row.device_sid || row.deviceSid,
        meta: meta,
      });
    }
    entry.online = entry.onlineConnections.length > 0;
  });
  return order.map(function (mid) { return byMid[mid]; });
}

/** store 数据源装配（LAN/中继共用——同一 RPC 面与 commandFace）。 */
function wireSources(result) {
  const client = result.client;
  const workspacePath = (result.workspace && result.workspace.path) || '';
  const workspaceIdentity = (result.workspace && result.workspace.workspaceIdentity) || '';

  commandFace.client = client;
  commandFace.workspacePath = workspacePath;
  commandFace.workspaceIdentity = workspaceIdentity;
  commandFace.clientId = result.clientId || '';

  function readSessionArgs(sessionId) {
    const req = { sessionId: sessionId, workspacePath: workspacePath, limit: 200 };
    if (workspaceIdentity) req.workspaceIdentity = workspaceIdentity;
    return [req];
  }

  store.setSource(function () { return fetchTaskRows(client); });
  chatStore.setSource(function (sessionId) {
    return client
      .call('zcode-agent', 'readSessionMessages', readSessionArgs(sessionId))
      .then(function (value) { return mapChatMessages(value, sessionId); });
  });
  filesStore.setSource(function () {
    const root = workspacePath;
    return readDirRecursiveClient(client, root, 0).then(function (tree) {
      return { tree: tree, workspacePath: root };
    });
  });
  diffStore.setSource(function (sourceId) {
    return client
      .call('git', 'getChanges', [{ workspacePath: workspacePath, sourceId: sourceId || 'unstaged' }])
      .then(function (value) { return mapGitChanges(value, sourceId || 'unstaged'); });
  });
  trajectoryStore.setSource(function (sessionId) {
    return client
      .call('zcode-agent', 'readSessionMessages', readSessionArgs(sessionId))
      .then(function (value) {
        const mapped = mapChatMessages(value, sessionId);
        return { entries: mapped.messages, taskTitle: sessionId };
      });
  });
  capabilityStore.setSource(function (kind) {
    return capability.loadCapability(client, result.workspace, kind);
  });
  if (result.mode === 'relay-v2') {
    devicesStore.setSource(function () {
      const jwt = (result.jwt || '').trim();
      if (!jwt) return Promise.reject(new Error('设备列表来自中继账号服务；当前未携带登录凭据'));
      const origin = result.httpOrigin || 'https://zcode.z.ai';
      const httpGetJson = result.httpGetJson || wxTransport.wxHttpGetJson;
      return httpGetJson(origin + '/api/v1/remote/device', jwt).then(function (response) {
        if (response.status !== 200) throw new Error('设备目录 HTTP ' + response.status);
        const json = response.body || {};
        const rows = json.data || [];
        return {
          devices: mapRelayDeviceRows(rows),
          account: null,
        };
      });
    });
  } else {
    devicesStore.setSource(function () {
      return Promise.reject(new Error('设备列表来自中继账号服务；当前为局域网直连，请用中继链接接入后查看'));
    });
  }
}

/**
 * 行级反馈（走真实 sendConversationCommandV4 信封，含 CAS baseRevision + baseLogEpoch；
 * 不再调用不存在的直发 RPC zcode-agent.setAssistantFeedback）。
 * 返回 null = 成功；非 null = 可上屏错误文案。
 */
function setAssistantFeedback(sessionId, rowId, entityId, value) {
  const face = commandFace;
  if (!face.client) return Promise.reject(new Error('未连接桌面端'));
  if (!entityId) return Promise.reject(new Error('该消息不可反馈（缺少行游标）'));
  const rpcCommand = require('./rpc-command.js');
  const subState = face.sessions[sessionId];
  const args = rpcCommand.makeSendConversationArgs({
    clientId: face.clientId,
    type: 'setAssistantFeedback',
    payload: {
      target: { rowId: rowId, entityId: entityId },
      feedback: value === null ? null : (value ? 'like' : 'dislike'),
    },
    sessionId: sessionId,
    workspacePath: face.workspacePath,
    workspaceIdentity: face.workspaceIdentity || undefined,
    baseRevision: subState ? subState.revision : 0,
    baseLogEpoch: (subState && subState.logEpoch) || '0',
  });
  return face.client
    .call('zcode-agent', 'sendConversationCommandV4', args)
    .then(function (ack) {
      const status = rpcCommand.ackStatus(ack);
      if (rpcCommand.isAuthoritativeSuccess(status)) return null;
      const reason = (ack && (ack.message || ack.reasonCode || (ack.ack && (ack.ack.message || ack.ack.reasonCode))))
        || status || '未知回执';
      return '反馈被拒 · ' + String(reason).substring(0, 120);
    })
    .catch(function (err) {
      return '反馈失败 · ' + ((err && err.message) || String(err)).substring(0, 120);
    });
}

function disconnect() {
  if (active) {
    if (typeof active.closeRelay === 'function') {
      try { active.closeRelay(); } catch (e) { /* 忽略 */ }
    } else if (active.client && typeof active.client.close === 'function') {
      try { active.client.close(); } catch (e) { /* 忽略 */ }
    }
  }
  active = null;
  disposeCommandFace();
  chatStore.setPendingInteractions([]);
  store.setSource(null);
  store.refresh();
}

function mapTaskRows(value) {
  const items = (value && value.items) || [];
  return items
    .map(function (item) {
      if (!item || typeof item !== 'object') return null;
      const id = item.sessionId || item.id;
      if (!id) return null;
      let projectName = item.projectName || null;
      if (!projectName && item.workspacePath) {
        const segments = String(item.workspacePath).split('/').filter(Boolean);
        projectName = segments.length ? segments[segments.length - 1] : null;
      }
      let lightId = null;
      let lightKind = null;
      let lightDeadline = null;
      let lightVisibleAt = null;
      let lightSnoozedAt = null;
      const light = (item.pendingInteraction && typeof item.pendingInteraction === 'object')
        ? item.pendingInteraction : null;
      if (light && light.interactionId) {
        lightId = String(light.interactionId);
        lightKind = String(light.kind || 'permission');
        const auto = (light.autoResolution && typeof light.autoResolution === 'object')
          ? light.autoResolution : null;
        if (auto) {
          lightDeadline = Number(auto.deadlineAt) || null;
          lightVisibleAt = Number(auto.visibleAt) || null;
          lightSnoozedAt = Number(auto.snoozedAt) || null;
        }
      }
      const pendingCount = Number(item.pendingApprovalCount) || (lightId ? 1 : 0);
      return {
        id: String(id),
        title: item.title || '未命名会话',
        summary: item.summary || item.preview || '',
        status: item.status || 'idle',
        updatedAt: Number(item.updatedAt || 0),
        isPinned: item.pinned === true || item.isPinned === true,
        unread: item.unread === true || item.unreadCount > 0,
        projectName: projectName,
        groupId: item.groupId || null,
        groupName: item.groupName || item.groupTitle || item.groupId || null,
        workflowActivity: item.workflowActivity || null,
        pendingApprovalCount: pendingCount,
        pendingInteractionId: lightId,
        pendingInteractionKind: lightKind,
        pendingInteractionDeadline: lightDeadline,
        pendingInteractionVisibleAt: lightVisibleAt,
        pendingInteractionSnoozedAt: lightSnoozedAt,
        isCron: !!(item.cronAutomationId || item.automationId),
        isOffPeak: !!item.offPeakTaskId,
        worktreeRoot: item.worktreeRoot || item.worktree_root || null,
        serverDisplayName: item.serverDisplayName || null,
      };
    })
    .filter(function (row) { return row !== null; });
}

function readDirRecursiveClient(client, dirPath, depth) {
  if (depth > 3) return Promise.resolve([]);
  return client
    .call('file', 'readdir', [{ path: dirPath }])
    .then(function (value) {
      const entries = (value && (value.entries || value)) || [];
      if (!Array.isArray(entries)) return [];
      return Promise.all(
        entries.map(function (entry) {
          if (!entry || typeof entry !== 'object') return null;
          const name = entry.name || entry.fileName || '';
          if (!name) return null;
          const entryPath = entry.path || dirPath + '/' + name;
          const isDirectory = entry.isDirectory === true || entry.directory === true
            || entry.kind === 'directory';
          const node = {
            id: entryPath,
            name: name,
            path: entryPath,
            isDirectory: isDirectory,
            size: entry.size == null ? null : Number(entry.size),
            children: null,
          };
          if (!isDirectory) return node;
          return readDirRecursiveClient(client, entryPath, depth + 1)
            .then(function (children) { node.children = children; return node; });
        }),
      ).then(function (nodes) { return nodes.filter(function (n) { return n !== null; }); });
    });
}

/**
 * readSessionMessages → 渲染消息列表：
 * 同一条消息可能同时包含 reasoning + tool_use + text，逐类输出不再提前 return 吞掉助手正文。
 */
function mapChatMessages(value, sessionId) {
  const messages = [];
  (Array.isArray(value) ? value : []).forEach(function (msg, idx) {
    if (!msg || typeof msg !== 'object' || !Array.isArray(msg.parts)) return;
    const role = msg.info && msg.info.role === 'user' ? 'user' : 'agent';
    const baseId = (msg.info && msg.info.id) ? String(msg.info.id) : ('msg-' + idx);
    const entityId = (msg.info && msg.info.entityId) ? String(msg.info.entityId) : null;
    const timestamp = Number((msg.info && (msg.info.timestamp || msg.info.createdAt)) || 0);
    const thinkingParts = [];
    const toolParts = [];
    const textParts = [];
    msg.parts.forEach(function (part) {
      if (!part || typeof part !== 'object') return;
      if (part.type === 'reasoning' && part.text) {
        thinkingParts.push(part.text);
      } else if (part.type === 'tool_use' || part.type === 'tool') {
        toolParts.push(part.name || part.toolName || '工具调用');
      } else if (part.type === 'text' && part.text) {
        textParts.push(part.text);
      }
    });
    if (thinkingParts.length) {
      messages.push({
        id: baseId + '-thinking',
        role: role,
        kind: 'thinking',
        text: thinkingParts.join('\n\n'),
        timestamp: timestamp,
      });
    }
    toolParts.forEach(function (toolName, tIdx) {
      messages.push({
        id: baseId + '-tool-' + tIdx,
        role: role,
        kind: 'tool',
        toolName: toolName,
        text: toolName,
        timestamp: timestamp,
      });
    });
    if (textParts.length) {
      messages.push({
        id: baseId,
        entityId: entityId,
        role: role,
        kind: 'text',
        text: textParts.join('\n\n'),
        timestamp: timestamp,
      });
    }
  });
  return { title: sessionId, messages: messages };
}

function mapGitChanges(value, segment) {
  const items = (value && (value.changes || value.files || value)) || [];
  if (!Array.isArray(items)) return [];
  return items
    .map(function (item) {
      if (!item || typeof item !== 'object') return null;
      const path = item.path || item.filePath || item.file;
      if (!path) return null;
      const added = item.added != null ? Number(item.added)
        : (item.additions != null ? Number(item.additions) : null);
      const removed = item.removed != null ? Number(item.removed)
        : (item.deletions != null ? Number(item.deletions) : null);
      return {
        path: String(path),
        status: item.status || item.state || 'modified',
        added: added,
        removed: removed,
        additions: added,
        deletions: removed,
        segment: segment === 'staged' || segment === 'session' ? segment : 'unstaged',
      };
    })
    .filter(function (row) { return row !== null; });
}

function fetchTaskRows(client) {
  const legacy = function () {
    return client
      .call('zcode-task', 'listTaskList', [{ scope: 'all' }])
      .then(function (value) { return mapTaskRows(value); });
  };
  return client
    .call('zcode-task', 'listTaskList', [{ kind: 'timeline', workspaceScopes: 'host', sortBy: 'updated' }])
    .then(function (value) {
      const items = (value && value.items) || [];
      if (!items.length) return legacy();
      return mapTaskRows(value);
    })
    .catch(function () { return legacy(); });
}

module.exports = {
  connectDesktop: connectDesktop,
  connectRelayDesktop: connectRelayDesktop,
  getRelayJwt: getRelayJwt,
  setAssistantFeedback: setAssistantFeedback,
  mapChatMessages: mapChatMessages,
  mapGitChanges: mapGitChanges,
  mapRelayDeviceRows: mapRelayDeviceRows,
  handleConversationFrame: handleConversationFrame,
  shouldDropStaleSnapshot: shouldDropStaleSnapshot,
  disconnect: disconnect,
  getState: getState,
  lastAddress: lastAddress,
  mapTaskRows: mapTaskRows,
  subscribeConversation: subscribeConversation,
  subscribeConversationSilent: subscribeConversationSilent,
  subscribePendingInteractions: subscribePendingInteractions,
  getCachedPendingInteractions: getCachedPendingInteractions,
  resyncSession: resyncConversation,
  resolveInteraction: resolveInteraction,
  snoozeInteractionAutoResolution: snoozeInteractionAutoResolution,
  commandCenterSearch: commandCenterSearch,
  searchWorkspaceFiles: searchWorkspaceFiles,
  readFileText: readFileText,
  listSavedWorkflows: listSavedWorkflows,
  listSkills: listSkills,
  readTaskGroups: readTaskGroups,
  workflowRunsFor: workflowRunsFor,
  savedWorkflowForRun: savedWorkflowForRun,
  saveWorkflowRun: saveWorkflowRun,
  createSession: createSession,
  rerunWorkflow: rerunWorkflow,
  saveTaskGroupColor: saveTaskGroupColor,
  pinTaskGroupToTop: pinTaskGroupToTop,
  disposeCommandFace: disposeCommandFace,
  _commandFaceForTest: commandFace,
};
