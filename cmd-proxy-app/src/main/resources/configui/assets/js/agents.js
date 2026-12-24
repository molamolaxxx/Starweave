var remoteWorkDirMessage='远程星核的工作目录由 SDK 配置，请在远程应用中修改后重新注册。';
var robotModelRequestSequence=0,robotModelCatalog=[],robotModelCatalogLoading=false;
var robotMemoryModelAutoSelect=false,robotMemoryModelAutoValue='';
function openRobotDialog(idx,mode){
resetWorkDirCheck();
robotDialogMode=mode==='copy'?'copy':(idx>=0?'edit':'add');robotDialogSourceIndex=idx;editIdx=robotDialogMode==='edit'?idx:-1;
robotMemoryModelAutoSelect=robotDialogMode==='add';robotMemoryModelAutoValue='';
var r=idx>=0?JSON.parse(JSON.stringify(config.robots[idx])):{name:'',signature:'',workDir:'',agentProvider:'JAVA_PI_ACP',avatar:'',enabled:true,abilityAutoRefresh:true,onlySubAgent:false,onlyTeamMember:false,sharedWithInstanceIds:[],scheduleEnabled:true,observationEnabled:true,autoSleep:{enabled:true,idleMinutes:30},autoNewSession:{enabled:false,checkIntervalMinutes:360,idleMinutes:180},memory:{readEnabled:true,writeEnabled:true,scope:'workspace',executionMode:'model',extractIntervalTurns:5,capacity:2000,recallPolicyVersion:2,recallLimit:20,recallTokenBudget:2000,dynamicRecallEnabled:true,subClientTimeout:120,dreamEnabled:true,dreamMinHours:24,dreamMinSessions:5},subAgents:[],contacts:[]};
if(r.agentProvider==='REMOTE_STARCORE_ACP'&&robotDialogMode==='copy'){showSnackbar('远程星核请使用新的 name 从 SDK 注册');return}
if(robotDialogMode==='copy')r.name=nextRobotCopyName(r.name);
// Preserve the existing ACP agent's effective policy only when editing it in place.
var inheritCodexAccess=robotDialogMode==='edit'&&r.agentProvider==='CODEX_ACP'&&!r.permissionPolicy;
if(!r.memory)r.memory={readEnabled:true,writeEnabled:true,scope:'workspace',executionMode:'model',extractIntervalTurns:5,capacity:2000,recallPolicyVersion:2,recallLimit:20,recallTokenBudget:2000,dynamicRecallEnabled:true,subClientTimeout:120,dreamEnabled:true,dreamMinHours:24,dreamMinSessions:5};if(r.memory.enabled!==undefined&&r.memory.readEnabled===undefined){r.memory.readEnabled=r.memory.enabled;r.memory.writeEnabled=r.memory.enabled;delete r.memory.enabled;}
if(!r.autoNewSession)r.autoNewSession={enabled:false,checkIntervalMinutes:360,idleMinutes:180};
if(!r.autoSleep)r.autoSleep={enabled:false,idleMinutes:30};
dlgSubAgents=r.subAgents?r.subAgents.slice():[];
dlgContacts=(r.contacts||[]).filter(function(c){return !c.isRemote&&!c.remote&&!c.chatterId});
dlgSharedInstanceIds=Array.from(new Set((r.sharedWithInstanceIds||[]).map(function(v){return String(v).trim()}).filter(Boolean)));
document.getElementById('dlgTitle').textContent=robotDialogMode==='copy'?'复制智能体':(robotDialogMode==='edit'?'编辑智能体':'添加智能体');
document.getElementById('robotDialogSubmit').innerHTML=robotDialogMode==='copy'?'<span class="material-icons">content_copy</span>复制智能体':'<span class="material-icons">save</span>保存智能体';
var m=r.memory;
var pi=r.embeddedPi||{baseUrl:'https://api.deepseek.com',apiKey:'',contextWindow:1000000,maxTokens:64000};
var basicTab='<section class="robot-tab-panel active" data-robot-panel="basic" role="tabpanel"><div class="section-title">基本信息</div>'+
'<div class="field-group"><label>名称 *</label><input type="text" id="dName" value="'+esc(r.name)+'"></div>'+
'<div class="field-group"><label>签名描述</label><input type="text" id="dSig" value="'+esc(r.signature||'')+'"></div>'+
'<div class="field-group work-dir-field"><div class="field-row"><div class="field-group"><label for="dWorkDir">工作目录 *</label><input type="text" id="dWorkDir" value="'+esc(r.workDir)+'" aria-describedby="workDirFeedback" oninput="resetWorkDirCheck()" onblur="checkWorkDir()" onchange="loadRobotModels(false)"></div><button type="button" class="btn btn-secondary btn-sm work-dir-picker" onclick="openDirPicker(\'dWorkDir\',\'选择工作目录\')" title="选择工作目录" aria-label="选择工作目录"><span class="material-icons">folder_open</span></button></div><div id="workDirFeedback" class="dir-feedback" role="status" aria-live="polite" hidden></div></div>'+
'<div class="field-group"><label>头像 URL</label><input type="text" id="dAvatar" value="'+esc(r.avatar||'')+'"></div></section>';
var agentTab='<section class="robot-tab-panel" data-robot-panel="agent" role="tabpanel"><div class="section-title">运行设置</div>'+
'<div class="field-group"><label>运行引擎</label><select id="dProvider" onchange="onProviderChange()">'+(r.agentProvider==='REMOTE_STARCORE_ACP'?'<option value="REMOTE_STARCORE_ACP" selected>远程引擎 · 星核</option>':'')+'<option value="JAVA_PI_ACP"'+(r.agentProvider==='JAVA_PI_ACP'?' selected':'')+'>内嵌引擎 · 星核</option><option value="KIRO_CLI"'+(r.agentProvider==='KIRO_CLI'||!r.agentProvider?' selected':'')+'>Kiro CLI</option><option value="OPENCODE"'+(r.agentProvider==='OPENCODE'?' selected':'')+'>OpenCode</option><option value="CLAUDE_AGENT_ACP"'+(r.agentProvider==='CLAUDE_AGENT_ACP'?' selected':'')+'>Claude Agent · ACP</option><option value="CODEX"'+(r.agentProvider==='CODEX'?' selected':'')+'>Codex</option><option value="CODEX_ACP"'+(r.agentProvider==='CODEX_ACP'?' selected':'')+'>Codex · ACP</option><option value="DEEPSEEK_HARNESS_ACP"'+(r.agentProvider==='DEEPSEEK_HARNESS_ACP'?' selected':'')+'>DeepSeek Harness · ACP · 实验性</option></select></div>'+
'<div id="kiroEngineGroup" class="field-group" style="'+(!r.agentProvider||r.agentProvider==='KIRO_CLI'?'':'display:none')+'"><label for="dKiroAgentEngine">Kiro ACP 引擎</label><select id="dKiroAgentEngine" onchange="loadRobotModels(false)"><option value="">跟随 Kiro CLI 设置</option><option value="v2"'+(r.kiroAgentEngine==='v2'?' selected':'')+'>V2</option><option value="v3"'+(r.kiroAgentEngine==='v3'?' selected':'')+'>V3</option></select></div>'+
'<div id="providerVersionGroup" style="'+(isNpmProvider(r.agentProvider)?'':'display:none')+'"><div class="field-row"><div class="field-group"><label id="providerVersionLabel">'+(r.agentProvider==='CODEX'?'Codex CLI 版本':'引擎版本')+'</label><select id="dProviderVersion" onchange="loadRobotModels(false)">'+providerVersionOptions(r)+'</select><div style="color:#757575;font-size:12px;margin-top:6px" id="providerVersionHint">自动更新至最新版本，下次启动智能体时生效。</div></div><button type="button" class="btn btn-secondary btn-sm" id="providerInstallBtn" onclick="installSelectedProviderVersion()" style="margin-bottom:18px"><span class="material-icons">system_update_alt</span>安装 / 更新</button></div><div id="providerInstallStatus" style="display:none;margin:-6px 0 16px"><div style="height:7px;background:#e5e7eb;border-radius:5px;overflow:hidden"><div id="providerInstallBar" style="height:100%;width:0;background:#625bd8;transition:width .25s"></div></div><div id="providerInstallMessage" style="font-size:12px;color:#647084;margin-top:6px"></div></div></div>'+
'<div class="grid-2"><div class="field-group"><label>模型 (可选)</label><div class="model-picker-row"><div class="model-combobox" id="dModelCombobox"><input type="text" id="dModel" value="'+esc(r.model||'')+'" placeholder="留空使用默认模型" role="combobox" aria-autocomplete="list" aria-expanded="false" aria-controls="dModelMenu" autocomplete="off" onfocus="openRobotModelMenu(\'dModel\')" onclick="openRobotModelMenu(\'dModel\')" oninput="filterRobotModelMenu(\'dModel\')" onkeydown="handleRobotModelKeydown(\'dModel\',event)"><button type="button" class="model-combobox-toggle" onclick="toggleRobotModelMenu(\'dModel\',event)" title="展开模型列表" aria-label="展开模型列表" tabindex="-1"><span class="material-icons" aria-hidden="true">arrow_drop_down</span></button><div class="model-options" id="dModelMenu" role="listbox"></div></div><button type="button" class="btn btn-secondary btn-sm model-refresh-button" id="modelRefreshBtn" onclick="loadRobotModels(true)" title="刷新模型列表" aria-label="刷新模型列表"><span class="material-icons" aria-hidden="true">refresh</span></button></div><div style="color:#757575;font-size:12px;margin-top:6px" id="modelCatalogHint">正在读取模型列表...</div></div><div class="field-group" id="apiKeyGroup" style="'+(((r.agentProvider==='CODEX_ACP'||r.agentProvider==='CODEX')||r.agentProvider==='DEEPSEEK_HARNESS_ACP')?'':'display:none')+'"><label id="apiKeyLabel">'+(r.agentProvider==='DEEPSEEK_HARNESS_ACP'?'DeepSeek API Key':'OpenAI API Key')+'</label><input type="password" id="dApiKey" value="'+esc(r.apiKey||'')+'" placeholder="API Key" onchange="loadRobotModels(false)"></div></div>'+
'<div class="field-row" id="codexHomeGroup" style="'+((r.agentProvider==='CODEX_ACP'||r.agentProvider==='CODEX')?'':'display:none')+'"><div class="field-group"><label>Codex Home (可选)</label><input type="text" id="dCodexHome" value="'+esc(r.codexHome||'')+'" placeholder="留空使用 CODEX_HOME 或 ~/.codex" onchange="loadRobotModels(false)"></div><button class="btn btn-secondary btn-sm" onclick="openDirPicker(\'dCodexHome\',\'选择 Codex Home\')" style="margin-bottom:16px"><span class="material-icons">folder_open</span></button></div>'+
'<div class="field-row" id="codexNativeGroup" style="'+(r.agentProvider==='CODEX'?'':'display:none')+'"><div class="field-group"><label>Codex 权限策略</label><select id="dCodexPolicy"><option value="REJECT">工作区写入，拒绝审批请求（含 MCP）</option><option value="ALLOW_ONCE"'+(r.permissionPolicy==='ALLOW_ONCE'?' selected':'')+'>工作区写入，自动批准单次请求</option><option value="ALLOW_ALWAYS"'+(inheritCodexAccess||r.permissionPolicy==='ALLOW_ALWAYS'?' selected':'')+'>完全访问（高风险）</option></select><div id="codexNativeStatus" style="font-size:12px;margin-top:6px"></div></div><button type="button" class="btn btn-secondary btn-sm" onclick="testNativeCodex(this)">测试 CLI 连接</button></div>'+
'<div id="dshConfigGroup" style="'+(r.agentProvider==='DEEPSEEK_HARNESS_ACP'?'':'display:none')+'"><div class="grid-2"><div class="field-group"><label>运行模式</label><select id="dDshAgentPreset">'+dshPresetOptions(r.dshAgentPreset)+'</select></div><div class="field-group"><label>权限策略</label><select id="dPermissionPolicy"><option value="REJECT"'+((r.permissionPolicy||'REJECT')==='REJECT'?' selected':'')+'>拒绝越界（推荐）</option><option value="ALLOW_ONCE"'+(r.permissionPolicy==='ALLOW_ONCE'?' selected':'')+'>仅本次允许</option><option value="ALLOW_ALWAYS"'+(r.permissionPolicy==='ALLOW_ALWAYS'?' selected':'')+'>始终允许（高风险）</option></select></div></div><div class="field-group"><label>DeepSeek API Endpoint (可选)</label><input type="text" id="dDeepSeekBaseUrl" value="'+esc(r.deepSeekBaseUrl||'')+'" placeholder="留空使用官方端点" onchange="loadRobotModels(false)"></div><div class="field-row"><div class="field-group"><label>DSH Home (可选)</label><input type="text" id="dDshHome" value="'+esc(r.dshHome||'')+'" placeholder="留空时按智能体隔离到 CMD_PROXY_HOME/dsh" onchange="loadRobotModels(false)"></div><button class="btn btn-secondary btn-sm" onclick="openDirPicker(\'dDshHome\',\'选择 DSH Home\')" style="margin-bottom:16px"><span class="material-icons">folder_open</span></button></div><div class="field-group"><label>已加载 Profile Bundles（只读）</label><div class="chip-list">'+dshBundleView(r)+'</div></div><div style="color:#757575;font-size:12px;margin-bottom:12px">需要 Node.js 22+，默认仅允许写入工作区，不支持图片输入。</div></div>'+
'<div id="embeddedPiGroup" style="'+(isPiProvider(r.agentProvider)?'':'display:none')+'"><div class="field-group"><label>API 地址 *</label><input type="url" id="dPiBaseUrl" value="'+esc(pi.baseUrl||'https://api.deepseek.com')+'" placeholder="https://example.com/v1" onchange="loadRobotModels(false)"></div><div class="field-group"><label>API Key *</label><input type="password" id="dPiApiKey" value="'+esc(pi.apiKey||'')+'" autocomplete="new-password" onchange="loadRobotModels(false)"></div><details><summary>高级设置</summary><div class="grid-2" style="margin-top:12px"><div class="field-group"><label>上下文窗口（Token）</label><input type="number" id="dPiContext" min="1024" step="1" value="'+esc(String(pi.contextWindow==null?1000000:pi.contextWindow))+'"></div><div class="field-group"><label>最大输出（Token）</label><input type="number" id="dPiMaxTokens" min="1" step="1" value="'+esc(String(pi.maxTokens==null?64000:pi.maxTokens))+'"></div></div></details></div>'+
'<div class="section-title">网络代理（可选）</div>'+
'<div class="toggle-row"><div><div class="toggle-label">启用代理</div></div><label class="switch"><input type="checkbox" id="dProxyEnabled"'+(r.proxyEnabled?' checked':'')+' onchange="toggleProxyPanel()"><span class="slider"></span></label></div>'+
'<div style="'+(r.proxyEnabled?'':'display:none')+'" id="proxyPanel"><div class="grid-2"><div class="field-group"><label>http_proxy</label><input type="text" id="dHttpProxy" value="'+esc(r.httpProxy||'')+'" placeholder="例: 代理服务器IP:22222"></div><div class="field-group"><label>no_proxy</label><input type="text" id="dNoProxy" value="'+esc(r.noProxy||'')+'" placeholder="例: localhost,127.0.0.1"></div></div></div></section>';
var featuresTab='<section class="robot-tab-panel" data-robot-panel="features" role="tabpanel"><div class="section-title">能力与角色</div>'+
// 「启用该智能体」开关已移至卡片列表页，此处不再展示
'<div class="toggle-row"><div><div class="toggle-label">自动更新能力说明</div></div><label class="switch"><input type="checkbox" id="dAbility"'+(r.abilityAutoRefresh!==false?' checked':'')+'><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">仅作为子智能体</div></div><label class="switch"><input type="checkbox" id="dOnlySub"'+(r.onlySubAgent?' checked':'')+' onchange="toggleExclusiveRobotRole(\'sub\')"><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">仅作为团队成员</div><div style="color:#757575;font-size:12px">不单独运行，仅在 Fast Team 中作为成员使用</div></div><label class="switch"><input type="checkbox" id="dOnlyTeam"'+(r.onlyTeamMember?' checked':'')+' onchange="toggleExclusiveRobotRole(\'team\')"><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">定时任务</div></div><label class="switch"><input type="checkbox" id="dSchedule"'+(r.scheduleEnabled?' checked':'')+'><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">开启观测能力</div></div><label class="switch"><input type="checkbox" id="dObservation"'+(r.observationEnabled?' checked':'')+'><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">自动睡眠</div><div style="color:#757575;font-size:12px">空闲后释放运行进程，收到请求时自动唤醒</div></div><label class="switch"><input type="checkbox" id="dAutoSleep"'+(r.autoSleep.enabled?' checked':'')+' onchange="toggleAutoSleepPanel()"><span class="slider"></span></label></div>'+
'<div class="grid-2" id="dAutoSleepPanel" style="'+(r.autoSleep.enabled?'':'display:none')+'"><div class="field-group"><label>空闲阈值（分钟）</label><input type="number" id="dAutoSleepIdle" min="1" value="'+(r.autoSleep.idleMinutes||30)+'"></div></div>'+
'<div class="toggle-row"><div><div class="toggle-label">自动开启新会话</div><div style="color:#757575;font-size:12px">同时应用于该智能体的独立会话和团队成员实例</div></div><label class="switch"><input type="checkbox" id="dAutoNewSession"'+(r.autoNewSession.enabled?' checked':'')+' onchange="toggleAutoNewSessionPanel()"><span class="slider"></span></label></div>'+
'<div class="grid-2" id="dAutoNewSessionPanel" style="'+(r.autoNewSession.enabled?'':'display:none')+'"><div class="field-group"><label>检查间隔（分钟）</label><input type="number" id="dAutoNewSessionCheck" min="1" value="'+(r.autoNewSession.checkIntervalMinutes||360)+'"></div><div class="field-group"><label>空闲阈值（分钟）</label><input type="number" id="dAutoNewSessionIdle" min="1" value="'+(r.autoNewSession.idleMinutes||180)+'"></div></div></section>';
var continuation=r.contextContinuation||{enabled:false,thresholdPercent:40};
var memoryTab='<section class="robot-tab-panel" data-robot-panel="memory" role="tabpanel"><div class="section-title">记忆</div>'+
'<div class="toggle-row"><div><div class="toggle-label">记忆读取</div></div><label class="switch"><input type="checkbox" id="dMemRead"'+(m.readEnabled!==false?' checked':'')+' onchange="toggleMemPanel()"><span class="slider"></span></label></div>'+
'<div class="toggle-row"><div><div class="toggle-label">记忆写入</div></div><label class="switch"><input type="checkbox" id="dMemWrite"'+(m.writeEnabled!==false?' checked':'')+' onchange="toggleMemPanel()"><span class="slider"></span></label></div>'+
'<div class="memory-panel" id="memPanel" style="'+((m.readEnabled===false&&m.writeEnabled===false)?'display:none':'')+'"><div class="grid-2">'+
'<div class="field-group"><label>记忆范围</label><select id="dMemScope"><option value="workspace"'+(m.scope!=='robot'?' selected':'')+'>当前工作空间</option><option value="robot"'+(m.scope==='robot'?' selected':'')+'>当前智能体</option></select></div>'+
'<div class="field-group"><label>提取间隔轮次</label><input type="number" id="dMemExtract" min="1" value="'+(m.extractIntervalTurns||5)+'"></div>'+
'<div class="field-group"><label>记忆库容量</label><input type="number" id="dMemCapacity" min="1" value="'+(m.capacity||2000)+'"></div>'+
'<div class="field-group"><label>每轮召回上限</label><input type="number" id="dMemRecall" min="1" max="100" value="'+(m.recallLimit||20)+'"></div>'+
'<div class="field-group"><label>非首轮召回预算（约 token）</label><input type="number" id="dMemBudget" min="1" value="'+(m.recallTokenBudget||2000)+'"></div>'+
'<div class="field-group"><label>会话中途补充记忆</label><label class="switch"><input type="checkbox" id="dMemDynamic"'+(m.dynamicRecallEnabled!==false?' checked':'')+'><span class="slider"></span></label></div>'+
'<div class="field-group"><label>记忆整理方式</label><select id="dMemExecutionMode" onchange="toggleMemExecutionPanel()"><option value="model"'+(m.executionMode!=='robot'?' selected':'')+'>指定模型</option><option value="robot"'+(m.executionMode==='robot'?' selected':'')+'>指定智能体</option></select></div>'+
'<div class="field-group" id="dMemModelPanel" style="'+(m.executionMode==='robot'?'display:none':'')+'"><label>记忆模型</label><div class="model-combobox" id="dMemModelCombobox"><input type="text" id="dMemModel" placeholder="留空使用主模型" value="'+esc(m.model||'')+'" role="combobox" aria-autocomplete="list" aria-expanded="false" aria-controls="dMemModelMenu" autocomplete="off" onfocus="openRobotModelMenu(\'dMemModel\')" onclick="openRobotModelMenu(\'dMemModel\')" oninput="filterRobotModelMenu(\'dMemModel\')" onkeydown="handleRobotModelKeydown(\'dMemModel\',event)"><button type="button" class="model-combobox-toggle" onclick="toggleRobotModelMenu(\'dMemModel\',event)" title="展开模型列表" aria-label="展开模型列表" tabindex="-1"><span class="material-icons" aria-hidden="true">arrow_drop_down</span></button><div class="model-options" id="dMemModelMenu" role="listbox"></div></div></div>'+
'<div class="field-group" id="dMemRobotPanel" style="'+(m.executionMode==='robot'?'':'display:none')+'"><label>记忆智能体</label><select id="dMemRobot">'+memoryRobotOptions(m.robotName)+'</select><div style="color:#757575;font-size:12px;margin-top:6px">继承所选智能体的运行引擎、模型、认证、代理和工作目录</div></div>'+
'<div class="field-group"><label>记忆任务超时（秒）</label><input type="number" id="dMemTimeout" min="10" value="'+(m.subClientTimeout||120)+'"></div>'+
'<div class="field-group"><label>&nbsp;</label><div class="toggle-row" style="border:none;padding:0"><div><div class="toggle-label">定期整理记忆</div><div class="toggle-desc">由 Dream 任务归纳长期记忆</div></div><label class="switch"><input type="checkbox" id="dMemDream"'+(m.dreamEnabled!==false?' checked':'')+'><span class="slider"></span></label></div></div>'+
'<div class="field-group"><label>最短整理间隔（小时）</label><input type="number" id="dMemDreamH" min="1" value="'+(m.dreamMinHours||24)+'"></div>'+
'<div class="field-group"><label>触发整理的最少会话数</label><input type="number" id="dMemDreamS" min="1" value="'+(m.dreamMinSessions||5)+'"></div>'+
'</div></div>'+
'<div class="toggle-row"><div><div class="toggle-label">上下文延续</div><div class="toggle-desc">达到设定占比后，智能体在本轮结束时生成交接摘要并开启新会话。</div></div><label class="switch"><input type="checkbox" aria-label="上下文延续" id="dContextContinuation"'+(continuation.enabled?' checked':'')+' onchange="toggleContextContinuationPanel(this)"><span class="slider"></span></label></div>'+
'<div class="field-group" id="dContextContinuationPanel"'+(continuation.enabled?'':' hidden')+'><label for="dContextContinuationThreshold">触发占比（%）</label><input type="number" id="dContextContinuationThreshold" min="1" max="100" step="1" value="'+(Number(continuation.thresholdPercent)||40)+'"></div></section>';
var relationsTab='<section class="robot-tab-panel" data-robot-panel="relations" role="tabpanel"><div class="section-title">授权环境</div><div class="field-hint">已授权环境可以组队，也可以向可独立运行的智能体当前会话发送消息。</div>'+
'<div class="field-group"><div id="dSharedEnvironments" style="max-height:220px;overflow:auto"></div></div>'+
'<div class="section-title">子智能体</div><div id="dSubList"></div><div style="color:#757575;font-size:12px;margin:0 0 10px">可以选择当前智能体，以创建 self-fork。</div><button class="btn btn-secondary btn-sm" onclick="addSubAgent()"><span class="material-icons">add</span>添加子智能体</button>'+
'<div class="section-title">通讯录</div><div id="dContactList"></div><button class="btn btn-secondary btn-sm" onclick="addContact()"><span class="material-icons">add</span>添加联系人</button></section>';
document.getElementById('dlgBody').innerHTML=basicTab+agentTab+featuresTab+memoryTab+relationsTab;
if(r.agentProvider==='REMOTE_STARCORE_ACP'){
document.getElementById('dName').readOnly=true;document.getElementById('dWorkDir').readOnly=r.remotePlatform!=='BROWSER';document.getElementById('dProvider').disabled=true;
var picker=document.getElementById('dWorkDir').closest('.field-row').querySelector('button');if(picker&&r.remotePlatform!=='BROWSER'){picker.setAttribute('aria-disabled','true');picker.title=remoteWorkDirMessage;}
if(r.remotePlatform==='BROWSER'){
document.getElementById('dProvider').options[0].textContent='浏览器引擎 · 星核';
document.getElementById('dProxyEnabled').title='用于 Starweave 宿主工具和 MCP；模型和网页使用浏览器自身网络';
var observationToggle=document.getElementById('dObservation');observationToggle.checked=false;observationToggle.disabled=true;observationToggle.title='浏览器首版不支持 Node 观测脚本';
}

}
renderSharedEnvironments();renderSubAgents();renderContacts();
clearRobotValidation();
switchRobotTab('basic');
showDialog('robotDialog');
if(isNpmProvider(r.agentProvider))loadProviderVersions(r.agentProvider,r.providerVersion||'');
loadRobotModels(false);
}

function switchRobotTab(tab){
var valid=['basic','agent','features','memory','relations'];if(valid.indexOf(tab)<0)tab='basic';
closeRobotModelMenus();
document.querySelectorAll('[data-robot-tab]').forEach(function(el){var active=el.getAttribute('data-robot-tab')===tab;el.classList.toggle('active',active);el.setAttribute('aria-selected',active?'true':'false')});
document.querySelectorAll('[data-robot-panel]').forEach(function(el){var active=el.getAttribute('data-robot-panel')===tab;el.classList.toggle('active',active);el.setAttribute('aria-hidden',active?'false':'true')});
var body=document.getElementById('dlgBody');if(body)body.scrollTop=0;
}
function clearRobotValidation(){document.querySelectorAll('[data-robot-tab]').forEach(function(el){el.classList.remove('has-error')});document.querySelectorAll('#dlgBody .field-invalid').forEach(function(el){el.classList.remove('field-invalid')})}
function showRobotValidation(tab,fieldId,message){
var tabButton=document.querySelector('[data-robot-tab="'+tab+'"]');if(tabButton)tabButton.classList.add('has-error');
switchRobotTab(tab);showSnackbar(message);
var field=fieldId&&document.getElementById(fieldId);if(field){field.classList.add('field-invalid');field.addEventListener('input',function clearInvalid(){field.classList.remove('field-invalid');if(tabButton)tabButton.classList.remove('has-error');field.removeEventListener('input',clearInvalid)});setTimeout(function(){field.focus()},0)}
}
function toggleContextContinuationPanel(input){document.getElementById('dContextContinuationPanel').hidden=!input.checked}
function toggleMemPanel(){var show=document.getElementById('dMemRead').checked||document.getElementById('dMemWrite').checked;document.getElementById('memPanel').style.display=show?'':'none'}
function toggleMemExecutionPanel(){var robot=document.getElementById('dMemExecutionMode').value==='robot';document.getElementById('dMemModelPanel').style.display=robot?'none':'';document.getElementById('dMemRobotPanel').style.display=robot?'':'none'}
function memoryRobotOptions(selected){
var robots=config.robots||[],found=false,html='<option value="">请选择智能体</option>';
robots.forEach(function(robot){var name=robot.name||'';if(!name)return;if(name===selected)found=true;html+='<option value="'+esc(name)+'"'+(name===selected?' selected':'')+'>'+esc(name)+(robot.enabled===false?'（已禁用）':'')+'</option>'});
if(selected&&!found)html+='<option value="'+esc(selected)+'" selected>'+esc(selected)+'（不存在）</option>';
return html;
}
function toggleAutoNewSessionPanel(){document.getElementById('dAutoNewSessionPanel').style.display=document.getElementById('dAutoNewSession').checked?'':'none'}
function toggleAutoSleepPanel(){document.getElementById("dAutoSleepPanel").style.display=document.getElementById("dAutoSleep").checked?"":"none"}
function toggleProxyPanel(){document.getElementById('proxyPanel').style.display=document.getElementById('dProxyEnabled').checked?'':'none'}
function toggleExclusiveRobotRole(role){if(role==='sub'&&document.getElementById('dOnlySub').checked)document.getElementById('dOnlyTeam').checked=false;if(role==='team'&&document.getElementById('dOnlyTeam').checked)document.getElementById('dOnlySub').checked=false}
function onProviderChange(){var p=document.getElementById('dProvider').value;if(p==='CLAUDE_AGENT_ACP'){document.getElementById('dMemRead').checked=false;document.getElementById('dMemWrite').checked=false;toggleMemPanel()}var codex=(p==='CODEX_ACP'||p==='CODEX'),dsh=p==='DEEPSEEK_HARNESS_ACP',managed=isNpmProvider(p);document.getElementById('embeddedPiGroup').style.display=isPiProvider(p)?'':'none';document.getElementById('apiKeyGroup').style.display=(codex||dsh)?'':'none';document.getElementById('apiKeyLabel').textContent=dsh?'DeepSeek API Key':'OpenAI API Key';document.getElementById('codexHomeGroup').style.display=codex?'':'none';document.getElementById('codexNativeGroup').style.display=p==='CODEX'?'':'none';document.getElementById('dshConfigGroup').style.display=dsh?'':'none';document.getElementById('kiroEngineGroup').style.display=p==='KIRO_CLI'?'':'none';document.getElementById('providerVersionGroup').style.display=managed?'':'none';document.getElementById('providerInstallBtn').style.display=managed?'':'none';document.getElementById('providerVersionLabel').textContent=p==='CODEX'?'Codex CLI 版本':'引擎版本';document.getElementById('dProviderVersion').innerHTML='<option value="">自动更新至最新版</option>';if(managed)loadProviderVersions(p,'');loadRobotModels(false)}

function robotModelRequest(action,force,robot){
var value=function(id){var el=document.getElementById(id);return el?el.value.trim():''};
var checked=function(id){var el=document.getElementById(id);return !!(el&&el.checked)};
robot=robot||{};var provider=robot.agentProvider||value('dProvider')||'KIRO_CLI';return {action:action||'list',force:!!force,
provider:provider,providerVersion:isNpmProvider(provider)?(robot.providerVersion||value('dProviderVersion')):'',
kiroAgentEngine:provider==='KIRO_CLI'?(robot.kiroAgentEngine||value('dKiroAgentEngine')):'',
embeddedPi:isPiProvider(provider)?Object.assign({},robot.embeddedPi||{},{stateId:(robot.embeddedPi&&robot.embeddedPi.stateId)||(config.robots[robotDialogSourceIndex]&&config.robots[robotDialogSourceIndex].embeddedPi&&config.robots[robotDialogSourceIndex].embeddedPi.stateId),baseUrl:robot.embeddedPi?robot.embeddedPi.baseUrl:value('dPiBaseUrl'),apiKey:robot.embeddedPi?robot.embeddedPi.apiKey:value('dPiApiKey')}):undefined,
workDir:robot.workDir||value('dWorkDir'),model:robot.model||value('dModel'),
memoryModel:(robot.memory&&robot.memory.model)||value('dMemModel'),apiKey:((provider==='CODEX_ACP'||provider==='CODEX')||provider==='DEEPSEEK_HARNESS_ACP')?(robot.apiKey||value('dApiKey')):'',
codexHome:(provider==='CODEX_ACP'||provider==='CODEX')?(robot.codexHome||value('dCodexHome')):'',deepSeekBaseUrl:provider==='DEEPSEEK_HARNESS_ACP'?(robot.deepSeekBaseUrl||value('dDeepSeekBaseUrl')):'',
dshHome:provider==='DEEPSEEK_HARNESS_ACP'?(robot.dshHome||value('dDshHome')):'',proxyEnabled:robot.proxyEnabled!==undefined?robot.proxyEnabled:checked('dProxyEnabled'),
httpProxy:robot.httpProxy||value('dHttpProxy')};
}
function robotModelMenu(inputId){return document.getElementById(inputId+'Menu')}
function closeRobotModelMenus(exceptInputId){
document.querySelectorAll('.model-combobox.open').forEach(function(box){var input=box.querySelector('input[role="combobox"]');if(input&&input.id===exceptInputId)return;box.classList.remove('open');if(input)input.setAttribute('aria-expanded','false')});
}
function renderRobotModelMenu(inputId){
var input=document.getElementById(inputId),menu=robotModelMenu(inputId);if(!input||!menu)return;
var query=input.value.trim().toLowerCase(),matches=[];
robotModelCatalog.forEach(function(model,index){var id=String(model.id||''),name=String(model.name||id);if(!query||id.toLowerCase().indexOf(query)>=0||name.toLowerCase().indexOf(query)>=0)matches.push({model:model,index:index})});
if(!matches.length){menu.innerHTML='<div class="model-option-empty">'+(robotModelCatalogLoading?'正在读取模型列表...':(query?'没有匹配项，可直接使用当前输入':'暂无候选模型，可直接手动输入'))+'</div>';return}
menu.innerHTML=matches.slice(0,100).map(function(item){var model=item.model,id=String(model.id||''),name=String(model.name||id),source=model.source==='history'?'自定义':(model.source==='configured'?'当前配置':'实时'),detail=name!==id?id+' · '+source:source;return '<button type="button" class="model-option" role="option" data-model-index="'+item.index+'" onclick="selectRobotModelOption(\''+inputId+'\',this)"><span class="model-option-name">'+esc(name)+'</span><span class="model-option-detail">'+esc(detail)+'</span></button>'}).join('');
}
function openRobotModelMenu(inputId){
var input=document.getElementById(inputId),menu=robotModelMenu(inputId);if(!input||!menu)return;closeRobotModelMenus(inputId);renderRobotModelMenu(inputId);input.closest('.model-combobox').classList.add('open');input.setAttribute('aria-expanded','true');
}
function filterRobotModelMenu(inputId){if(inputId==='dMemModel')robotMemoryModelAutoSelect=false;openRobotModelMenu(inputId)}
function toggleRobotModelMenu(inputId,event){
if(event){event.preventDefault();event.stopPropagation()}var input=document.getElementById(inputId);if(!input)return;var box=input.closest('.model-combobox'),wasOpen=box.classList.contains('open');if(wasOpen){closeRobotModelMenus();return}input.focus();openRobotModelMenu(inputId);
}
function selectRobotModelOption(inputId,option){
var input=document.getElementById(inputId),index=parseInt(option.getAttribute('data-model-index'),10),model=robotModelCatalog[index];if(!input||!model)return;if(inputId==='dMemModel')robotMemoryModelAutoSelect=false;input.value=model.id||'';closeRobotModelMenus();input.focus();closeRobotModelMenus();
}
function handleRobotModelKeydown(inputId,event){
if(event.key==='Escape'){closeRobotModelMenus();return}if(event.key!=='ArrowDown')return;event.preventDefault();openRobotModelMenu(inputId);var first=robotModelMenu(inputId).querySelector('.model-option');if(first)first.focus();
}
document.addEventListener('click',function(event){if(!event.target.closest('.model-combobox'))closeRobotModelMenus()});
// Catalogs expose names, not model size/cost. Only explicit lightweight names qualify.
function selectSmallMemoryModel(models){
var candidates=(models||[]).filter(function(model){
if(!model.id||!model.source||model.source==='history'||model.source==='configured')return false;
var text=String(model.id)+' '+String(model.name||'');
return /(?:^|[^a-z])(nano|mini|haiku|flash|lite|small|luna)(?=$|[^a-z])/i.test(text)&&!/(?:embed|rerank|image|vision|audio|tts|whisper)/i.test(text);
});
candidates.sort(function(a,b){return String(a.id).localeCompare(String(b.id), 'en', {numeric:true})});
return candidates.length?candidates[0].id:'';
}
function applyDefaultMemoryModel(models){
var input=document.getElementById('dMemModel');
if(!input||!robotMemoryModelAutoSelect)return;
if(input.value&&input.value!==robotMemoryModelAutoValue){robotMemoryModelAutoSelect=false;return}
robotMemoryModelAutoValue=selectSmallMemoryModel(models);input.value=robotMemoryModelAutoValue;
}
async function loadRobotModels(force){
var piSelected=isPiProvider(document.getElementById('dProvider').value),modelBox=document.getElementById('dModelCombobox');if(modelBox){modelBox.closest('.field-group').querySelector('label').textContent=piSelected?'模型 *':'模型 (可选)';document.getElementById('dModel').placeholder=piSelected?'输入模型 ID':'留空使用默认模型'}
var main=document.getElementById('dModel'),memory=document.getElementById('dMemModel'),hint=document.getElementById('modelCatalogHint');if(!main||!memory)return;
applyDefaultMemoryModel([]);
var sequence=++robotModelRequestSequence,button=document.getElementById('modelRefreshBtn');robotModelCatalogLoading=true;if(button)button.disabled=true;if(hint)hint.textContent=force?'正在刷新模型列表...':'正在读取模型列表...';renderRobotModelMenu('dModel');renderRobotModelMenu('dMemModel');
try{var response=await api('/api/provider-models',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(robotModelRequest('list',force))});var data=await response.json();if(!response.ok||data.success===false)throw new Error(data.message||'读取失败');if(sequence!==robotModelRequestSequence)return;
robotModelCatalog=data.models||[];applyDefaultMemoryModel(data.warning?[]:robotModelCatalog);robotModelCatalogLoading=false;renderRobotModelMenu('dModel');renderRobotModelMenu('dMemModel');if(hint)hint.textContent=data.warning||(robotModelCatalog.length?'已加载 '+robotModelCatalog.length+' 个模型；也可直接输入自定义模型':'暂无可发现模型，可直接输入模型名称');
}catch(e){if(sequence===robotModelRequestSequence){robotModelCatalogLoading=false;renderRobotModelMenu('dModel');renderRobotModelMenu('dMemModel');if(hint)hint.textContent='模型列表读取失败，可继续手动输入：'+e.message}}finally{if(sequence===robotModelRequestSequence&&button)button.disabled=false}
}
async function rememberRobotModels(robot){
try{await api('/api/provider-models',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(robotModelRequest('remember',false,robot))})}catch(e){console.warn('模型历史保存失败',e)}
}

async function testNativeCodex(button){
var status=document.getElementById('codexNativeStatus');
button.disabled=true;status.textContent='正在连接 Codex CLI…';
try{
var response=await api('/api/provider-models',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(robotModelRequest('test',true))});
var data=await response.json();if(!response.ok)throw new Error(data.message||'连接失败');
status.textContent='CLI 已连接 · '+data.account+' · '+data.choices+' 个模型及推理选项';
}catch(e){status.textContent=e.message}finally{button.disabled=false}
}

function providerVersionCacheKey(provider){
return JSON.stringify([environmentGate.version,config.npmRegistry||'',provider]);
}

async function loadProviderVersions(provider,selected){
var select=document.getElementById('dProviderVersion'),hint=document.getElementById('providerVersionHint');if(!select||!isNpmProvider(provider))return;
var cacheKey=providerVersionCacheKey(provider);
function isCurrent(){return document.getElementById('dProviderVersion')===select&&document.getElementById('dProvider').value===provider&&providerVersionCacheKey(provider)===cacheKey}
select.disabled=true;hint.textContent='正在获取版本列表…';
try{var catalog=providerReleaseCache[cacheKey];if(!catalog){var response=await api('/api/provider-runtime/releases?provider='+encodeURIComponent(provider));var data=await response.json();if(!response.ok)throw new Error(data.message||data.error||'读取失败');catalog=data;providerReleaseCache[cacheKey]=catalog}
if(!isCurrent())return;var installed=catalog.installedVersions||[],target=selected||select.value||'';
var latest=catalog.distTags&&catalog.distTags.latest||'';
select.innerHTML='<option value="">自动更新至最新版'+(latest?' · '+esc(latest):'')+'</option>'+(catalog.versions||[]).map(function(v){var tags=Object.keys(catalog.distTags||{}).filter(function(tag){return catalog.distTags[tag]===v});return '<option value="'+esc(v)+'"'+(v===target?' selected':'')+'>'+esc(v)+(tags.length?' · '+esc(tags.join('/')):'')+(installed.indexOf(v)>=0?' · 已安装':'')+'</option>'}).join('');
if(provider==='CODEX')select.insertAdjacentHTML('beforeend','<option value="system"'+(target==='system'?' selected':'')+'>系统 PATH 中的 Codex CLI</option>');
if(target&&target!=='system'&&!(catalog.versions||[]).some(function(v){return v===target})){select.insertAdjacentHTML('beforeend','<option value="'+esc(target)+'" selected>'+esc(target)+' · 当前配置不可用</option>')}
hint.textContent='自动更新在下次启动智能体时生效。指定版本后不再自动更新。';
}catch(e){
if(!isCurrent())return;
hint.textContent='发行版本读取失败：'+e.message;
if(provider==='CODEX'){
try{var local=await api('/api/provider-runtime/status?provider=CODEX');var runtime=await local.json();
if(local.ok&&isCurrent()){select.innerHTML=providerVersionOptions({agentProvider:provider,providerVersion:selected,_providerRuntime:runtime});hint.textContent='发行目录不可用，显示本地已安装的 Codex CLI。'}
}catch(ignored){}
}
}finally{if(isCurrent())select.disabled=false}
}

async function installSelectedProviderVersion(){
var provider=document.getElementById('dProvider').value,select=document.getElementById('dProviderVersion'),version=select.value;
if(provider==='CODEX'&&version==='system'){showSnackbar('系统 CLI 由本机管理，请选择具体版本进行安装');return}
if(!isNpmProvider(provider)){showSnackbar('当前运行引擎不支持 npm 托管安装');return}
if(!version){var catalog=providerReleaseCache[providerVersionCacheKey(provider)];version=catalog&&catalog.distTags&&catalog.distTags.latest;if(!version){showSnackbar('请先选择一个精确版本');return}select.value=version}
var button=document.getElementById('providerInstallBtn'),panel=document.getElementById('providerInstallStatus');button.disabled=true;panel.style.display='block';updateProviderInstallProgress(0,'正在创建安装任务...');
try{var response=await api('/api/provider-runtime/install',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({provider:provider,version:version})});var job=await response.json();if(!response.ok)throw new Error(job.message||job.error||'创建安装任务失败');await pollProviderInstallJob(job.jobId);delete providerReleaseCache[providerVersionCacheKey(provider)];await loadProviderVersions(provider,version);select.value=version;showSnackbar('引擎版本 '+version+' 已安装；保存并应用到智能体后生效');}
catch(e){updateProviderInstallProgress(100,'安装失败：'+e.message,true);showSnackbar('运行引擎安装失败:'+e.message)}finally{button.disabled=false}
}
async function pollProviderInstallJob(jobId){
for(;;){await new Promise(function(resolve){setTimeout(resolve,700)});var response=await api('/api/provider-runtime/job?jobId='+encodeURIComponent(jobId)),job=await response.json();if(!response.ok)throw new Error(job.message||job.error||'读取安装状态失败');updateProviderInstallProgress(job.progress||0,job.message||job.status,job.status==='FAILED');if(job.status==='DONE')return;if(job.status==='FAILED')throw new Error(job.message||'安装失败')}
}
function updateProviderInstallProgress(progress,message,failed){var bar=document.getElementById('providerInstallBar'),text=document.getElementById('providerInstallMessage');if(bar){bar.style.width=Math.max(0,Math.min(100,progress))+'%';bar.style.background=failed?'#d95565':'#625bd8'}if(text){text.textContent=message||'';text.style.color=failed?'#d95565':'#647084'}}

function configuredRobotOptions(selected,includeSelf){
var found=false,html='<option value="">请选择智能体</option>';
(config.robots||[]).forEach(function(robot,index){if(!includeSelf&&index===editIdx)return;var name=robot.name||'';if(!name)return;if(name===selected)found=true;html+='<option value="'+esc(name)+'"'+(name===selected?' selected':'')+'>'+esc(name)+(robot.enabled===false?'（已停用）':'')+'</option>'});
if(selected&&!found)html+='<option value="'+esc(selected)+'" selected>'+esc(selected)+'（当前配置）</option>';
return html;
}

function renderSubAgents(){
var c=document.getElementById('dSubList');
c.innerHTML=dlgSubAgents.map(function(s,i){return '<div class="list-item"><select class="robot-reference-select" aria-label="选择子智能体" onchange="dlgSubAgents['+i+'].name=this.value">'+configuredRobotOptions(s.name||'',true)+'</select><input type="text" placeholder="描述（可选）" value="'+esc(s.description||'')+'" onchange="dlgSubAgents['+i+'].description=this.value"><button class="btn btn-danger btn-sm" onclick="dlgSubAgents.splice('+i+',1);renderSubAgents()"><span class="material-icons">close</span></button></div>'}).join('');
}
function addSubAgent(){dlgSubAgents.push({name:'',description:''});renderSubAgents()}

function renderContacts(){
var c=document.getElementById('dContactList');
c.innerHTML=dlgContacts.map(function(s,i){
var row='<div class="list-item"><select class="robot-reference-select" aria-label="选择联系人智能体" onchange="dlgContacts['+i+'].name=this.value">'+configuredRobotOptions(s.name||'')+'</select>';
row+='<input type="text" placeholder="备注" value="'+esc(s.remark||'')+'" onchange="dlgContacts['+i+'].remark=this.value">';
row+='<button class="btn btn-danger btn-sm" onclick="dlgContacts.splice('+i+',1);renderContacts()"><span class="material-icons">close</span></button></div>';
return row;
}).join('');
}
function addContact(){dlgContacts.push({name:'',remark:''});renderContacts()}

function renderSharedEnvironments(){
var c=document.getElementById('dSharedEnvironments');
if(!c)return;
var local=sharingInstanceId(curInstance),options=new Map();
instances.forEach(function(inst){
var id=sharingInstanceId(inst);
if(id&&id!==local)options.set(id,(envName(inst)||id)+(inst.online===false?'（离线）':''));
});
dlgSharedInstanceIds.forEach(function(id){
if(!options.has(id))options.set(id,id+'（'+(id===local?'当前环境':'未在列表中')+'）');
});
if(!options.size){c.textContent=instances.length?'暂无其他环境':'环境列表不可用';return}
c.innerHTML=Array.from(options,function(entry){
var id=entry[0],checked=dlgSharedInstanceIds.includes(id);
return '<label class="toggle-row" style="display:flex;gap:8px;cursor:pointer"><input type="checkbox" style="width:auto;flex:none" value="'+esc(id)+'"'+(checked?' checked':'')+' onchange="toggleSharedEnvironment(this)"><span style="overflow-wrap:anywhere;flex:1">'+esc(entry[1])+'</span></label>';
}).join('');
}
function toggleSharedEnvironment(input){
var ids=new Set(dlgSharedInstanceIds);
if(input.checked)ids.add(input.value);else ids.delete(input.value);
dlgSharedInstanceIds=Array.from(ids);
}

async function saveRobot(){
clearRobotValidation();
var name=document.getElementById('dName').value.trim();
var workDir=document.getElementById('dWorkDir').value.trim();
if(!name){showRobotValidation('basic','dName','名称不能为空');return}
if(!workDir){showRobotValidation('basic','dWorkDir','工作目录不能为空');return}
var duplicateRobot=(config.robots||[]).some(function(robot,index){return String(robot.name||'').trim()===name&&!(robotDialogMode==='edit'&&index===editIdx)});
if(duplicateRobot){showRobotValidation('basic','dName','智能体名称已存在');return}
var orig=robotDialogMode==='edit'?config.robots[editIdx]:(robotDialogMode==='copy'?config.robots[robotDialogSourceIndex]:{});
var provider=document.getElementById('dProvider').value;
var piConfig=orig.embeddedPi;
if(isPiProvider(provider)){
piConfig={stateId:orig.embeddedPi&&orig.embeddedPi.stateId,baseUrl:document.getElementById('dPiBaseUrl').value.trim(),apiKey:document.getElementById('dPiApiKey').value.trim(),contextWindow:Number(document.getElementById('dPiContext').value),maxTokens:Number(document.getElementById('dPiMaxTokens').value)};
if(!document.getElementById('dModel').value.trim()){showRobotValidation('agent','dModel','请输入模型');return}
try{var piUrl=new URL(piConfig.baseUrl);if(['http:','https:'].indexOf(piUrl.protocol)<0||piUrl.username||piUrl.password||piUrl.search||piUrl.hash)throw new Error()}catch(e){showRobotValidation('agent','dPiBaseUrl','请输入 HTTP/HTTPS API 地址');return}
if(!piConfig.apiKey){showRobotValidation('agent','dPiApiKey','请输入 API Key');return}
if(!Number.isSafeInteger(piConfig.contextWindow)||!Number.isSafeInteger(piConfig.maxTokens)||piConfig.contextWindow<1024||piConfig.maxTokens<1||piConfig.maxTokens+512>=piConfig.contextWindow){document.querySelector('#embeddedPiGroup details').open=true;showRobotValidation('agent','dPiContext','上下文窗口需大于最大输出，并预留至少 512 Token');return}
}
var robot=Object.assign({},orig,{
name:name,signature:document.getElementById('dSig').value.trim(),
workDir:workDir,agentProvider:provider,
embeddedPi:piConfig,
_piCopyFromStateId:robotDialogMode==='copy'&&piConfig?piConfig.stateId:undefined,
providerVersion:isNpmProvider(provider)?(document.getElementById('dProviderVersion').value||undefined):undefined,
kiroAgentEngine:provider==='KIRO_CLI'?(document.getElementById('dKiroAgentEngine').value||undefined):undefined,
avatar:document.getElementById('dAvatar').value.trim(),
model:document.getElementById('dModel').value.trim()||undefined,
apiKey:document.getElementById('dApiKey').value.trim()||undefined,
codexHome:document.getElementById('dCodexHome').value.trim()||undefined,
deepSeekBaseUrl:provider==='DEEPSEEK_HARNESS_ACP'?(document.getElementById('dDeepSeekBaseUrl').value.trim()||undefined):undefined,
dshHome:provider==='DEEPSEEK_HARNESS_ACP'?(document.getElementById('dDshHome').value.trim()||undefined):undefined,
dshAgentPreset:provider==='DEEPSEEK_HARNESS_ACP'?(document.getElementById('dDshAgentPreset').value||'standard'):undefined,
permissionPolicy:provider==='DEEPSEEK_HARNESS_ACP'?(document.getElementById('dPermissionPolicy').value||'REJECT'):provider==='CODEX'?document.getElementById('dCodexPolicy').value:undefined,
proxyEnabled:document.getElementById('dProxyEnabled').checked,
httpProxy:document.getElementById('dHttpProxy').value.trim()||undefined,
noProxy:document.getElementById('dNoProxy').value.trim()||undefined,
enabled:orig.enabled!==false,
abilityAutoRefresh:document.getElementById('dAbility').checked,
onlySubAgent:document.getElementById('dOnlySub').checked,
onlyTeamMember:document.getElementById('dOnlyTeam').checked,
sharedWithInstanceIds:dlgSharedInstanceIds.slice(),
scheduleEnabled:document.getElementById('dSchedule').checked,
observationEnabled:document.getElementById('dObservation').checked,
autoSleep:{enabled:document.getElementById("dAutoSleep").checked,idleMinutes:Math.max(1,parseInt(document.getElementById("dAutoSleepIdle").value)||30)},
autoNewSession:{enabled:document.getElementById('dAutoNewSession').checked,checkIntervalMinutes:Math.max(1,parseInt(document.getElementById('dAutoNewSessionCheck').value)||360),idleMinutes:Math.max(1,parseInt(document.getElementById('dAutoNewSessionIdle').value)||180)}
});
delete robot.teamSharedWithChatterIds;
var continuationEnabled=document.getElementById('dContextContinuation').checked;
var continuationThreshold=Number(document.getElementById('dContextContinuationThreshold').value);
var validContinuationThreshold=Number.isInteger(continuationThreshold)&&continuationThreshold>=1&&continuationThreshold<=100;
if(continuationEnabled&&!validContinuationThreshold){showRobotValidation('memory','dContextContinuationThreshold','请输入 1 到 100 之间的整数');return}
robot.contextContinuation={enabled:continuationEnabled,thresholdPercent:validContinuationThreshold?continuationThreshold:40};
var memReadEnabled=document.getElementById('dMemRead').checked;
var memWriteEnabled=document.getElementById('dMemWrite').checked;
if(memReadEnabled||memWriteEnabled){
var memoryCapacity=Number(document.getElementById('dMemCapacity').value||2000);
if(!Number.isInteger(memoryCapacity)||memoryCapacity<1||memoryCapacity>2147483647){showRobotValidation('memory','dMemCapacity','请输入正整数容量');return}
var memExecutionMode=document.getElementById('dMemExecutionMode').value;
var memRobotName=document.getElementById('dMemRobot').value.trim();
if(memExecutionMode==='robot'&&!memRobotName){showRobotValidation('memory','dMemRobot','请选择记忆智能体');return}
robot.memory=Object.assign({},orig.memory||{},{readEnabled:memReadEnabled,writeEnabled:memWriteEnabled,scope:document.getElementById('dMemScope').value,
executionMode:memExecutionMode,robotName:memRobotName||undefined,
extractIntervalTurns:parseInt(document.getElementById('dMemExtract').value)||5,
recallPolicyVersion:2,recallLimit:Math.max(1,Math.min(100,parseInt(document.getElementById('dMemRecall').value)||20)),
recallTokenBudget:parseInt(document.getElementById('dMemBudget').value)||2000,
dynamicRecallEnabled:document.getElementById('dMemDynamic').checked,
capacity:memoryCapacity,
subClientTimeout:parseInt(document.getElementById('dMemTimeout').value)||120,
model:document.getElementById('dMemModel').value.trim()||undefined,
dreamEnabled:document.getElementById('dMemDream').checked,
dreamMinHours:parseInt(document.getElementById('dMemDreamH').value)||24,
dreamMinSessions:parseInt(document.getElementById('dMemDreamS').value)||5});
}else{robot.memory=Object.assign({},orig.memory||{},{readEnabled:false,writeEnabled:false})}
['maxEntriesPerProject','maxColdEntries','projectExpireDays','indexMaxLines'].forEach(function(key){delete robot.memory[key]});
robot.subAgents=dlgSubAgents.filter(function(s){return s.name&&s.name.trim()});
robot.contacts=dlgContacts.filter(function(s){
if(!s.name||!s.name.trim())return false;
return true;
});
if(document.querySelector('[data-robot-tab="relations"].has-error'))return;
// 校验通讯录中不允许重名
var contactNames=robot.contacts.map(function(c){return c.name.trim()});
var dupName=contactNames.find(function(n,i){return contactNames.indexOf(n)!==i});
if(dupName){showRobotValidation('relations',null,'通讯录中存在重名: "'+dupName+'"');return;}
var previous=robotDialogMode==='edit'?config.robots[editIdx]:null,insertIndex=robotDialogMode==='edit'?editIdx:config.robots.length,runtimeName=previous?(previous._runtimeName||previous.name||''):'',wasDirty=dirty,button=document.getElementById('robotDialogSubmit');
Object.defineProperty(robot,'_runtimeName',{value:runtimeName,writable:true,enumerable:false});
if(robotDialogMode==='edit')config.robots[editIdx]=robot;else config.robots.push(robot);
markDirty();button.disabled=true;var ok=await saveConfig(true);
if(!ok){button.disabled=false;if(previous)config.robots[insertIndex]=previous;else config.robots.splice(insertIndex,1);dirty=wasDirty;return}
await rememberRobotModels(robot);
button.disabled=false;closeDialog('robotDialog');render();
showSnackbar(robotDialogMode==='edit'?'智能体已更新并保存':(robotDialogMode==='copy'?'智能体已复制并保存':'智能体已添加并保存'));applyRobotConfig(insertIndex).then(function(){showSnackbar('智能体已自动刷新并开启会话')}).catch(function(e){showSnackbar('智能体已保存，但自动刷新或开启会话失败：'+e.message)});
}

var workDirCheckSequence=0,dirBrowseSequence=0,dirPickerGeneration=0,dirPathValid=false,dirCreating=false;
function resetWorkDirCheck(){
workDirCheckSequence++;
var feedback=document.getElementById('workDirFeedback');if(feedback){feedback.hidden=true;feedback.replaceChildren()}
var input=document.getElementById('dWorkDir');if(input)input.removeAttribute('aria-invalid');
}
function workDirFeedback(message,error,create){
var feedback=document.getElementById('workDirFeedback');if(!feedback)return;
feedback.replaceChildren();feedback.hidden=!message;feedback.classList.toggle('is-error',!!error);
var text=document.createElement('span');text.textContent=message;feedback.appendChild(text);
if(create){var button=document.createElement('button');button.type='button';button.className='dir-create-link';button.textContent='创建目录';button.onclick=function(){createWorkDirectory(button)};feedback.appendChild(button)}
}
async function checkWorkDir(){
var input=document.getElementById('dWorkDir');if(!input||input.dataset.creatingDirectory==='true')return;
var path=input.value.trim(),sequence=++workDirCheckSequence;
if(!path){workDirFeedback('工作目录不能为空',true);return}
if(input.readOnly){workDirFeedback(remoteWorkDirMessage,false);return}
workDirFeedback('正在检查目录…',false);
try{
var r=await api('/api/check-dir?path='+encodeURIComponent(path)),data=await r.json();
if(sequence!==workDirCheckSequence||document.getElementById('dWorkDir')!==input||input.value.trim()!==path||!document.getElementById('robotDialog').classList.contains('show'))return;
if(!r.ok)throw new Error(data.message||data.error||'目录检查失败');
input.setAttribute('aria-invalid',String(!data.ok));workDirFeedback(data.message,!data.ok,data.code==='NOT_FOUND');
}catch(e){if(sequence===workDirCheckSequence&&document.getElementById('dWorkDir')===input)workDirFeedback('目录检查失败，请稍后重试',true)}
}
async function createWorkDirectory(button){
var input=document.getElementById('dWorkDir'),path=input.value.trim(),sequence=workDirCheckSequence;
return runButtonAction(button,'创建中…',async function(){
// Keep the target immutable while the explicit filesystem operation is running.
input.readOnly=true;input.dataset.creatingDirectory='true';
try{
var r=await api('/api/create-dir',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({path:path})}),data=await r.json();
if(sequence!==workDirCheckSequence||document.getElementById('dWorkDir')!==input||input.value.trim()!==path)return;
if(!r.ok||!data.ok){workDirFeedback(data.message||data.error||'创建失败，请重试',true,true);return}
input.value=data.path;input.removeAttribute('aria-invalid');workDirFeedback(data.message,false);loadRobotModels(false);
}catch(e){if(sequence===workDirCheckSequence&&document.getElementById('dWorkDir')===input)workDirFeedback('创建结果未确认，请重新检查目录',true)}
finally{input.readOnly=false;delete input.dataset.creatingDirectory}
});
}
function openDirPicker(inputId,title){
var target=document.getElementById(inputId);if(!target||target.dataset.creatingDirectory==='true')return;
if(inputId==='dWorkDir'&&target.readOnly){workDirFeedback(remoteWorkDirMessage,false);return}
if(dirCreating)return;
dirTargetInputId=inputId;dirPickerGeneration++;
hideDirCreate();
var cur=document.getElementById(inputId).value.trim();
document.getElementById('dirDialogTitle').textContent=title||'选择文件夹';
showDialog('dirDialog');browseDir(cur);
}
function syncDirButtons(){
document.getElementById('dirNewButton').disabled=!dirPathValid||dirCreating;
document.getElementById('dirConfirmButton').disabled=!dirPathValid||dirCreating;
document.querySelector('#dirCreateForm button[type=button]').disabled=dirCreating;
document.getElementById('dirList').inert=dirCreating;
}
async function browseDir(path){
if(dirCreating)return;
var sequence=++dirBrowseSequence,generation=dirPickerGeneration;
dirPathValid=false;syncDirButtons();hideDirCreate();
document.getElementById('dirPath').textContent=path||'加载中…';
var list=document.getElementById('dirList');list.replaceChildren();appendDirMessage(list,'正在加载目录…');
try{
var r=await api('/api/browse-dir?path='+encodeURIComponent(path||'')),data=await r.json();
if(sequence!==dirBrowseSequence||generation!==dirPickerGeneration||!document.getElementById('dirDialog').classList.contains('show'))return;
if(!r.ok)throw new Error(data.message||data.error||'目录加载失败');
currentDirPath=data.path||path||'';document.getElementById('dirPath').textContent=currentDirPath;
list.replaceChildren();
if(data.roots&&data.roots.length>1)data.roots.forEach(function(root){appendDirItem(list,'storage',root.name,root.path)});
if(data.parent)appendDirItem(list,'arrow_upward','上一级',data.parent);
if(data.error){appendDirMessage(list,data.message||data.error,true)}
else{
dirPathValid=true;
if(data.dirs&&data.dirs.length)data.dirs.forEach(function(d){appendDirItem(list,'folder',d.name,d.path)});
else appendDirMessage(list,'无子目录');
}
syncDirButtons();
}catch(e){if(sequence===dirBrowseSequence&&generation===dirPickerGeneration){list.replaceChildren();appendDirMessage(list,e.message||'目录加载失败，请重试',true);syncDirButtons()}}
}
function appendDirItem(container,icon,label,path){
var item=document.createElement('button');item.type='button';item.className='dir-item';
var iconEl=document.createElement('span');iconEl.className='material-icons';iconEl.textContent=icon;iconEl.setAttribute('aria-hidden','true');item.appendChild(iconEl);
var text=document.createElement('span');text.textContent=label;item.appendChild(text);item.onclick=function(){browseDir(path)};container.appendChild(item);
}
function appendDirMessage(container,text,error){
var item=document.createElement('div');item.className='dir-empty'+(error?' is-error':'');
var icon=document.createElement('span');icon.className='material-icons';icon.textContent=error?'error_outline':'folder_open';icon.setAttribute('aria-hidden','true');item.appendChild(icon);
var label=document.createElement('span');label.textContent=text;item.appendChild(label);container.appendChild(item);
}
function showDirCreate(){
if(!dirPathValid||dirCreating)return;
document.getElementById('dirCreateForm').hidden=false;document.getElementById('dirNewName').focus();
}
function hideDirCreate(){
if(dirCreating)return;
document.getElementById('dirCreateForm').hidden=true;document.getElementById('dirNewName').value='';document.getElementById('dirCreateError').textContent='';
}
async function createPickerDirectory(){
if(dirCreating||!dirPathValid)return;
var input=document.getElementById('dirNewName'),name=input.value.trim(),error=document.getElementById('dirCreateError');
if(!name||name==='.'||name==='..'||/[\\/]/.test(name)){error.textContent='请输入一级文件夹名称，不能包含路径分隔符';input.focus();return}
var generation=dirPickerGeneration,parent=currentDirPath;
dirCreating=true;input.disabled=true;syncDirButtons();
try{
await runButtonAction(document.getElementById('dirCreateSubmit'),'创建中…',async function(){
try{
var r=await api('/api/create-dir',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({parent:parent,name:name})}),data=await r.json();
if(generation!==dirPickerGeneration||!document.getElementById('dirDialog').classList.contains('show'))return;
if(!r.ok||!data.ok){error.textContent=data.message||data.error||'创建失败，请重试';return}
dirCreating=false;hideDirCreate();await browseDir(data.path);
}catch(e){if(generation===dirPickerGeneration)error.textContent='创建结果未确认，请重新浏览目录'}
});
}finally{dirCreating=false;input.disabled=false;syncDirButtons()}
}
function confirmDir(){
if(!dirPathValid||dirCreating)return;
var input=document.getElementById(dirTargetInputId);if(!input)return;
input.value=currentDirPath;
if(dirTargetInputId==='dWorkDir'){resetWorkDirCheck();workDirFeedback('目录可用',false)}
closeDialog('dirDialog');
if(dirTargetInputId==='dWorkDir'||dirTargetInputId==='dCodexHome'||dirTargetInputId==='dDshHome')loadRobotModels(false);
}
function syncDialogScrollLock(){document.body.classList.toggle('dialog-open',!!document.querySelector('.dialog-overlay.show'))}
function showDialog(id){var dialog=document.getElementById(id);if(dialog){dialog.classList.add('show');syncDialogScrollLock()}}
function closeDialog(id){if(id==='resourceDialog')closeAgentMemoryRecall(false);if(id==='dirDialog'){dirPickerGeneration++;dirBrowseSequence++;dirPathValid=false;syncDirButtons()}if(id==='robotDialog')resetWorkDirCheck();if(id==='channelDialog')stopChannelKnownTargetsRefresh();if(id==='mcpToolDialog')mcpToolPicker=null;var dialog=document.getElementById(id);if(dialog)dialog.classList.remove('show');syncDialogScrollLock()}

async function applyGlobalProxy(){
var toggle=document.getElementById('globalProxy'),enabled=toggle.checked;
var previous=config.robots.map(function(robot){
    var oldValue=robot.proxyEnabled;
    robot.proxyEnabled=enabled&&hasProxyAddress(robot);
    return {robot:robot,value:oldValue};
});
if(!await saveConfig(true)){
    previous.forEach(function(item){item.robot.proxyEnabled=item.value});
    toggle.checked=isAllConfiguredProxiesEnabled();
    return;
}
renderRobots();
var affected=enabled?config.robots.filter(hasProxyAddress).length:config.robots.length;
await reloadService((enabled?'已开启 ':'已关闭 ')+affected+' 个智能体的网络代理，配置已应用');
}

var configSavePending=false;
async function saveWeComProgressSetting(toggle){
var snapshot=config,previous=snapshot.weComProgressEnabled!==false,enabled=toggle.checked;
if(configSavePending){toggle.checked=previous;showSnackbar('配置正在保存，请稍后再试');return}
return runButtonAction(toggle,'保存中…',async function(){
    configSavePending=true;
    configEditRevision++;
    try{
        var response=await api('/api/config',{method:'PATCH',headers:{'Content-Type':'application/json'},
            body:JSON.stringify({_configVersion:snapshot._configVersion,weComProgressEnabled:enabled})});
        if(response.configConflictHandled)return;
        var result=await response.json();
        if(!response.ok||!result.ok)throw new Error(result.error||result.message||'请求失败');
        snapshot._configVersion=result._configVersion;
        snapshot.weComProgressEnabled=enabled;
    }catch(error){
        showSnackbar('保存企微进度气泡设置失败：'+error.message);
    }finally{
        configSavePending=false;
        configEditRevision++;
        if(config===snapshot)toggle.checked=snapshot.weComProgressEnabled!==false;
    }
});
}

async function saveConfig(silent){
if(configSavePending){showSnackbar('配置正在保存，请稍后再试');return false}
var httpThreadPoolSize=Number(document.getElementById('cfgHttpThreadPoolSize').value);
if(!Number.isInteger(httpThreadPoolSize)||httpThreadPoolSize<1||httpThreadPoolSize>1024){showSnackbar('HTTP 工作线程数必须是 1～1024 的整数');return false}
config.configUi=Object.assign({},config.configUi,{enabled:document.getElementById('cfgEnabled').checked,port:parseInt(document.getElementById('cfgPort').value)||currentPort(),httpThreadPoolSize:httpThreadPoolSize});
config.talkTo=Object.assign({},config.talkTo,{busyMode:document.getElementById('cfgTalkToBusyMode').value});
var registryInput=document.getElementById('cfgNpmRegistry');
if(registryInput)config.npmRegistry=registryInput.value.trim()||registryInput.placeholder;
var updateInput=document.getElementById('cfgAppUpdateUrl');
if(updateInput){
config.appUpdateUrl=updateInput.value.trim()||updateInput.placeholder;
updateInput.value=config.appUpdateUrl;
}
delete config.autoNewSession;
delete config.globalProxyEnabled;
var embeddingDraft=config.memoryEmbedding;
configSavePending=true;
var editRevision=++configEditRevision;
try{var r=await api('/api/config',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(config)});
if(r.configConflictHandled)return false;
var d=await r.json();if(d.ok){providerReleaseCache={};if(d._configVersion)config._configVersion=d._configVersion;if(d.embeddedPiStates)(config.robots||[]).forEach(function(robot){var state=d.embeddedPiStates[robot.name];if(state&&robot.embeddedPi){robot.embeddedPi.stateId=state.stateId;robot.embeddedPi.apiKey=state.apiKey;delete robot._piCopyFromStateId}});if(embeddingDraft&&config.memoryEmbedding===embeddingDraft&&embeddingDraft.apiKey){config.memoryEmbedding=Object.assign({},embeddingDraft,{apiKey:'********'});if(typeof renderMemoryEmbedding==='function')renderMemoryEmbedding()}if(editRevision===configEditRevision)clearDirty();if(!silent)showSnackbar('配置已保存')}else{showSnackbar('保存失败'+(d.error?':'+d.error:''));return false}}
catch(e){showSnackbar('保存失败:'+e.message);return false}
finally{configSavePending=false}
return true;
}

async function refreshService(btn){
if(btn&&btn._pendingAction)return;
if(!await showConfirm('保存全部配置并立即生效。',{title:'保存并应用全部配置？',confirmText:'保存并应用'}))return;
return runButtonAction(btn,'应用中…',async function(){
if(!await saveConfig(true))return;
return reloadService('配置已保存并应用');
});
}

async function reloadService(successMessage){
try{var r=await api('/api/refresh',{method:'POST'});var d=await r.json();
if(d.ok){await loadChannelBindingTargets();renderChannels();showSnackbar(successMessage)}else showSnackbar('应用失败:'+(d.error||''));return d.ok}
catch(e){showSnackbar('应用失败:'+e.message);return false}
}

async function applyRobotConfig(index){
var robot=config.robots[index];if(!robot)throw new Error('智能体不存在');var name=(robot.name||'').trim(),previousName=robot._runtimeName||'';
markItemRefreshing('robots',name);try{var r=await api('/api/refresh-robot',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({previousName:previousName,name:name})});var d=await r.json();
if(!r.ok||!d.ok)throw new Error(d.error||'刷新失败');robot._runtimeName=name;await loadStarweaveSessions(false);await loadStarweaveTeams(false);await refreshChannelBindingTargets(false);return d}
finally{await loadItemRefreshStatus(false);renderRobots()}
}
async function refreshRobot(index){
var btn=typeof event!=='undefined'&&event.target?event.target.closest('button'):null;
var robot=config.robots[index];if(!robot)return;var name=(robot.name||'').trim();
if(itemOperationPending('robots',name)){showSnackbar(itemRefreshMessage('robots',name));return}
if(!await showConfirm('将保存当前配置并应用到智能体「'+name+'」。',{title:'保存并应用到智能体？',confirmText:'保存并应用'}))return;
if(btn){btn.disabled=true;btn.innerHTML='<span class="material-icons">hourglass_top</span>'}
var ok=await saveConfig(true);
if(!ok){if(btn){btn.disabled=false;btn.innerHTML='<span class="material-icons">refresh</span>'}return}
try{await applyRobotConfig(index);showSnackbar('配置已应用到智能体「'+name+'」')}
catch(e){showSnackbar('应用失败:'+e.message)}
finally{if(btn){btn.disabled=false;btn.innerHTML='<span class="material-icons">refresh</span>'}}
}

function taskStatusLabel(status){return {START:'未开始',IN_PROGRESS:'进行中',PENDING_CONFIRMATION:'待用户确认',COMPLETED:'已完成',CANCELLED:'已取消',SUSPENDED:'已挂起'}[status]||status||'未知'}
function taskStatusIcon(status){return {START:'radio_button_unchecked',IN_PROGRESS:'pending',PENDING_CONFIRMATION:'person_pin',COMPLETED:'check_circle',CANCELLED:'cancel',SUSPENDED:'pause_circle'}[status]||'help_outline'}
function taskClass(value){return normalized(value).replace(/_/g,'-')}
function taskDate(value){if(!value)return '—';var date=new Date(value);if(isNaN(date.getTime()))return String(value);return date.toLocaleString('zh-CN',{hour12:false})}
function taskRequestId(){return 'task-ui-'+Date.now().toString(36)+'-'+Math.random().toString(36).slice(2,10)}
function taskData(result){var data=result&&result.data!==undefined?result.data:result;if(data&&data.data!==undefined&&Object.keys(data).length<=3)data=data.data;return data||{}}
