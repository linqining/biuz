// 移动端边界（产品边界 + API 层纵深防御）——与 iOS ReadOnlyGate.swift /
// Android ReadOnlyGate.kt 逐条同构（含 S5 2026-12-18 收紧项）。
//
// 产品边界：手机可发命令由桌面代执行；手机不直写桌面文件（file 频道默认拒绝 + 读白名单；
// sendConversationCommandV4 拦截 applyFileRewind；拦截直写 ~/.zcode/AGENTS.md 的
// saveUserInstructions 与覆盖工作区的 git-checkpoint.restoreBetweenCheckpoints 等）。

const DIRECT_WRITE_CONVERSATION_TYPES = new Set([
  'applyFileRewind',
]);

const FIRST_INPUT_DEPENDENT_TYPES = new Set([
  'createSession',
  'createSelectionSideSession',
]);

const DIRECT_WRITE_TASK_COMMANDS = new Set([
  'setMode',
  'setConfigOption',
  'setModel',
  'setAutomationSessionConfig',
  'restartWorkspaceProcess',
]);

const FILE_READ_COMMANDS = new Set([
  'readdir',
  'readTextFile',
  'stat',
  'searchWorkspaceFiles',
  'readBinaryPreview',
  'readMediaPreview',
]);

const ZCODE_AGENT_DIRECT_WRITE_COMMANDS = new Set([
  'setModel',
  'setThoughtLevel',
  'setMode',
  'writeWorkspaceFile',
  'saveFile',
  'writeFile',
  'applyEdits',
  'respondSessionRuntimePreferences',
  'grantWorkspaceHookTrust',
  'generateWorkspaceText',
  'testModelConnectivity',
  'addPluginMarketplace',
  'removePluginMarketplace',
  'updatePluginMarketplace',
  'cancelPluginOperation',
  'updatePlugin',
  'restoreBuiltinPlugin',
  'configurePlugin',
  'resetPluginConfig',
  'validatePlugin',
  'setPluginEnabled',
  'updateSavedWorkflowMeta',
  'deleteSavedWorkflow',
  'moveSavedWorkflow',
  'createAutomation',
  'updateAutomation',
  'deleteAutomation',
  'setAutomationEnabled',
  'restartAutomation',
  'runAutomationNow',
  'deleteAutomationRun',
]);

const CHANNEL_DIRECT_WRITE_COMMANDS = {
  terminal: new Set(['create', 'write', 'resize', 'dispose']),
  setting: new Set(['updateDataBaseDir', 'saveUserInstructions']),
  settingService: new Set(['updateDataBaseDir', 'saveUserInstructions']),
  'onboarding-record': new Set([
    'appendRecord',
    'dismissOnboarding',
    'claimAnonymousRecord',
    'syncSettingsFromRecord',
    'updateRecordPreferences',
    'clearRecords',
  ]),
  'settings-sync': new Set([
    'copyClaudeAgentsFileToZcodeAgentsFile',
    'importSelected',
    'markFirstRunPromptHandled',
  ]),
  'git-checkpoint': new Set(['deleteCheckpoint', 'restoreBetweenCheckpoints']),
  credential: new Set(['save', 'delete']),
  oauth: new Set([
    'startOAuth',
    'startOAuthWithPolling',
    'handleCallback',
    'refreshToken',
    'logout',
    'logoutAll',
    'cancelPending',
  ]),
  'conversation-share': new Set(['publish', 'importShare']),
  'coding-plan-subscription': new Set([
    'createSign',
    'updateSign',
    'bindStripeCard',
    'unbindStripeCard',
    'payStripe',
    'createPaypalSetupToken',
    'subscribePaypal',
    'calculateEnterpriseOrder',
    'createEnterpriseOrder',
    'cancelEnterpriseOrder',
    'continueEnterpriseOrderPayment',
  ]),
  'off-peak-task': new Set([
    'createTask',
    'cancelTask',
    'pauseTask',
    'continueTask',
    'deleteTask',
    'deleteHistory',
    'updateTask',
  ]),
  'window-controller': new Set(['mutateTask']),
  bots: new Set([
    'beginFeishuRegistration',
    'pollFeishuRegistration',
    'beginWeixinRegistration',
    'pollWeixinRegistration',
    'saveConfig',
    'handleInboundMessage',
    'handleProviderCallback',
    'handleProviderCallbackResponse',
  ]),
  skills: new Set(['setEnabled', 'copyToCommon', 'removeFromCommon', 'deleteSkill']),
  'skill-sync': new Set(['importSkillsArchive']),
  // listWorkspaceMcpServerStatuses 放行只读；写面维持拦截
  'mcp-sync': new Set(['saveMcpToUserDirectory', 'importMcpServers']),
  'plugin-sync': new Set(['importPluginsArchive', 'importMarketplaceSourceArchive']),
  plugins: new Set([
    'addMarketplace',
    'removeMarketplace',
    'updateMarketplace',
    'installPlugin',
    'uninstallPlugin',
    'setPluginEnabled',
  ]),
  'plugin-management': new Set([
    'addPluginMarketplace',
    'removePluginMarketplace',
    'updatePluginMarketplace',
    'installPlugin',
    'cancelPluginOperation',
    'uninstallPlugin',
    'updatePlugin',
    'restoreBuiltinPlugin',
    'configurePlugin',
    'resetPluginConfig',
    'validatePlugin',
    'setPluginEnabled',
  ]),
  commands: new Set(['writeCommandFile', 'updateCommandFile', 'deleteCommandFile', 'setCommandEnabled']),
  hooks: new Set(['grantWorkspaceHookTrust']),
  feedback: new Set([
    'create',
    'cancelCreate',
    'comment',
    'uploadAttachment',
    'uploadAttachmentWithProgress',
    'cancelUpload',
    'uploadAttachmentData',
    'attachLogsFromExport',
    'prepareCompactLogArchive',
    'cleanupPreparedLogArchive',
    'revealLogArchive',
  ]),
  'provider-settings': new Set([
    'createPersonalProvider',
    'savePersonalProviderOverlay',
    'deletePersonalProvider',
    'reorderPersonalProviders',
    'reorderPersonalModels',
    'addPersonalModel',
    'renamePersonalModel',
    'deletePersonalModel',
    'savePersonalModelDraft',
    'setPersonalModelEnabled',
    'testModelConnectivity',
  ]),
  'provider-provisioning-target': new Set(['apply']),
};

function unwrapArgObject(arg) {
  if (Array.isArray(arg)) {
    return arg.length > 0 && arg[0] && typeof arg[0] === 'object' ? arg[0] : {};
  }
  return arg && typeof arg === 'object' ? arg : {};
}

function inspectConversationCommand(arg) {
  const dict = unwrapArgObject(arg);
  const envelope = dict.envelope && typeof dict.envelope === 'object' ? dict.envelope : dict;
  const type = String(envelope.type || dict.type || '');
  const payload = envelope.payload !== undefined ? envelope.payload : dict.payload;
  if (DIRECT_WRITE_CONVERSATION_TYPES.has(type)) {
    return {
      classification: 'directWrite',
      isBlocked: true,
      reason: 'sendConversationCommandV4→' + type + '（文件回退直写）',
    };
  }
  if (FIRST_INPUT_DEPENDENT_TYPES.has(type)) {
    const hasFirstInput = !!(payload && typeof payload === 'object' && payload.firstInput != null);
    return {
      classification: hasFirstInput ? 'command' : 'session',
      isBlocked: false,
      reason: null,
    };
  }
  return { classification: 'command', isBlocked: false, reason: null };
}

/**
 * 对一次 RPC 出口做边界判定。
 * @returns {{ classification: 'readOnly'|'session'|'command'|'directWrite', isBlocked: boolean, reason: string|null }}
 */
function inspect(channel, command, arg) {
  if (channel === 'zcode-agent') {
    if (command === 'sendConversationCommandV4') {
      return inspectConversationCommand(arg);
    }
    if (ZCODE_AGENT_DIRECT_WRITE_COMMANDS.has(command)) {
      return {
        classification: 'directWrite',
        isBlocked: true,
        reason: 'zcode-agent.' + command + ' 为直写/配置写面',
      };
    }
    return { classification: 'readOnly', isBlocked: false, reason: null };
  }
  if (channel === 'zcode-task') {
    if (DIRECT_WRITE_TASK_COMMANDS.has(command)) {
      return {
        classification: 'directWrite',
        isBlocked: true,
        reason: 'zcode-task.' + command + ' 为桌面配置写面',
      };
    }
    return { classification: 'readOnly', isBlocked: false, reason: null };
  }
  if (channel === 'git') {
    return { classification: 'readOnly', isBlocked: false, reason: null };
  }
  if (channel === 'file') {
    if (FILE_READ_COMMANDS.has(command)) {
      return { classification: 'readOnly', isBlocked: false, reason: null };
    }
    return {
      classification: 'directWrite',
      isBlocked: true,
      reason: 'file.' + command + ' 不在移动端读白名单（文件直写类不接）',
    };
  }
  const blacklist = CHANNEL_DIRECT_WRITE_COMMANDS[channel];
  if (blacklist && blacklist.has(command)) {
    return {
      classification: 'directWrite',
      isBlocked: true,
      reason: channel + '.' + command + ' 为直写/配置写面',
    };
  }
  return { classification: 'readOnly', isBlocked: false, reason: null };
}

module.exports = {
  inspect: inspect,
  FILE_READ_COMMANDS: FILE_READ_COMMANDS,
};
