// 朱批小程序 —— sendConversationCommandV4 信封构造与 ACK 判定（纯函数，可单测）。
//
// 取证出处（协议接口文档 §7.1【实证】+ iOS/Android ConversationCommandFactory 同构）：
//   args = [ { workspacePath, workspaceIdentity?, envelope: {
//              commandId, clientId, type, payload, issuedAt, sessionId,
//              baseRevision?, baseLogEpoch? } } ]

var AckStatuses = ['accepted', 'rejected', 'stale', 'duplicate', 'noop', 'failed'];

function makeCommandId(random) {
  var rand = random || Math.random;
  var chars = 'abcdefghijklmnopqrstuvwxyz0123456789';
  var out = '';
  for (var i = 0; i < 16; i++) {
    out += chars.charAt(Math.floor(rand() * chars.length));
  }
  return 'cmd-' + out;
}

/**
 * 构造 sendConversationCommandV4 位置参数（rpc-client args = [obj]）。
 * @param {Object} opts {clientId, type, payload, sessionId, workspacePath,
 *   workspaceIdentity?, baseRevision?, baseLogEpoch?, issuedAtMs?, commandId?}
 */
function makeSendConversationArgs(opts) {
  var commandId = opts.commandId || makeCommandId();
  var issuedAt = typeof opts.issuedAtMs === 'number'
    ? Math.floor(opts.issuedAtMs)
    : Date.now();
  var envelope = {
    commandId: commandId,
    clientId: opts.clientId,
    type: opts.type,
    payload: opts.payload,
    issuedAt: issuedAt,
    // A1'：sessionId 键恒在场（createSession 传 null）
    sessionId: opts.sessionId === undefined ? null : opts.sessionId,
  };
  if (typeof opts.baseRevision === 'number') {
    envelope.baseRevision = opts.baseRevision;
  }
  if (typeof opts.baseLogEpoch === 'string' && opts.baseLogEpoch) {
    envelope.baseLogEpoch = opts.baseLogEpoch;
  }
  var arg = { workspacePath: opts.workspacePath, envelope: envelope };
  if (opts.workspaceIdentity) {
    arg.workspaceIdentity = opts.workspaceIdentity;
  }
  return [arg];
}

/** ACK 状态宽容提取：顶层 {status} 或中继桥 {ack:{status}} 双形态。 */
function ackStatus(ackValue) {
  if (!ackValue || typeof ackValue !== 'object') return null;
  if (typeof ackValue.status === 'string') return ackValue.status;
  if (ackValue.ack && typeof ackValue.ack.status === 'string') return ackValue.ack.status;
  return null;
}

/** ACK result 宽容提取（createSession 返回 {type:'createSession', sessionId} 等）。 */
function ackResult(ackValue) {
  if (!ackValue || typeof ackValue !== 'object') return null;
  if (ackValue.result && typeof ackValue.result === 'object') return ackValue.result;
  if (ackValue.ack && ackValue.ack.result && typeof ackValue.ack.result === 'object') {
    return ackValue.ack.result;
  }
  return null;
}

function isFailureStatus(status) {
  if (!status) return false;
  if (AckStatuses.indexOf(status) < 0) return false;
  return status !== 'accepted' && status !== 'duplicate' && status !== 'noop';
}

function isAuthoritativeSuccess(status) {
  if (!status) return false;
  if (AckStatuses.indexOf(status) < 0) return false;
  return !isFailureStatus(status);
}

module.exports = {
  AckStatuses: AckStatuses,
  makeCommandId: makeCommandId,
  makeSendConversationArgs: makeSendConversationArgs,
  ackStatus: ackStatus,
  ackResult: ackResult,
  isFailureStatus: isFailureStatus,
  isAuthoritativeSuccess: isAuthoritativeSuccess,
};
