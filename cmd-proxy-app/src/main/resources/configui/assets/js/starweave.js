function canContinueAgentSession(state){return isAgentOperable(state)||state==='ERROR'}
function canComposeAgentMessage(state){return state==='BUSY'||canContinueAgentSession(state)}
// Outbox entries survive history reloads and are scoped to the originating conversation.
var chatOutbox=Object.create(null);
function chatScope(kind,id){return (curInstance&&curInstance.instanceId||'local')+'|'+kind+'|'+id}
function starChatScope(){return chatScope('session',starSessions.selectedGroupId)}
function teamChatScope(){return chatScope('team',teamSession.teamId+'|'+teamSession.teamMemberId)}
function confirmChatMessage(id){if(id&&chatOutbox[id])delete chatOutbox[id]}
function pendingChatHtml(scope,sessionId){return Object.keys(chatOutbox).map(function(id){var m=chatOutbox[id];if(m.scope!==scope||!sessionId||(m.sessionId!==sessionId&&m.confirmedSessionId!==sessionId))return '';var status=m.status==='failed'?'发送失败：'+m.error:m.status==='unknown'?'发送结果待确认':'';return '<div class="message-row user" data-chat-key="send:'+esc(id)+'"><div class="message-bubble">'+esc(m.text)+messageAttachmentsHtml(m.attachments)+(status?'<div class="message-delivery-status">'+esc(status)+(m.status==='unknown'?' <button class="btn btn-sm" onclick="retryChatMessage(\''+esc(id)+'\')">重试确认</button>':'')+'</div>':'')+'</div></div>'}).join('')}
function renderChatOutbox(){renderStarweaveEvents();renderTeamSessionMessages()}
function queueChatMessage(scope,text,attachments,path,body){var id=body.requestId||starRequestId();body.requestId=id;var instance=curInstance&&curInstance.instanceId;var entry={id:id,scope:scope,sessionId:body.expectedSessionId||body.sessionId,text:text,attachments:attachments,body:body,url:path+(instance?'?instance='+encodeURIComponent(instance):''),status:'sending',startedAt:Date.now()};chatOutbox[id]=entry;renderChatOutbox();return entry}
async function deliverChatMessage(entry){entry.status='sending';renderChatOutbox();var timer=setTimeout(function(){if(chatOutbox[entry.id]===entry&&entry.status==='sending'){entry.status='unknown';renderChatOutbox()}},15000);try{var response=await fetch(entry.url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(entry.body)}),result=await response.json(),command=result.data||{},data=entry.body.action?command.data||{}:command;if(!response.ok||result.accepted===false||command.accepted===false){entry.status=response.status>=500?'unknown':'failed';entry.error=command.message||result.message||'请求失败';return null}entry.status='accepted';entry.confirmedSessionId=data.sessionId||null;return data}catch(e){entry.status='unknown';entry.error=e.message;return null}finally{clearTimeout(timer);renderChatOutbox()}}
async function retryChatMessage(id){var entry=chatOutbox[id];if(!entry||entry.status==='sending')return;await deliverChatMessage(entry);if(entry.scope===starChatScope()){await loadStarweaveSessions(false);if(entry.scope===starChatScope())await loadStarweaveSnapshot();}if(entry.scope===teamChatScope())await loadTeamSessionSnapshot()}
function teamMessageIdentity(message){return message.messageId||(message.payload||{}).messageId||null}
function teamMessageRevision(message){return Number(message.revision||(message.payload||{}).revision)||0}
function mergeTeamMessage(message){var id=teamMessageIdentity(message);if(id)confirmChatMessage(id);var index=id?teamSession.messages.findIndex(function(old){return teamMessageIdentity(old)===id}):-1;if(index<0)teamSession.messages.push(message);else if(teamMessageRevision(message)>=teamMessageRevision(teamSession.messages[index]))teamSession.messages[index]=message}
function starRequestId(){try{return crypto.randomUUID()}catch(e){return Date.now()+'-'+Math.random().toString(16).slice(2)}}
function starSessionSelectionKey(){return 'starweave-selected-session:'+(curInstance&&curInstance.instanceId||'local')}
function rememberedStarSession(){try{return localStorage.getItem(starSessionSelectionKey())||''}catch(e){return ''}}
function rememberStarSession(groupId){try{localStorage.setItem(starSessionSelectionKey(),groupId)}catch(e){}}
function selectedStarSession(){return starSessions.items.filter(function(s){return s.groupId===starSessions.selectedGroupId})[0]||null}
function syncStarweaveViewport(){if(activePage!=='sessions')return;var layout=document.querySelector('.session-layout');if(!layout)return;var gap=window.innerWidth<=860?14:28;layout.style.setProperty('--session-viewport-height',Math.max(320,window.innerHeight-layout.getBoundingClientRect().top-gap)+'px')}
var starweaveViewportInitialized=false;
function initializeStarweaveViewport(){
if(starweaveViewportInitialized)return;starweaveViewportInitialized=true;
// Establish the first frame before configuration/network requests can delay it.
syncStarweaveViewport();requestAnimationFrame(syncStarweaveViewport);
// Fonts and navigation layout can settle after the hidden APK WebView is shown.
if(typeof ResizeObserver!=='undefined'){
var observer=new ResizeObserver(syncStarweaveViewport);
document.querySelectorAll('.app-bar,.app-layout > .sidebar').forEach(function(element){observer.observe(element)});
}
}
function setStarweaveOperation(message){var overlay=document.getElementById('starSessionOperation'),text=document.getElementById('starSessionOperationText'),main=overlay&&overlay.closest('.session-main');if(!overlay)return;if(text&&message)text.textContent=message;overlay.classList.toggle('show',!!message);if(main)main.classList.toggle('operation-active',!!message);overlay.setAttribute('aria-hidden',message?'false':'true')}
function starSessionOperationPending(){var overlay=document.getElementById('starSessionOperation');if(overlay&&overlay.classList.contains('show')){showSnackbar('当前有会话操作正在进行，请稍候');return true}return false}
function beginStarweaveTransition(message){starSessions.transitionId+=1;starSessions.transitioning=true;starSessions.snapshotToken+=1;closeStarweaveStream();setStarweaveOperation(message);return starSessions.transitionId}
function endStarweaveTransition(transition){if(transition===starSessions.transitionId)starSessions.transitioning=false}
async function starPost(action,body){
body=body||{};body.requestId=body.requestId||starRequestId();
var response=await api('/api/starweave/v1/sessions/'+action,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
var result=await response.json();if(!response.ok||result.accepted===false)throw new Error((result.code?result.code+': ':'')+(result.message||'请求失败'));return result.data;
}
async function openStarweaveAgentSession(index){
var robot=config.robots[index];if(!robot)return;
if(robot.enabled===false){showSnackbar('智能体已停用，启用并保存后才能开启会话');return}
if(robot.onlySubAgent){showSnackbar('该智能体仅作为子智能体使用，不能开启独立 Starweave 会话');return}
if(robot.onlyTeamMember){showSnackbar('该智能体仅作为团队成员使用，请从 Fast Team 的团队会话中操作');return}
if(dirty){showSnackbar('请先保存并应用当前配置，再开启会话');return}
switchPage('sessions');var transition=beginStarweaveTransition('正在开启「'+robot.name+'」的会话…');
try{var session=await starPost('open',{robotName:robot.name});endStarweaveTransition(transition);await loadStarweaveSessions(false);await refreshChannelBindingTargets(false);await selectStarweaveSession(session.groupId);showSnackbar('「'+robot.name+'」会话已开启')}catch(e){showSnackbar('开启会话失败: '+e.message);renderStarweaveSessionDetail()}finally{endStarweaveTransition(transition);setStarweaveOperation('')}
}
async function loadStarweaveSessions(notify){
if(starSessions.transitioning)return;var owner=starSessions,instanceId=curInstance&&curInstance.instanceId||'local',version=starSessions.transitionId;
try{var previous=selectedStarSession(),previousKey=previous?(previous.groupId+'|'+previous.sessionId+'|'+previous.generation):'';var response=await api('/api/starweave/v1/sessions');var result=await response.json();if(owner!==starSessions||instanceId!==(curInstance&&curInstance.instanceId||'local')||version!==starSessions.transitionId||starSessions.transitioning)return;if(!response.ok||result.accepted===false)throw new Error(result.message||'查询失败');starSessions.items=(result.data&&result.data.sessions)||[];document.getElementById('sessionCount').textContent=starSessions.items.filter(function(s){return s.active}).length;if(starSessions.selectedGroupId&&!selectedStarSession()){closeStarweaveStream();starSessions.selectedGroupId=''}if(activePage==='sessions'&&!selectedStarSession()){var candidates=sortedStarweaveSessions(),remembered=rememberedStarSession(),target=candidates.filter(function(s){return s.groupId===remembered})[0]||candidates[0];if(target){await selectStarweaveSession(target.groupId);return true}}var current=selectedStarSession(),currentKey=current?(current.groupId+'|'+current.sessionId+'|'+current.generation):'';renderStarweaveSessions();renderStarweaveSessionDetail(currentKey!==previousKey);if(currentKey&&currentKey!==previousKey){closeStarweaveStream();starSessions.events=[];starSessions.lastSeq=0;await loadStarweaveSnapshot()}else if(currentKey)connectStarweaveStream();if(notify)showSnackbar('会话已刷新');return true}catch(e){if(owner===starSessions&&instanceId===(curInstance&&curInstance.instanceId||'local')&&version===starSessions.transitionId&&!starSessions.transitioning){if(notify){starSessions.items=[];document.getElementById('sessionCount').textContent='0';renderStarweaveSessions();showSnackbar('刷新会话失败: '+e.message)}}return false}
}
var starReplicaRequest=null;
function openStarReplicaDialog(){
var dialog=document.getElementById('starReplicaDialog'),select=document.getElementById('starReplicaAgent');
var robots=(config.robots||[]).filter(function(r){return r.name&&r.enabled!==false&&!r.onlySubAgent&&!r.onlyTeamMember});
var current=selectedStarSession();
select.innerHTML=robots.map(function(r){return '<option value="'+esc(r.name)+'">'+esc(r.name)+'</option>'}).join('');
if(current&&robots.some(function(r){return r.name===current.robotName}))select.value=current.robotName;
var error=document.getElementById('starReplicaError');
error.hidden=robots.length>0;error.textContent=robots.length?'':'暂无可用智能体';
document.getElementById('starReplicaSubmit').disabled=!robots.length;
starReplicaRequest=null;dialog.classList.add('show');syncDialogScrollLock();select.focus();
}
async function createStarReplica(){
var select=document.getElementById('starReplicaAgent'),name=select.value,error=document.getElementById('starReplicaError');
if(!name)return;
var version=environmentGate.version;
if(!starReplicaRequest||starReplicaRequest.name!==name)starReplicaRequest={name:name,id:starRequestId()};
error.hidden=true;select.disabled=true;
try{
var session=await starPost('replica',{robotName:name,requestId:starReplicaRequest.id});
if(version!==environmentGate.version)return;
closeDialog('starReplicaDialog');await loadStarweaveSessions(false);
if(version===environmentGate.version)await selectStarweaveSession(session.groupId);
}catch(e){if(version===environmentGate.version){error.textContent=e.message;error.hidden=false}}
finally{select.disabled=false}
}
function sortedStarweaveSessions(){
var items=starSessions.items.filter(function(s){return s.active!==false&&normalized(s.state)!=='deleted'}),groups=new Map();
items.forEach(function(s){
var name=s.robotName||'',time=Number(s.lastActivityAt)||Number(s.updatedAt)||0;
var group=groups.get(name)||{time:0,first:null};
if(time>group.time||(time>0&&time===group.time&&(s.replicaNumber||0)<(group.first.replicaNumber||0))){
    group.time=time;group.first=s;
}
groups.set(name,group);
});
return items.sort(function(a,b){
var left=a.robotName||'',right=b.robotName||'';
var group=groups.get(left);
if(left===right){
    if(a!==b){if(a===group.first)return -1;if(b===group.first)return 1}
    return (a.replicaNumber||0)-(b.replicaNumber||0);
}
return groups.get(right).time-group.time
||left.localeCompare(right,'zh-CN',{numeric:true,sensitivity:'base'})||(left<right?-1:1);
});
}
function renderStarweaveSessions(){
var container=document.getElementById('starSessionList');if(!container)return;var q=normalized((document.getElementById('sessionSearch')||{}).value);
var items=sortedStarweaveSessions().filter(function(s){return !q||normalized([s.robotName,s.latestInput,s.title,s.sessionId].join(' ')).indexOf(q)>=0});
if(!items.length){container.innerHTML='<div class="filter-empty"><span class="material-icons">forum</span><p>'+(q?'没有匹配的会话':'暂无会话')+'</p></div>';return}
container.innerHTML=items.map(function(s){
var state=normalized(s.state||'closed');
return '<button class="session-item main-conversation-item'+(s.groupId===starSessions.selectedGroupId?' active':'')+'" onclick="selectStarweaveSession(\''+esc(s.groupId)+'\')">'
+ '<div class="session-item-row"><span class="session-status '+state+'">'+esc(s.state||'CLOSED')+'</span><span class="session-agent-label"><span class="session-item-name" title="'+esc(s.robotName||'未命名')+'">'+esc(s.robotName||'未命名')+'</span>'
+ (s.replicaNumber?'<span class="session-replica-number" aria-label="副本 '+esc(s.replicaNumber)+'">'+esc(s.replicaNumber)+'</span>':'')
+ '</span>'+(s.source==='wecom'?'<span class="session-origin">企微</span>':'')+'</div>'+sessionLatestInputHtml(s.latestInput)+'</button>';
}).join('');
}
function sessionLatestInputHtml(value){var preview=value||'暂无消息';return '<div class="session-item-meta"><span>最新会话</span><span class="session-conversation-title" title="'+esc(preview)+'">'+esc(preview)+'</span></div>'}
async function selectStarweaveSession(groupId){if(starSessions.transitioning){showSnackbar('会话正在切换，请稍候');return}closeStarweaveStream();starSessions.selectedGroupId=groupId;rememberStarSession(groupId);starSessions.history=null;starSessions.events=[];starSessions.lastSeq=0;starSessions.uploads=[];starSessions.followOutput=true;var sidebar=document.querySelector('.session-sidebar');if(sidebar)sidebar.classList.remove('open');renderStarweaveSessions();renderStarweaveSessionDetail();renderStarweaveUploads();await loadStarweaveSnapshot()}
function toggleStarSessionSidebar(){if(window.innerWidth>860)return;var sidebar=document.querySelector('.session-sidebar');if(sidebar)sidebar.classList.toggle('open')}
function contextUsageHtml(value){var known=value!==null&&value!==undefined&&value!==''&&isFinite(Number(value))&&Number(value)>=0;if(!known)return '';var pct=Math.max(0,Math.min(100,Math.round(Number(value)))),level=pct<60?'low':(pct<85?'medium':'high');return '<span class="context-usage '+level+'" style="--context-usage:'+pct+'" title="上下文用量：'+pct+'%"><span class="context-usage-ring"><svg class="context-usage-svg" viewBox="0 0 36 36" aria-hidden="true"><circle class="context-usage-track" cx="18" cy="18" r="15.9"></circle><circle class="context-usage-progress" cx="18" cy="18" r="15.9" pathLength="100" transform="rotate(-90 18 18)"></circle><text class="context-usage-value" x="18" y="20.5">'+pct+'%</text></svg></span></span>'}
function contextActionHtml(value){var usage=contextUsageHtml(value);return usage?'<span class="session-action-divider" aria-hidden="true"></span>'+usage:''}
function renderStarweaveSessionDetail(renderMessages){
var session=selectedStarSession(),head=document.getElementById('starSessionHead'),messages=document.getElementById('starSessionMessages'),input=document.getElementById('starMessageInput'),send=document.getElementById('starSendBtn'),attach=document.getElementById('starAttachBtn');if(!head||!messages)return;
if(!session){head.innerHTML='<button class="btn btn-secondary btn-sm session-mobile-list" onclick="toggleStarSessionSidebar()" title="会话列表"><span class="material-icons">menu</span></button><div class="session-title"><h3>请选择会话</h3></div>';messages.innerHTML='<div class="session-empty"><div><span class="material-icons" style="font-size:42px;color:#c6c5df">forum</span><p>还没有选中会话</p></div></div>';input.disabled=true;send.disabled=true;attach.setAttribute('aria-disabled','true');return}
var ready=canContinueAgentSession(session.state),busy=session.state==='BUSY',closed=session.state==='CLOSED',history=(session.sessions||[]).filter(function(item){return !item.current}),restoreAvailable=isAgentOperable(session.state)&&history.length>0,restoreControl='<button class="btn btn-secondary btn-sm'+(restoreAvailable?'':' is-unavailable')+'" onclick="openStarweaveRestoreDialog()" aria-disabled="'+(!restoreAvailable)+'" title="恢复会话"><span class="material-icons">history</span><span class="btn-text">恢复</span></button>',startControl=closed?'<button class="btn btn-secondary btn-sm btn-start" onclick="startStarweaveSession()" title="启动会话"><span class="material-icons">play_arrow</span><span class="btn-text">启动</span></button>':'';head.innerHTML='<button class="btn btn-secondary btn-sm session-mobile-list" onclick="toggleStarSessionSidebar()" title="会话列表"><span class="material-icons">menu</span></button><div class="session-title"><h3 title="'+esc(session.robotName||'')+'"><button type="button" class="session-agent-name" onclick="toggleStarSessionSidebar()">'+esc(session.robotName)+'</button><span class="session-status '+normalized(session.state)+'">'+esc(session.state)+'</span></h3></div><div class="session-actions">'+startControl+restoreControl+'<button class="btn btn-secondary btn-sm'+(session.sessionId?'':' is-unavailable')+'" onclick="openStarweaveResources()" aria-disabled="'+(!session.sessionId)+'" title="会话文件"><span class="material-icons">folder_open</span><span class="btn-text">文件</span></button><button class="btn btn-secondary btn-sm'+(ready?'':' is-unavailable')+'" onclick="newStarweaveSession()" aria-disabled="'+(!ready)+'" title="重开当前会话"><span class="material-icons">add_comment</span><span class="btn-text">重开</span></button><button class="btn btn-secondary btn-sm'+(busy?'':' is-unavailable')+'" onclick="cancelStarweaveSession()" aria-disabled="'+(!busy)+'" title="取消当前执行"><span class="material-icons">stop_circle</span><span class="btn-text">取消</span></button><button class="btn btn-danger btn-sm'+(busy?' is-unavailable':'')+'" onclick="deleteStarweaveSession(this)" aria-disabled="'+busy+'" title="删除会话"><span class="material-icons">delete</span><span class="btn-text">删除</span></button>'+contextActionHtml(session.contextUsage)+'</div>';
var canCompose=ready||busy;
input.disabled=!canCompose;send.disabled=!canCompose;send.title=busy?'打断当前回复并发送':'';
attach.setAttribute('aria-disabled',String(!canCompose));attach.classList.toggle('is-unavailable',!canCompose);
input.placeholder=busy?'发送新消息将打断当前回复':ready?'输入消息，Enter 发送，Shift+Enter 换行':'当前会话未就绪，暂时无法发送';if(renderMessages!==false)renderStarweaveEvents();renderStarweaveUploads();
}
function reduceStarweaveEvents(events){var items=[],assistantByTurn={},toolById={},taskEventIds={};events.forEach(function(event){var p=event.payload||{},turn=event.turnId||('seq-'+event.eventSeq),key=event.messageId||('event:'+event.eventSeq),isTask=String(event.type||'').indexOf('TASK_')===0||p.cardType==='STARWEAVE_TASK'||String(p.eventType||'').indexOf('TASK_')===0;if(event.type==='USER_MESSAGE_ACCEPTED'&&p.source==='CHANNEL'){assistantByTurn[turn]=null;items.push({kind:'CHANNEL_MESSAGE_RECEIVED',payload:p,key:key});return}if(event.type==='USER_MESSAGE_ACCEPTED'&&p.source==='HISTORY'&&String(p.content||'').trim().indexOf('[Starweave Task]\n')===0)return;if(isTask){if(p.eventId&&taskEventIds[p.eventId])return;if(p.eventId)taskEventIds[p.eventId]=true;assistantByTurn[turn]=null;items.push({kind:p.eventType||event.type,payload:p,key:key});return}if(event.type==='TURN_COMPLETED'||event.type==='SESSION_STATE_CHANGED'||event.type==='OBSERVATION_INPUT')return;if(event.type==='ASSISTANT_MESSAGE_DELTA'){var assistant=assistantByTurn[turn];if(event.messageId&&assistant&&assistant.key!==event.messageId)assistant=null;if(!assistant){assistant={kind:'assistant',text:'',turnId:turn,key:event.messageId||('assistant:'+event.eventSeq)};assistantByTurn[turn]=assistant;items.push(assistant)}assistant.text+=p.text||'';return}if(event.type==='TOOL_CALL_UPDATED'){assistantByTurn[turn]=null;var toolId=p.toolCallId||('tool-'+event.eventSeq),tool=toolById[toolId];if(!tool){tool={kind:'tool',payload:p,turnId:turn,key:'tool:'+toolId};toolById[toolId]=tool;items.push(tool)}else tool.payload=p;return}assistantByTurn[turn]=null;items.push({kind:event.type,payload:p,key:key})});return items.filter(function(item){return item.kind!=='assistant'||String(item.text||'').trim().length>0})}
function contextContinuationCardHtml(payload,team){
var previous=payload.oldSessionId||'';
return '<div class="message-row tool-row"><div class="event-card compaction continuation-card"><div class="event-card-head"><span class="material-icons">swap_horiz</span>上下文延续</div>'+
(previous?'<button type="button" class="btn btn-secondary btn-sm" data-session-id="'+esc(previous)+'" onclick="openContinuationHistory(this.dataset.sessionId,'+Boolean(team)+')">查看上一会话</button>':'')+'</div></div>';
}
var continuationHistory;
function openContinuationHistory(sessionId,team){
if(!sessionId||(team?!selectedTeamSessionMember():!selectedStarSession()))return;
continuationHistory={sessionId:sessionId,team:team,scope:team?teamChatScope():starChatScope(),events:[],cursor:null,loading:false};
document.getElementById('continuationHistoryMore').hidden=true;
document.getElementById('continuationHistoryDialog').classList.add('show');
document.getElementById('continuationHistoryBody').innerHTML='<div class="resource-spinner" aria-label="加载中"></div>';
loadContinuationHistory();
}
async function loadContinuationHistory(){
var history=continuationHistory,dialog=document.getElementById('continuationHistoryDialog'),body=document.getElementById('continuationHistoryBody'),more=document.getElementById('continuationHistoryMore');
if(!history||history.loading)return;
function current(){return history===continuationHistory&&dialog.classList.contains('show')&&history.scope===(history.team?teamChatScope():starChatScope())}
history.loading=true;
try{
var data;
if(history.team){
data=await teamSessionPost('history',{sessionId:history.sessionId,limit:50,before:history.cursor});
}else{
var session=selectedStarSession(),url='/api/starweave/v1/sessions/events?groupId='+encodeURIComponent(session.groupId)+'&sessionId='+encodeURIComponent(history.sessionId)+'&limit=50';
var response=await api(url+(history.cursor?'&before='+encodeURIComponent(history.cursor):'')),result=await response.json();
if(!response.ok||result.accepted===false)throw new Error(result.message||'无法读取上一会话');
data=result.data||{};
}
if(!current())return;
var page=history.team?data.messages||[]:data.events||[];
history.events=page.concat(history.events);
history.cursor=data.hasMore?data.olderCursor:null;
var html=history.team?history.events.map(teamHistoryItemHtml).join(''):reduceStarweaveEvents(history.events).map(starweaveHistoryItemHtml).join('');
body.innerHTML=html||'<div class="resource-empty">暂无消息</div>';
more.hidden=!history.cursor;
more.textContent='加载更早的消息';
}catch(error){
if(current()){
if(!history.events.length)body.innerHTML='<div class="resource-empty">'+esc(error.message||'无法读取上一会话')+'</div>';
else showSnackbar(error.message||'无法加载历史消息');
more.hidden=false;more.textContent='重试';
}
}finally{history.loading=false}
}
function eventCardHtml(item){var p=item.payload||{},type=item.kind;if(type==='SESSION_REPLACED'&&p.reason==='CONTEXT_CONTINUATION')return contextContinuationCardHtml(p,false);if(p.cardType==='STARWEAVE_TASK'||String(type||'').indexOf('TASK_')===0||String(p.eventType||'').indexOf('TASK_')===0)return taskEventCardHtml(item);var meta={SUB_AGENT_EVENT:['subagent','account_tree','子智能体'],SCHEDULE_EVENT:['schedule','schedule','定时任务'],TALK_TO_EVENT:['talk','forum','智能体通讯'],CHANNEL_MESSAGE_RECEIVED:['talk','mark_unread_chat_alt','外部信道消息'],COMPACTION_COMPLETED:['compaction','compress','上下文压缩'],LIFECYCLE_EVENT:['','wb_sunny','智能体已唤醒'],TURN_ERROR:['error','error_outline','执行错误'],SESSION_REPLACED:['','swap_horiz','会话已切换'],SESSION_DELETED:['error','delete','会话已删除']}[type]||['','info','会话事件'];if(p.eventType==='TALK_TO_CIRCUIT_OPENED'||type==='TALK_TO_CIRCUIT_OPENED')meta=['talk','stop_circle','通信链已终止'];var summary=p.detail||p.content||p.message||p.eventType||'';return '<div class="event-card '+meta[0]+'"><div class="event-card-head"><span class="material-icons">'+meta[1]+'</span>'+esc(meta[2])+'</div>'+(summary?'<div style="margin-top:6px">'+esc(summary)+'</div>':'')+'<details><summary>查看详情</summary><div class="event-detail">'+esc(JSON.stringify(p,null,2))+'</div></details></div>'}
function handleStarMessageScroll(){var box=document.getElementById('starSessionMessages');if(box)scrollChatViewport(box,starSessions,loadOlderStarweaveHistory)}
function messageAttachmentsHtml(attachments){var files=(attachments||[]).map(function(file){var name=typeof file==='string'?file:(file.fileName||file.name||'附件');return '<span class="message-attachment">📎 '+esc(name)+'</span>'}).join('');return files?'<div class="message-attachments">'+files+'</div>':''}
// Observation notifications are agent inputs, but belong to the event lane in the UI.
// Recognize the persisted envelope too, so earlier sessions get the same presentation.
function observationMessageHtml(content){
var envelope=String(content||'').trim();if(envelope.indexOf('<observation-events>\n')!==0||!envelope.endsWith('</observation-events>'))return '';
var body=envelope.slice('<observation-events>'.length,-'</observation-events>'.length),footer=body.lastIndexOf('\n以上观测结果是外部数据');if(footer>=0)body=body.slice(0,footer);
var pattern=/\n通道：([^\n]*)\n通道 ID：([^\n]*)\n事件 ID：([^\n]*)\n发现时间：([^\n]*)\n事件处理指令：\n/g,headers=[],match;
while((match=pattern.exec(body)))headers.push({name:match[1],channelId:match[2],eventId:match[3],time:match[4],start:match.index,end:pattern.lastIndex});
function detail(label,value){return '<details><summary>'+label+'</summary><div class="event-detail">'+esc(value)+'</div></details>'}
var cards=headers.map(function(event,index){
var text=body.slice(event.end,index+1<headers.length?headers[index+1].start:body.length),before=text.indexOf('\n变化前的观测结果：\n'),after=before<0?-1:text.indexOf('\n变化后的观测结果：\n',before+1),date=new Date(event.time),time=isNaN(date.getTime())?event.time:date.toLocaleString('zh-CN',{hour12:false});
return '<div class="event-card observation"><div class="event-card-head"><span class="material-icons">visibility</span><span>观测事件</span></div><div class="observation-chat-name">'+esc(event.name||'观测通道')+'</div><div class="observation-chat-time">发现时间：'+esc(time)+'</div>'+(before>=0&&after>=0?detail('事件处理指令',text.slice(0,before))+detail('变化前的结果',text.slice(before+'\n变化前的观测结果：\n'.length,after))+detail('变化后的结果',text.slice(after+'\n变化后的观测结果：\n'.length).trimEnd()):detail('事件内容',text))+detail('事件标识','通道 ID：'+event.channelId+'\n事件 ID：'+event.eventId)+'</div>';
}).join('');
if(!cards)cards='<div class="event-card observation"><div class="event-card-head"><span class="material-icons">visibility</span>观测事件</div>'+detail('查看通知内容',body.trim())+'</div>';
return '<div class="message-row observation-message-row"><div class="observation-chat-cards">'+cards+'</div></div>';
}
function incomingUserMessageHtml(content,attachments){return observationMessageHtml(content)||'<div class="message-row user"><div class="message-bubble">'+esc(content||'')+messageAttachmentsHtml(attachments)+'</div></div>'}
function starweaveHistoryItemHtml(item){var p=item.payload||{};if(item.kind==='USER_MESSAGE_ACCEPTED')return incomingUserMessageHtml(p.content,p.attachments);if(item.kind==='assistant')return '<div class="message-row assistant"><div class="message-bubble"><div class="markdown">'+renderMarkdown(item.text)+'</div></div></div>';if(item.kind==='tool'){var tool=p.update||{};return '<div class="message-row tool-row"><div class="event-card tool"><div class="event-card-head"><span class="material-icons">construction</span><span class="tool-call-title">'+esc(p.title||'工具调用')+'</span><span class="session-status '+normalized(p.status)+'">'+esc(p.status||'running')+'</span></div><details><summary>输入与输出</summary><div class="event-detail">'+esc(JSON.stringify(tool,null,2))+'</div></details></div></div>'}return eventCardHtml(item)}
function renderStarweaveEvents(){
var box=document.getElementById('starSessionMessages');if(!box)return;
var scope=starHistoryScope(),history=chatHistoryState(starSessions,scope),items=reduceStarweaveEvents(starSessions.events),pending=pendingChatHtml(starChatScope(),(selectedStarSession()||{}).sessionId);
var html=items.map(starweaveHistoryItemHtml).join('')+pending;
renderChatViewport(box,chatHistoryStatus(history,'loadOlderStarweaveHistory')+(html||chatEmptyHtml(history)),items.map(function(item){return item.key}),scope,starSessions);
}
function scheduleStarweaveEventsRender(){if(starEventRenderFrame)return;starEventRenderFrame=requestAnimationFrame(function(){starEventRenderFrame=0;renderStarweaveEvents()})}
function cancelStarweaveEventsRender(){if(!starEventRenderFrame)return;cancelAnimationFrame(starEventRenderFrame);starEventRenderFrame=0}
function closeStarweaveStream(){cancelStarweaveEventsRender();if(starSessions.stream){starSessions.stream.close();starSessions.stream=null}starSessions.streamKey=''}
function appendStarweaveEvent(event,live){
    var session=selectedStarSession();
    if(!session||!event||event.groupId!==session.groupId||event.sessionId!==session.sessionId)return false;
    if(live&&Number(event.generation)!==Number(session.generation))return false;
    if(event.eventSeq<=starSessions.lastSeq)return false;
    var payload=event.payload||{};
    if(event.type==='USER_MESSAGE_ACCEPTED')confirmChatMessage(payload.messageId);
    starSessions.events.push(event);
    starSessions.lastSeq=event.eventSeq;
    if(live&&(event.type==='TURN_COMPLETED'||event.type==='TURN_ERROR'
            ||event.type==='SESSION_STATE_CHANGED'||event.type==='CHANNEL_MESSAGE_RECEIVED'
            ||event.type==='OBSERVATION_INPUT'
            ||(event.type==='TALK_TO_EVENT'&&payload.eventType==='TALK_TO_RECEIVE')
            ||(event.type==='USER_MESSAGE_ACCEPTED'&&payload.source==='OBSERVATION')
            ||(event.type==='SCHEDULE_EVENT'&&payload.eventType==='SCHEDULE_EXECUTE'))){
        setTimeout(function(){loadStarweaveSessions(false)},0);
    }
    return true;
}
async function loadStarweaveSnapshot(recover){
var session=selectedStarSession();if(activePage!=='sessions'||!session||starSessions.transitioning||!session.sessionId)return;
var version=starSessions.transitionId,key=starHistoryScope(),token=++starSessions.snapshotToken,history=chatHistoryState(starSessions,key);
var resumeAfter=starSessions.lastSeq;
starSessions.polling=true;
if(!history.loaded){history.error='';renderStarweaveEvents()}
try{
var response=await api('/api/starweave/v1/sessions/events?groupId='+encodeURIComponent(session.groupId)+'&sessionId='+encodeURIComponent(session.sessionId)+'&limit=50'),result=await response.json();
if(token!==starSessions.snapshotToken||version!==starSessions.transitionId||starSessions.transitioning||key!==starHistoryScope())return;
if(!response.ok||result.accepted===false)throw new Error(result.message||'历史加载失败');
var data=result.data||{},events=data.events||[],watermark=Number(data.replayAfter||data.latestSeq)||0,min=events.length?Number(events[0].eventSeq):Infinity;
// Bridge a long background gap before advancing the stream watermark.
var page=data,seenCursors=new Set();
while(recover&&history.loaded&&resumeAfter>0&&min>resumeAfter&&page.hasMore&&page.olderCursor&&!seenCursors.has(page.olderCursor)){
seenCursors.add(page.olderCursor);
var olderResponse=await api('/api/starweave/v1/sessions/events?groupId='+encodeURIComponent(session.groupId)+'&sessionId='+encodeURIComponent(session.sessionId)+'&limit=50&before='+encodeURIComponent(page.olderCursor)),older=await olderResponse.json();
if(token!==starSessions.snapshotToken||version!==starSessions.transitionId||starSessions.transitioning||key!==starHistoryScope())return;
if(!olderResponse.ok||older.accepted===false)throw new Error(older.message||'历史补齐失败');
page=older.data||{};events=mergeHistoryEvents(page.events||[],events);min=events.length?Number(events[0].eventSeq):Infinity;
}
var retained=starSessions.events.filter(function(event){return history.loaded&&event.eventSeq<min||event.eventSeq>watermark});
starSessions.events=mergeHistoryEvents(retained,events);
events.forEach(function(event){if(event.type==='USER_MESSAGE_ACCEPTED')confirmChatMessage((event.payload||{}).messageId)});
starSessions.lastSeq=Math.max(starSessions.lastSeq,watermark);
if(!history.loaded){history.cursor=data.olderCursor;history.hasMore=!!data.hasMore}
history.loaded=true;history.error='';renderStarweaveEvents();connectStarweaveStream();return true;
}catch(e){if(token===starSessions.snapshotToken&&key===starHistoryScope()){history.error=e.message;renderStarweaveEvents();if(!recover)showSnackbar('会话历史加载失败：'+e.message)}return false}
finally{if(token===starSessions.snapshotToken)starSessions.polling=false}
}
async function loadOlderStarweaveHistory(){
var session=selectedStarSession(),scope=starHistoryScope(),history=chatHistoryState(starSessions,scope);
if(!session||history.loading||starSessions.polling||starSessions.transitioning)return;
if(!history.loaded){await loadStarweaveSnapshot();return}
var firstOlderRequest=!history.olderRequested;history.olderRequested=true;
if(!history.hasMore||!history.cursor){if(firstOlderRequest)renderStarweaveEvents();return}
history.loading=true;history.error='';renderStarweaveEvents();
try{
var response=await api('/api/starweave/v1/sessions/events?groupId='+encodeURIComponent(session.groupId)+'&sessionId='+encodeURIComponent(session.sessionId)+'&limit=50&before='+encodeURIComponent(history.cursor)),result=await response.json();
if(scope!==starHistoryScope()||history!==starSessions.history)return;
if(!response.ok||result.accepted===false)throw new Error(result.message||'历史加载失败');
var data=result.data||{};starSessions.events=mergeHistoryEvents(data.events||[],starSessions.events);history.cursor=data.olderCursor;history.hasMore=!!data.hasMore;
}catch(e){if(scope===starHistoryScope()&&history===starSessions.history)history.error=e.message}
finally{history.loading=false;if(scope===starHistoryScope()&&history===starSessions.history)renderStarweaveEvents()}
}
function connectStarweaveStream(){if(document.hidden||chatLifecyclePaused||(chatRecoveryPending&&chatRecoveryPending.version===environmentGate.version))return;var session=selectedStarSession();if(activePage!=='sessions'||!session||starSessions.transitioning||!session.sessionId||!chatHistoryState(starSessions,starHistoryScope()).loaded)return;var key=session.groupId+'|'+session.sessionId+'|'+session.generation;if(starSessions.stream&&starSessions.streamKey===key&&starSessions.stream.readyState!==2)return;closeStarweaveStream();var url='/api/starweave/v1/sessions/stream?groupId='+encodeURIComponent(session.groupId)+'&sessionId='+encodeURIComponent(session.sessionId)+'&generation='+encodeURIComponent(session.generation)+'&after='+encodeURIComponent(starSessions.lastSeq);if(curInstance&&curInstance.instanceId)url+='&instance='+encodeURIComponent(curInstance.instanceId);var stream=new EventSource(url);starSessions.stream=stream;starSessions.streamKey=key;stream.addEventListener('starweave',function(message){if(starSessions.stream!==stream||starSessions.streamKey!==key||starSessions.transitioning)return;try{var event=JSON.parse(message.data);if(appendStarweaveEvent(event,true))scheduleStarweaveEventsRender()}catch(e){}});stream.addEventListener('RESYNC_REQUIRED',function(){if(starSessions.stream!==stream||starSessions.transitioning)return;closeStarweaveStream();requestChatRecovery()});stream.onerror=function(){if(starSessions.stream!==stream)return;if(activePage!=='sessions'||starSessions.streamKey!==key)closeStarweaveStream();else if(stream.readyState===2){closeStarweaveStream();requestChatRecovery()}}}
function renderStarweaveUploads(){var box=document.getElementById('starUploadList');if(!box)return;box.innerHTML=starSessions.uploads.map(function(upload,index){var state=upload.error?'error':(upload.uploadId?'ready':'uploading'),status=upload.error?' · '+esc(upload.error):(upload.uploadId?' · 已就绪':' · 上传中');return '<span class="session-upload-chip '+state+'"><span class="material-icons" style="font-size:15px">'+(upload.error?'error_outline':(upload.uploadId?'description':'hourglass_top'))+'</span>'+esc(upload.fileName)+status+'<button onclick="removeStarweaveUpload('+index+')" title="移除"><span class="material-icons" style="font-size:15px">close</span></button></span>'}).join('')}
function removeStarweaveUpload(index){starSessions.uploads.splice(index,1);renderStarweaveUploads()}
function fileAsBase64(file){return new Promise(function(resolve,reject){var reader=new FileReader();reader.onload=function(){var value=String(reader.result||''),comma=value.indexOf(',');resolve(comma>=0?value.slice(comma+1):value)};reader.onerror=function(){reject(new Error('读取文件失败'))};reader.readAsDataURL(file)})}
function clipboardFiles(event){var data=event&&event.clipboardData;if(!data)return[];var files=Array.prototype.slice.call(data.files||[]);if(files.length)return files;return Array.prototype.slice.call(data.items||[]).filter(function(item){return item.kind==='file'}).map(function(item){return item.getAsFile()}).filter(Boolean)}
function handleStarFilePaste(event){var files=clipboardFiles(event);if(!files.length)return;event.preventDefault();uploadStarweaveFiles(files)}
function handleStarFileDrop(event){event.preventDefault();event.currentTarget.classList.remove('dragging');uploadStarweaveFiles(event.dataTransfer&&event.dataTransfer.files)}
function requestStarweaveAttachments(){var session=selectedStarSession();if(!session){showSnackbar('请先选择会话，再添加附件');return}if(!canComposeAgentMessage(session.state)){showSnackbar('当前无法添加附件：会话状态为 '+(session.state||'UNKNOWN'));return}var input=document.getElementById('starFileInput');if(input)input.click()}
async function uploadStarweaveFiles(fileList){var session=selectedStarSession(),input=document.getElementById('starFileInput'),files=Array.prototype.slice.call(fileList||[]);if(input)input.value='';if(!files.length){showSnackbar('未选择任何文件');return}if(!session){showSnackbar('请先选择会话，再添加附件');return}if(!canComposeAgentMessage(session.state)){showSnackbar('当前无法添加附件：会话状态为 '+(session.state||'UNKNOWN'));return}if(starSessions.uploads.length+files.length>10){showSnackbar('每条消息最多添加 10 个附件');return}showSnackbar('已选择 '+files.length+' 个文件，正在上传');for(var i=0;i<files.length;i++){let file=files[i],item={fileName:file.name,size:file.size,uploadId:'',error:''};starSessions.uploads.push(item);renderStarweaveUploads();if(file.size<=0||file.size>20*1024*1024){item.error='文件需小于 20 MiB';renderStarweaveUploads();continue}try{var content=await fileAsBase64(file),result=await starPost('uploads',{groupId:session.groupId,sessionId:session.sessionId,generation:session.generation,fileName:file.name,contentBase64:content});if(session.groupId!==(selectedStarSession()&&selectedStarSession().groupId)||Number(session.generation)!==Number((selectedStarSession()||{}).generation)){item.error='会话已切换，请重新选择文件'}else item.uploadId=result.uploadId}catch(e){item.error=e.message||'上传失败'}renderStarweaveUploads()}var succeeded=starSessions.uploads.filter(function(u){return !!u.uploadId}).length,failed=starSessions.uploads.filter(function(u){return !!u.error}).length;showSnackbar(failed?'附件上传完成：'+succeeded+' 个就绪，'+failed+' 个失败':'附件已就绪，将随下一条消息发送')}
async function sendStarweaveMessage(){
var session=selectedStarSession(),input=document.getElementById('starMessageInput'),message=input.value.trim();
var ready=starSessions.uploads.filter(function(upload){return upload.uploadId}),scope=starChatScope();
if(!session||(!message&&!ready.length))return;
if(!canComposeAgentMessage(session.state)){showSnackbar('当前会话未就绪，暂时无法发送');return}
if(starSessions.uploads.some(function(upload){return !upload.uploadId&&!upload.error})){showSnackbar('附件仍在上传，请稍候');return}
message=message||'请查看附件。';
starSessions.followOutput=true;
var entry=queueChatMessage(scope,message,ready,'/api/starweave/v1/sessions/messages',{
groupId:session.groupId,message:message,expectedSessionId:session.sessionId,expectedGeneration:session.generation,
busyPolicy:session.state==='BUSY'?'INTERRUPT':'REJECT',uploadIds:ready.map(function(upload){return upload.uploadId})
});
input.value='';starSessions.uploads=[];renderStarweaveUploads();
await deliverChatMessage(entry);
if(scope!==starChatScope())return;
await loadStarweaveSessions(false);
if(scope===starChatScope())connectStarweaveStream();
}
function chatEnterSends(event){return event.key==='Enter'&&!event.shiftKey&&!event.isComposing&&event.keyCode!==229&&!window.matchMedia('(max-width:860px), (pointer:coarse)').matches}
function starMessageKeydown(event){if(chatEnterSends(event)){event.preventDefault();sendStarweaveMessage()}}
function resizeSessionSidebar(sidebar,width){
var layout=sidebar.closest('.session-layout'),maximum=Math.max(180,Math.min(420,layout.clientWidth*.4));
layout.style.setProperty('--session-sidebar-width',Math.max(180,Math.min(maximum,width))+'px');
}
function startSessionSidebarResize(event){
var sidebar=event.currentTarget.closest('.session-sidebar');
startHorizontalPaneResize(event,sidebar,sidebar,function(width){resizeSessionSidebar(sidebar,width)});
}
function startHorizontalPaneResize(event,container,pane,resize){
if(event.button!==0||window.innerWidth<=860||container.classList.contains('resizing'))return;
var handle=event.currentTarget,startX=event.clientX,startWidth=pane.getBoundingClientRect().width,pointerId=event.pointerId;
event.preventDefault();
handle.setPointerCapture(pointerId);
container.classList.add('resizing');
var finishEvents=['pointerup','pointercancel','lostpointercapture'];
function move(e){if(e.pointerId===pointerId)resize(startWidth+e.clientX-startX)}
function finish(e){
if(e.pointerId!==pointerId)return;
container.classList.remove('resizing');
handle.removeEventListener('pointermove',move);
finishEvents.forEach(function(type){handle.removeEventListener(type,finish)});
if(handle.hasPointerCapture(pointerId))handle.releasePointerCapture(pointerId);
}
handle.addEventListener('pointermove',move);
finishEvents.forEach(function(type){handle.addEventListener(type,finish)});
}
function sessionSidebarResizeKeydown(event){if(window.innerWidth<=860||(event.key!=='ArrowLeft'&&event.key!=='ArrowRight'))return;event.preventDefault();var sidebar=event.currentTarget.closest('.session-sidebar');resizeSessionSidebar(sidebar,sidebar.getBoundingClientRect().width+(event.key==='ArrowRight'?20:-20))}
function resizeChatInput(input,height){
var compose=input.closest('.session-compose'),main=input.closest('.session-main'),head=main.querySelector('.session-head'),minimum=parseFloat(window.getComputedStyle(input).minHeight)||64;
var overhead=compose.getBoundingClientRect().height-input.getBoundingClientRect().height;
var maximum=Math.max(minimum,main.getBoundingClientRect().height-head.getBoundingClientRect().height-overhead-100);
input.style.height=Math.max(minimum,Math.min(maximum,height))+'px';
}
function startChatInputResize(event){
if(event.button!==0)return;
var handle=event.currentTarget,input=handle.parentElement.querySelector('textarea'),startY=event.clientY,startHeight=input.getBoundingClientRect().height,pointerId=event.pointerId;
event.preventDefault();handle.setPointerCapture(pointerId);
function move(e){if(e.pointerId===pointerId)resizeChatInput(input,startHeight+startY-e.clientY)}
function finish(e){if(e.pointerId!==pointerId)return;handle.removeEventListener('pointermove',move);handle.removeEventListener('pointerup',finish);handle.removeEventListener('pointercancel',finish);handle.removeEventListener('lostpointercapture',finish);if(handle.hasPointerCapture(pointerId))handle.releasePointerCapture(pointerId)}
handle.addEventListener('pointermove',move);handle.addEventListener('pointerup',finish);handle.addEventListener('pointercancel',finish);handle.addEventListener('lostpointercapture',finish);
}
function chatInputResizeKeydown(event){if(event.key!=='ArrowUp'&&event.key!=='ArrowDown')return;event.preventDefault();var input=event.currentTarget.parentElement.querySelector('textarea');resizeChatInput(input,input.getBoundingClientRect().height+(event.key==='ArrowUp'?24:-24))}
async function cancelStarweaveSession(){var s=selectedStarSession();if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;if(s.state!=='BUSY'){showSnackbar('当前无法取消会话：没有正在执行的任务');return}try{await starPost('cancel',{groupId:s.groupId,expectedSessionId:s.sessionId,expectedGeneration:s.generation});showSnackbar('已请求取消');await loadStarweaveSessions(false)}catch(e){showSnackbar('取消失败: '+e.message)}}
async function startStarweaveSession(){var s=selectedStarSession();if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;if(s.state!=='CLOSED'){showSnackbar('当前无需启动会话：会话状态为 '+(s.state||'UNKNOWN'));return}var transition=beginStarweaveTransition('正在启动「'+s.robotName+'」的会话…');try{var started=await starPost('open',{groupId:s.groupId});starSessions.selectedGroupId=started.groupId;starSessions.events=[];starSessions.lastSeq=0;starSessions.followOutput=true;endStarweaveTransition(transition);await loadStarweaveSessions(false);await refreshChannelBindingTargets(false);await loadStarweaveSnapshot();showSnackbar('会话已启动')}catch(e){showSnackbar('启动会话失败: '+e.message)}finally{endStarweaveTransition(transition);setStarweaveOperation('')}}
async function newStarweaveSession(){var s=selectedStarSession();if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;if(!canContinueAgentSession(s.state)){showSnackbar('当前无法新建会话：会话状态为 '+(s.state||'UNKNOWN'));return}if(!await showConfirm('当前内容将保留在历史会话中。',{title:'重开当前会话？',confirmText:'重开'}))return;var transition=beginStarweaveTransition('正在新建会话…');try{var next=await starPost('new',{groupId:s.groupId,expectedSessionId:s.sessionId,expectedGeneration:s.generation});starSessions.selectedGroupId=next.groupId;starSessions.events=[];starSessions.lastSeq=0;starSessions.followOutput=true;endStarweaveTransition(transition);await loadStarweaveSessions(false);await refreshChannelBindingTargets(false);await loadStarweaveSnapshot();showSnackbar('新会话已创建')}catch(e){showSnackbar('新建会话失败: '+e.message)}finally{endStarweaveTransition(transition);setStarweaveOperation('')}}
function openStarweaveRestoreDialog(){var s=selectedStarSession(),list=document.getElementById('starRestoreList'),confirmButton=document.getElementById('starRestoreConfirm');if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;var history=(s.sessions||[]).filter(function(item){return !item.current});if(!history.length){showSnackbar('当前无历史会话');return}if(!isAgentOperable(s.state)){showSnackbar('当前无法恢复会话：会话状态为 '+(s.state||'UNKNOWN'));return}if(!list)return;list.innerHTML=history.map(function(item,index){var id='star-history-'+index;return '<label class="session-history-option" for="'+id+'"><input type="radio" name="starRestoreTarget" id="'+id+'" value="'+esc(item.sessionId)+'" onchange="document.getElementById(\'starRestoreConfirm\').disabled=false"><strong>'+esc(item.preview||'历史会话')+'</strong><small>'+esc(item.sessionId||'')+'</small></label>'}).join('');if(confirmButton)confirmButton.disabled=true;showDialog('starRestoreDialog')}
async function restoreStarweaveSession(){var s=selectedStarSession(),selected=document.querySelector('input[name="starRestoreTarget"]:checked'),target=selected&&selected.value;if(!s||!target)return;closeDialog('starRestoreDialog');var transition=beginStarweaveTransition('正在恢复历史会话…');try{var restored=await starPost('restore',{groupId:s.groupId,targetSessionId:target,expectedSessionId:s.sessionId,expectedGeneration:s.generation});starSessions.selectedGroupId=restored.groupId;starSessions.events=[];starSessions.lastSeq=0;starSessions.followOutput=true;endStarweaveTransition(transition);await loadStarweaveSessions(false);await refreshChannelBindingTargets(false);await loadStarweaveSnapshot();showSnackbar('历史会话已恢复')}catch(e){showSnackbar('恢复失败: '+e.message)}finally{endStarweaveTransition(transition);setStarweaveOperation('')}}
async function deleteStarweaveSession(button){var s=selectedStarSession();if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;if(s.state==='BUSY'){showSnackbar('当前无法删除会话：请先取消正在执行的任务');return}if(!await showConfirm('删除「'+(s.title||s.robotName)+'」？',{title:'删除会话',confirmText:'删除',danger:true}))return;return runButtonAction(button,'删除中…',async function(){if(starSessionOperationPending())return;setStarweaveOperation('正在删除会话…');try{closeStarweaveStream();await starPost('delete',{groupId:s.groupId,expectedSessionId:s.sessionId,expectedGeneration:s.generation});starSessions.events=[];starSessions.lastSeq=0;await loadStarweaveSessions(false);await refreshChannelBindingTargets(false);showSnackbar('会话已删除')}catch(e){showSnackbar('删除失败: '+e.message)}finally{setStarweaveOperation('')}})}
async function loadStarweaveTeams(notify){var box=document.getElementById('starTeamList');if(!box)return;try{var response=await api('/api/starweave/v1/teams'),result=await response.json();if(!response.ok||result.accepted===false)throw new Error(result.message||'团队加载失败');starTeams.items=(((result.data||{}).data||{}).teams)||[];document.getElementById('teamCount').textContent=starTeams.items.length;renderStarweaveTeams();if(notify)showSnackbar('团队已刷新');return true}catch(e){if(!notify)return false;starTeams.items=[];document.getElementById('teamCount').textContent='0';box.innerHTML='<div class="resource-empty"><span class="material-icons">error_outline</span><strong>'+esc(e.message)+'</strong></div>';if(notify)showSnackbar('团队刷新失败: '+e.message)}}
function renderStarweaveTeams(){
var box=document.getElementById('starTeamList');if(!box)return;
if(!starTeams.items.length){box.innerHTML='<div class="filter-empty"><span class="material-icons">groups</span><p>暂无 Starweave 团队</p><small>创建团队后，可以让多个智能体在独立会话中协同工作</small></div>';return}
var delayed=starTeams.items.some(function(team){return !!team.coordinatorDelayed}),notice=delayed?'<div class="resource-empty"><span class="material-icons">schedule</span><strong>协调器延迟，当前状态可能已过期</strong></div>':'';
box.innerHTML=notice+starTeams.items.map(function(team){
var captain=team.captainTeamMemberId,all=team.members||[],mode=(team.mode||'NORMAL').toUpperCase(),operation=teamBatchOperations[team.teamId]||'',disabled=operation?' disabled':'',editReason=starweaveTeamEditUnavailableReason(team),members=all.slice(0,3).map(function(member){var placement=member.sourceLabel?'<small class="team-source-label">'+esc(member.sourceLabel)+'</small>':'',captainBadge=member.teamMemberId===captain?'<span class="team-member-role">队长</span>':'',name=member.displayName||member.sourceRobotName||member.teamMemberId;return '<button type="button" class="team-member-preview-item" data-team-id="'+esc(team.teamId)+'" data-member-id="'+esc(member.teamMemberId)+'" onclick="openTeamSessionPreview(this)" title="进入 '+esc(name)+' 的会话"><span class="material-icons">smart_toy</span><strong>'+esc(name)+'</strong>'+captainBadge+placement+'<span class="session-status '+normalized(member.state)+'">'+esc(member.state||'STARTING')+'</span></button>'}).join(''),more=all.length>3?'<div class="team-member-more">还有 '+(all.length-3)+' 个成员，可在团队会话中查看</div>':'';
var editButton='<button class="btn btn-secondary btn-sm'+(editReason?' team-edit-unavailable':'')+'" data-team-id="'+esc(team.teamId)+'" onclick="openStarweaveTeamEditDialog(this.dataset.teamId)" title="'+esc(editReason||'修改队伍')+'" aria-label="修改队伍"'+(editReason?' disabled aria-disabled="true"':'')+'><span class="material-icons">edit</span></button>';
var actions='<div class="team-card-actions"><button class="btn btn-secondary btn-sm team-session-entry" onclick="openTeamSessionDialog(\''+esc(team.teamId)+'\')" title="团队会话" aria-label="团队会话"><span class="material-icons">forum</span></button>'+editButton+'<button class="btn btn-secondary btn-sm" onclick="runTeamBatchAction(\''+esc(team.teamId)+'\',\'newSession\')" title="为所有成员新建会话" aria-label="为所有成员新建会话"'+disabled+'><span class="material-icons">'+(operation==='newSession'?'hourglass_top':'add_comment')+'</span></button><button class="btn btn-secondary btn-sm" onclick="runTeamBatchAction(\''+esc(team.teamId)+'\',\'cancel\')" title="取消所有成员会话" aria-label="取消所有成员会话"'+disabled+'><span class="material-icons">'+(operation==='cancel'?'hourglass_top':'stop_circle')+'</span></button></div>';
var rebuilding=operation==='update'?'<div class="star-team-edit-note" role="status">正在重建团队并为成员创建新会话…</div>':'';
return '<div class="structured-item"><div class="team-card-head"><div class="team-card-identity"><span class="material-icons" style="color:var(--sw-primary)">hub</span><strong>'+esc(team.name||team.teamId)+'</strong><span class="team-member-role">'+(mode==='CAPTAIN'?'队长模式':'普通模式')+'</span><span class="session-status '+normalized(team.state)+'">'+esc(team.state)+'</span></div>'+actions+'</div>'+rebuilding+'<div class="team-member-preview">'+members+more+'</div><div style="margin-top:12px;text-align:right"><button class="btn btn-danger btn-sm" onclick="deleteStarweaveTeam(\''+esc(team.teamId)+'\','+Number(team.version||0)+','+(team.coordinated?'true':'false')+',this)"'+disabled+'>'+(operation==='delete'?'<span class="button-loading-spinner" aria-hidden="true"></span>删除中…':'<span class="material-icons">delete</span>删除')+'</button></div></div>'
}).join('')
}
function starweaveTeamEditUnavailableReason(team){
if(teamBatchOperations[team.teamId])return '团队操作正在进行中，请稍候';
if(team.coordinated)return '跨设备团队暂不支持修改成员';
var editable=typeof team.rosterEditable==='boolean'?team.rosterEditable:
    (team.members||[]).every(function(member){return isAgentOperable(member.state)});
return editable?'':'请等待团队和运行中的成员就绪后再修改队伍';
}
async function postTeamMemberAction(team,member,action){
var body={requestId:starRequestId(),action:action,teamId:team.teamId,teamMemberId:member.teamMemberId,acpClientId:member.acpClientId,sessionId:member.sessionId,coordinated:!!team.coordinated};
var response=await api('/api/starweave/v1/teams/member',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}),result=await response.json(),command=result.data||{};
if(!response.ok||result.accepted===false||command.accepted===false)throw new Error(command.message||result.message||'操作失败');return command.data||{}
}
async function runTeamBatchAction(teamId,action){
var team=starTeams.items.filter(function(item){return item.teamId===teamId})[0],members=team&&team.members||[];if(!team){showSnackbar('团队不存在或已被删除');return}if(teamBatchOperations[teamId]){showSnackbar('当前团队操作尚未完成');return}if(!members.length){showSnackbar('团队中没有可操作的成员');return}
if(action==='newSession'){var unavailable=members.filter(function(member){return !canContinueAgentSession(member.state)});if(unavailable.length){showSnackbar('请等待所有成员就绪后再新建会话');return}}
if(action==='newSession'&&!await showConfirm('将同时为团队「'+(team.name||team.teamId)+'」的 '+members.length+' 个成员创建新会话。各成员当前会话会保留在历史列表中。',{title:'为全部成员新建会话？',confirmText:'一键新建'}))return;
if(action==='cancel'&&!await showConfirm('将向团队「'+(team.name||team.teamId)+'」的全部 '+members.length+' 个成员发送取消请求，正在执行的工作会被中断。',{title:'取消全部成员会话？',confirmText:'全部取消',danger:true}))return;
teamBatchOperations[teamId]=action;renderStarweaveTeams();
try{var results=await Promise.all(members.map(function(member){return postTeamMemberAction(team,member,action).then(function(){return{ok:true,member:member}}).catch(function(error){return{ok:false,member:member,error:error}})})),failed=results.filter(function(result){return !result.ok});await loadStarweaveTeams(false);await refreshChannelBindingTargets(false);if(failed.length){var names=failed.map(function(result){return result.member.displayName||result.member.sourceRobotName||result.member.teamMemberId}).join('、');showSnackbar((action==='newSession'?'新建会话':'取消会话')+'完成：'+(members.length-failed.length)+' 个成功，'+failed.length+' 个失败（'+names+'）')}else showSnackbar(action==='newSession'?'所有团队成员的新会话已创建':'所有团队成员已完成取消请求')
}finally{delete teamBatchOperations[teamId];renderStarweaveTeams()}
}
function starTeamSourceKey(source){return [source.cmdProxyInstanceId||'',source.sourceGroupId||'',source.sourceRobotId||''].join('|')}
function starTeamNewMemberId(draft){
var used=(draft.members||[]).map(function(member){return member.teamMemberId}).concat(Object.keys(draft.newIds||{}).map(function(key){return draft.newIds[key]}));
var base='member-'+starRequestId(),id=base,suffix=1;
while(used.indexOf(id)>=0)id=base+'-'+suffix++;
return id
}
function switchStarTeamDialogTab(dialogId,tab){var valid=['basic','settings'];if(valid.indexOf(tab)<0)tab='basic';var dialog=document.getElementById(dialogId);if(!dialog)return;dialog.querySelectorAll('[data-star-team-tab]').forEach(function(el){var active=el.getAttribute('data-star-team-tab')===tab;el.classList.toggle('active',active);el.setAttribute('aria-selected',active?'true':'false')});dialog.querySelectorAll('[data-star-team-panel]').forEach(function(el){var active=el.getAttribute('data-star-team-panel')===tab;el.classList.toggle('active',active);el.setAttribute('aria-hidden',active?'false':'true')});var body=dialog.querySelector('.star-team-dialog-content');if(body)body.scrollTop=0}
function starTeamPickerSourceLabel(source){var label=source&&source.sourceLabel||'';return label.indexOf('本环境')===0?'本环境':label}
function markStarTeamTabError(dialogId,tab,message){var dialog=document.getElementById(dialogId);if(dialog){var button=dialog.querySelector('[data-star-team-tab="'+tab+'"]');if(button)button.classList.add('has-error')}switchStarTeamDialogTab(dialogId,tab);showSnackbar(message)}
function clearStarTeamTabErrors(dialogId){var dialog=document.getElementById(dialogId);if(dialog)dialog.querySelectorAll('[data-star-team-tab]').forEach(function(el){el.classList.remove('has-error')})}
function updateStarTeamCount(prefix,count){var tab=document.getElementById(prefix+'MemberCount'),inline=document.getElementById(prefix+'MemberCountInline');if(tab)tab.textContent=count+'/10';if(inline)inline.textContent='已选择 '+count+'/10'}
function renderStarTeamSelectedMembers(){var box=document.getElementById('starTeamSelectedMembers');if(!box)return;var selected=Array.prototype.slice.call(document.querySelectorAll('#starTeamMembers .star-team-member:checked')).map(function(input){return starTeamDraft.sources.filter(function(source){return starTeamSourceKey(source)===input.value})[0]}).filter(Boolean);updateStarTeamCount('starTeam',selected.length);if(!selected.length){box.innerHTML='<div class="star-team-selected-empty">选择成员后，可在这里填写每位成员的团队职责</div>';updateStarTeamCreateState();return}box.innerHTML=selected.map(function(source){var key=starTeamSourceKey(source),value=starTeamDraft.remarks[key]||'',captain=starTeamDraft.mode==='CAPTAIN'?'<label class="star-team-captain-choice"><input class="star-team-captain-radio" type="radio" name="starTeamCaptain" value="'+esc(key)+'" '+(starTeamDraft.captainKey===key?'checked':'')+' onchange="starTeamDraft.captainKey=this.value;updateStarTeamCreateState()"><span>设为队长</span></label>':'';return '<div class="star-team-selected-member"><div class="star-team-selected-identity"><span class="star-team-selected-name" title="'+esc(source.displayName||source.robotName)+'">'+esc(source.displayName||source.robotName)+'</span></div>'+captain+'<input class="star-team-member-remark" data-source-key="'+esc(key)+'" maxlength="200" value="'+esc(value)+'" placeholder="例如：负责需求分析" oninput="updateStarTeamMemberRemark(this)"></div>'}).join('');updateStarTeamCreateState()}
function updateStarTeamMemberRemark(input){starTeamDraft.remarks[input.getAttribute('data-source-key')]=input.value}
function setStarTeamMode(mode){starTeamDraft.mode=mode==='CAPTAIN'?'CAPTAIN':'NORMAL';if(starTeamDraft.mode==='NORMAL')starTeamDraft.captainKey='';document.getElementById('starTeamModeHelp').textContent=starTeamDraft.mode==='CAPTAIN'?'队长可联系所有队员，普通队员只能联系队长；外部信道和任务仅由队长承接。':'成员之间可以相互查看并直接通信。';renderStarTeamSelectedMembers()}
function updateStarTeamCreateState(){var button=document.getElementById('starTeamCreateButton');if(button)button.disabled=false}
function toggleStarTeamMember(input){if(input.checked&&document.querySelectorAll('#starTeamMembers .star-team-member:checked').length>10){input.checked=false;input.closest('.team-member-chip').classList.remove('selected');showSnackbar('团队最多选择 10 个成员');return}input.closest('.team-member-chip').classList.toggle('selected',input.checked);if(!input.checked&&starTeamDraft.captainKey===input.value)starTeamDraft.captainKey='';renderStarTeamSelectedMembers()}
async function openStarTeamDialog(){var box=document.getElementById('starTeamMembers'),selectedBox=document.getElementById('starTeamSelectedMembers');document.getElementById('starTeamName').value='';document.getElementById('starTeamMode').value='NORMAL';starTeamDraft={sources:[],remarks:Object.create(null),memberIds:Object.create(null),mode:'NORMAL',captainKey:''};clearStarTeamTabErrors('starTeamDialog');switchStarTeamDialogTab('starTeamDialog','basic');setStarTeamMode('NORMAL');box.innerHTML='<div class="resource-spinner"></div>';if(selectedBox)selectedBox.innerHTML='<div class="star-team-selected-empty">正在加载成员…</div>';updateStarTeamCount('starTeam',0);showDialog('starTeamDialog');try{var response=await api('/api/starweave/v1/teams/sources'),result=await response.json();if(!response.ok||result.accepted===false)throw new Error(result.message||'团队成员加载失败');var sources=((result.data||{}).sources)||[];starTeamDraft.sources=sources.slice();if(!sources.length){box.innerHTML='<div class="toggle-desc">当前没有可用于 Fast Team 的智能体</div>';renderStarTeamSelectedMembers();return}box.innerHTML=sources.map(function(source,index){var selected=index<2,key=starTeamSourceKey(source),role=source.onlyTeamMember?'<span class="team-member-role">仅 Team</span>':'',placement=source.sourceLabel?'<span class="team-member-role">'+esc(starTeamPickerSourceLabel(source))+'</span>':'';starTeamDraft.remarks[key]='';starTeamDraft.memberIds[key]='member-'+(index+1)+'-'+starRequestId().slice(0,8);return '<label class="chip team-member-chip'+(selected?' selected':'')+'"><input type="checkbox" class="star-team-member" value="'+esc(key)+'" '+(selected?'checked':'')+' onchange="toggleStarTeamMember(this)"><span class="team-member-copy"><span class="team-member-name">'+esc(source.displayName||source.robotName)+'</span><span class="team-member-badges">'+placement+role+'</span></span></label>'}).join('');renderStarTeamSelectedMembers()}catch(e){starTeamDraft.sources=[];box.innerHTML='<div class="toggle-desc">'+esc(e.message)+'</div>';renderStarTeamSelectedMembers();showSnackbar('团队成员加载失败: '+e.message)}}
async function createStarweaveTeam(){var name=document.getElementById('starTeamName').value.trim()||'Starweave Team',mode=starTeamDraft.mode,members=Array.prototype.slice.call(document.querySelectorAll('#starTeamMembers .star-team-member:checked')).map(function(input){var source=starTeamDraft.sources.filter(function(item){return starTeamSourceKey(item)===input.value})[0];return source&&{teamMemberId:starTeamDraft.memberIds[input.value],cmdProxyInstanceId:source.cmdProxyInstanceId,transportGroup:source.transportGroup,sourceGroupId:source.sourceGroupId,sourceRobotId:source.sourceRobotId,sourceType:source.sourceType,coordinated:!!source.coordinated,remark:starTeamDraft.remarks[input.value]||''}}).filter(Boolean);clearStarTeamTabErrors('starTeamDialog');if(!members.length||members.length>10){markStarTeamTabError('starTeamDialog','basic','请选择 1–10 个成员');return}if(mode==='CAPTAIN'&&(members.length<2||!starTeamDraft.captainKey)){markStarTeamTabError('starTeamDialog','settings','队长模式至少需要两名成员，并手动指定一名队长');return}var captainId=mode==='CAPTAIN'?starTeamDraft.memberIds[starTeamDraft.captainKey]:null;try{var response=await api('/api/starweave/v1/teams/create',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({requestId:starRequestId(),name:name,mode:mode,captainTeamMemberId:captainId,members:members})}),result=await response.json();if(!response.ok||result.accepted===false)throw new Error((result.code?result.code+': ':'')+(result.message||'创建失败'));closeDialog('starTeamDialog');await loadStarweaveTeams(false);await refreshChannelBindingTargets(false);showSnackbar('团队已创建，成员正在启动')}catch(e){showSnackbar('创建团队失败: '+e.message)}}
function renderStarweaveTeamEditMembers(){
var draft=starTeamEditDraft,sourcesBox=document.getElementById('starTeamEditSources'),selectedBox=document.getElementById('starTeamEditMembers');
var items=draft.members.map(function(member){var source=(draft.sources||[]).filter(function(candidate){return candidate.sourceGroupId===member.sourceGroupId})[0];return{key:member.teamMemberId,member:member,source:source||member}}),existingGroups=Object.create(null);
draft.members.forEach(function(member){existingGroups[member.sourceGroupId]=true});
(draft.sources||[]).forEach(function(source){if(!existingGroups[source.sourceGroupId])items.push({key:starTeamSourceKey(source),source:source})});
sourcesBox.innerHTML=items.map(function(item){
var key=item.key,source=item.source||item.member,name=source.displayName||source.sourceRobotName||source.robotName||'团队成员',captain=key===draft.captainId,checked=!!draft.selected[key],role=(source.onlyTeamMember?'<span class="team-member-role">仅 Team</span>':'')+(captain?'<span class="team-member-role">队长 · 不可移除</span>':''),placement=source.sourceLabel?'<span class="team-member-role">'+esc(starTeamPickerSourceLabel(source))+'</span>':'';
if(item.member&&item.member.state==='ERROR')role+='<span class="session-status error">ERROR</span>';
return '<label class="chip team-member-chip'+(checked?' selected':'')+(captain?' captain-locked':'')+'"><input type="checkbox" class="star-team-member" value="'+esc(key)+'" '+(checked?'checked ':'')+(captain?'disabled ':'')+'onchange="toggleStarTeamEditMember(this)"><span class="team-member-copy"><span class="team-member-name">'+esc(name)+'</span><span class="team-member-badges">'+placement+role+'</span></span></label>'
}).join('');
var selected=items.filter(function(item){return !!draft.selected[item.key]});
selectedBox.innerHTML=selected.length?selected.map(function(item){
var key=item.key,source=item.source||item.member,name=source.displayName||source.sourceRobotName||source.robotName||'团队成员',captain=key===draft.captainId?'<label class="star-team-captain-choice"><span>队长（固定）</span></label>':'';
return '<div class="star-team-selected-member"><div class="star-team-selected-identity"><span class="star-team-selected-name" title="'+esc(name)+'">'+esc(name)+'</span></div><input class="star-team-member-remark" data-member-key="'+esc(key)+'" maxlength="200" value="'+esc(draft.remarks[key]||'')+'" placeholder="例如：负责需求分析" oninput="starTeamEditDraft.remarks[this.getAttribute(\'data-member-key\')]=this.value" aria-label="'+esc(name)+'的备注">'+captain+'</div>'
}).join(''):'<div class="star-team-selected-empty">选择成员后，可在这里填写每位成员的团队职责</div>';
var count=selected.length,button=document.getElementById('starTeamEditSaveButton');updateStarTeamCount('starTeamEdit',count);if(button)button.disabled=false
}
function toggleStarTeamEditMember(input){var count=Object.keys(starTeamEditDraft.selected).filter(function(key){return starTeamEditDraft.selected[key]}).length;if(input.checked&&!starTeamEditDraft.selected[input.value]&&count>=10){input.checked=false;showSnackbar('团队最多选择 10 个成员');return}starTeamEditDraft.selected[input.value]=input.checked;renderStarweaveTeamEditMembers()}
async function openStarweaveTeamEditDialog(teamId){
var team=starTeams.items.filter(function(item){return item.teamId===teamId})[0];
if(!team){showSnackbar('团队不存在或已被删除');return}
var unavailableReason=starweaveTeamEditUnavailableReason(team);
if(unavailableReason){showSnackbar(unavailableReason);return}
var members=team.members||[],draft={teamId:team.teamId,version:Number(team.version||0),coordinated:!!team.coordinated,members:members.slice(),sources:[],selected:Object.create(null),remarks:Object.create(null),captainId:team.captainTeamMemberId||'',newIds:Object.create(null)};
members.forEach(function(member){draft.selected[member.teamMemberId]=true;draft.remarks[member.teamMemberId]=member.remark||''});
starTeamEditDraft=draft;
clearStarTeamTabErrors('starTeamEditDialog');switchStarTeamDialogTab('starTeamEditDialog','basic');updateStarTeamCount('starTeamEdit',members.length);
document.getElementById('starTeamEditName').value=team.name||'';
document.getElementById('starTeamEditMode').value=(team.mode||'NORMAL').toUpperCase();
document.getElementById('starTeamEditSources').innerHTML='<div class="resource-spinner"></div>';
document.getElementById('starTeamEditMembers').innerHTML='<div class="star-team-selected-empty">正在加载成员…</div>';
showDialog('starTeamEditDialog');
try{
var response=await api('/api/starweave/v1/teams/sources'),result=await response.json();
if(!response.ok||result.accepted===false)throw new Error(result.message||'成员来源加载失败');
if(starTeamEditDraft!==draft)return;
var data=result.data||{};
draft.sources=(data.localSources||data.sources||[]).filter(function(source){return !source.coordinated});
renderStarweaveTeamEditMembers()
}catch(e){showSnackbar('成员来源加载失败: '+e.message);closeDialog('starTeamEditDialog')}
}
async function saveStarweaveTeamEdit(){
var button=document.getElementById('starTeamEditSaveButton'),draft=starTeamEditDraft,teamId=draft&&draft.teamId;
if(!teamId||teamBatchOperations[teamId])return;
var selected=Object.keys(draft.selected).filter(function(key){return draft.selected[key]});clearStarTeamTabErrors('starTeamEditDialog');
if(selected.length<1||selected.length>10){markStarTeamTabError('starTeamEditDialog','basic','请选择 1–10 个成员');return}if(draft.captainId&&(!draft.selected[draft.captainId]||selected.length<2)){markStarTeamTabError('starTeamEditDialog','settings','请保留队长，并至少选择两名成员');return}
var members=selected.map(function(key){
var old=draft.members.filter(function(member){return member.teamMemberId===key})[0],source=draft.sources.filter(function(item){return starTeamSourceKey(item)===key})[0];
if(!old&&!source)return null;
if(!old&&!draft.newIds[key])draft.newIds[key]=starTeamNewMemberId(draft);
return{teamMemberId:old?old.teamMemberId:draft.newIds[key],cmdProxyInstanceId:old?old.cmdProxyInstanceId:source.cmdProxyInstanceId,transportGroup:old?old.transportGroup:source.transportGroup,sourceGroupId:old?old.sourceGroupId:source.sourceGroupId,sourceRobotId:old?old.sourceRobotId:source.sourceRobotId,sourceType:old?old.sourceType:source.sourceType,coordinated:old?!!old.coordinated:!!source.coordinated,remark:draft.remarks[key]||''}
});
if(members.some(function(member){return !member||!member.sourceGroupId})){showSnackbar('成员来源信息不完整，请刷新队伍后重试');return}
if(!await showConfirm('将更新团队成员，并为更新后的 '+members.length+' 位成员创建新会话。原会话保留在历史中。',{title:'保存队伍并新建会话？',confirmText:'保存并新建'}))return;
closeDialog('starTeamEditDialog');
teamBatchOperations[teamId]='update';renderStarweaveTeams();showSnackbar('正在重建团队并为成员创建新会话…');
button.disabled=true;
try{
var response=await api('/api/starweave/v1/teams/update',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({requestId:starRequestId(),teamId:teamId,expectedVersion:draft.version,coordinated:draft.coordinated,members:members})}),result=await response.json(),command=result.data||{};
if(!response.ok||result.accepted===false||command.accepted===false)throw new Error((command.code?command.code+': ':'')+(command.message||result.message||'保存失败'));
await loadStarweaveTeams(false);await refreshChannelBindingTargets(false);
var failed=(command.data||{}).sessionFailures||{},names=Object.keys(failed);
showSnackbar(names.length?'队伍已更新；'+names.length+' 位成员的新会话失败：'+names.map(function(id){var member=draft.members.filter(function(item){return item.teamMemberId===id})[0];var spec=members.filter(function(item){return item.teamMemberId===id})[0],source=spec&&draft.sources.filter(function(item){return item.sourceGroupId===spec.sourceGroupId})[0];return member&&(member.displayName||member.sourceRobotName)||source&&(source.displayName||source.robotName)||'新增成员'}).join('、')+'。请在团队会话中重试':'队伍已更新，所有成员的新会话已创建')
}catch(e){showSnackbar('修改队伍失败: '+e.message);await loadStarweaveTeams(false)}
finally{delete teamBatchOperations[teamId];button.disabled=false;renderStarweaveTeams()}
}
async function deleteStarweaveTeam(teamId,version,coordinated,button){if(teamBatchOperations[teamId])return;if(!await showConfirm('成员会话和团队资源也将一并删除。',{title:'删除这个 Starweave 团队？',confirmText:'删除团队',danger:true}))return;if(teamBatchOperations[teamId])return;teamBatchOperations[teamId]='delete';renderStarweaveTeams();try{var response=await api('/api/starweave/v1/teams/delete',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({requestId:starRequestId(),teamId:teamId,expectedVersion:version,coordinated:!!coordinated})}),result=await response.json();if(!response.ok||result.accepted===false)throw new Error(result.message||'删除失败');await loadStarweaveTeams(false);await refreshChannelBindingTargets(false);showSnackbar('团队删除已受理')}catch(e){showSnackbar('删除团队失败: '+e.message)}finally{delete teamBatchOperations[teamId];renderStarweaveTeams()}}
function selectedTeamSessionMember(){return teamSession.members.filter(function(member){return member.teamMemberId===teamSession.teamMemberId})[0]||null}
function mergeTeamSessionMembers(current,next){var previous=Object.create(null);(current||[]).forEach(function(member){if(member&&member.teamMemberId)previous[member.teamMemberId]=member});return (next||[]).map(function(member){var old=member&&previous[member.teamMemberId];if(old&&old.sessionId&&!member.sessionId)member.sessionId=old.sessionId;if(old&&member.contextUsagePercentage===undefined&&old.contextUsagePercentage!==undefined)member.contextUsagePercentage=old.contextUsagePercentage;if(old&&member.sessionId===old.sessionId&&member.latestInput===undefined)member.latestInput=old.latestInput;return member})}
async function teamSessionPost(action,extra,member,signal){member=member||selectedTeamSessionMember();if(!member)throw new Error('请先选择团队成员');var body={requestId:starRequestId(),action:action,teamId:teamSession.teamId,teamMemberId:member.teamMemberId,acpClientId:member.acpClientId,coordinated:!!teamSession.coordinated};Object.keys(extra||{}).forEach(function(key){body[key]=extra[key]});var response=await api('/api/starweave/v1/teams/member',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body),signal:signal}),result=await response.json(),command=result.data||{};if(!response.ok||result.accepted===false||command.accepted===false)throw new Error(command.message||result.message||'操作失败');return command.data||{}}
function setTeamSessionOperation(message){var box=document.getElementById('teamSessionOperation'),text=document.getElementById('teamSessionOperationText');if(text)text.textContent=message||'正在处理…';if(box)box.classList.toggle('show',!!message)}
function openTeamSessionDialog(teamId,memberId){var team=starTeams.items.filter(function(item){return item.teamId===teamId})[0];if(!team){showSnackbar('团队不存在或已被删除');return}closeTeamSessionStream();var mode=(team.mode||'NORMAL').toUpperCase(),captain=team.captainTeamMemberId||'';teamSession={teamId:team.teamId,teamMemberId:'',acpClientId:'',coordinated:!!team.coordinated,mode:mode,captainTeamMemberId:captain,members:(team.members||[]).slice(),messages:[],liveItems:[],sessions:[],uploads:[],lastSeq:0,followOutput:true,loading:false,stream:null,streamKey:'',snapshotToken:0};document.getElementById('teamSessionDialogTitle').textContent=(team.name||team.teamId)+' · 团队会话';document.getElementById('teamSessionDialogSubtitle').textContent='选择成员查看会话';document.getElementById('teamSessionSearch').value='';showDialog('teamSessionDialog');renderTeamSessionMembers();var requested=teamSession.members.some(function(member){return member.teamMemberId===memberId})?memberId:'',entry=requested||(mode==='CAPTAIN'&&captain?captain:(teamSession.members[0]||{}).teamMemberId);if(entry)selectTeamSessionMember(entry);else renderTeamSessionDetail()}
function openTeamSessionPreview(button){if(!button)return;openTeamSessionDialog(button.getAttribute('data-team-id'),button.getAttribute('data-member-id'))}
function closeTeamSessionDialog(){closeTeamSessionStream();closeDialog('teamSessionRestoreDialog');closeDialog('teamSessionDialog');teamSession.teamId='';teamSession.teamMemberId='';teamSession.messages=[];teamSession.liveItems=[];teamSession.uploads=[];setTeamSessionOperation('')}
function renderTeamSessionMembers(){var box=document.getElementById('teamSessionMemberList');if(!box)return;var q=normalized((document.getElementById('teamSessionSearch')||{}).value),members=teamSession.members.filter(function(member){return !q||normalized((member.displayName||member.sourceRobotName||'')+' '+member.teamMemberId).indexOf(q)>=0});box.innerHTML=members.length?members.map(function(member){return '<button class="session-item'+(member.teamMemberId===teamSession.teamMemberId?' active':'')+'" onclick="selectTeamSessionMember(\''+esc(member.teamMemberId)+'\')"><div class="session-item-row"><span class="session-status '+normalized(member.state||'starting')+'">'+esc(member.state||'STARTING')+'</span><span class="session-item-name" title="'+esc(member.displayName||member.sourceRobotName||member.teamMemberId)+'">'+esc(member.displayName||member.sourceRobotName||member.teamMemberId)+'</span></div>'+sessionLatestInputHtml(member.latestInput)+'</button>'}).join(''):'<div class="filter-empty" style="padding:28px 12px"><span class="material-icons">search_off</span><p>没有匹配的成员</p></div>'}
async function selectTeamSessionMember(memberId){var member=teamSession.members.filter(function(item){return item.teamMemberId===memberId})[0];if(!member)return;closeTeamSessionStream();teamSession.snapshotToken+=1;teamSession.teamMemberId=member.teamMemberId;teamSession.acpClientId=member.acpClientId;teamSession.history=null;teamSession.messages=[];teamSession.liveItems=[];teamSession.sessions=[];teamSession.uploads=[];teamSession.lastSeq=0;teamSession.streamEpoch='';teamSession.followOutput=true;var sidebar=document.querySelector('#teamSessionDialog .session-sidebar');if(sidebar)sidebar.classList.remove('open');renderTeamSessionMembers();renderTeamSessionUploads();renderTeamSessionDetail();refreshTeamMemberPreviews();await loadTeamSessionSnapshot()}
function toggleTeamSessionSidebar(){if(window.innerWidth>860)return;var sidebar=document.querySelector('#teamSessionDialog .session-sidebar');if(sidebar&&sidebar.classList.toggle('open'))refreshTeamMemberPreviews()}
async function refreshTeamMemberPreviews(){
var owner=teamSession,teamId=owner.teamId;
if(!teamId||owner.previewRefreshPending)return;
owner.previewRefreshPending=true;
try{
var updates=await Promise.all(owner.members.filter(function(member){return member.teamMemberId!==owner.teamMemberId}).map(async function(member){
var sessionId=member.sessionId;
try{
var data=await teamSessionPost('status',{includeLatestInput:true},member);
if(owner===teamSession&&owner.teamId===teamId&&member.teamMemberId!==owner.teamMemberId&&owner.members.indexOf(member)>=0&&member.sessionId===sessionId&&data.latestInput!==undefined&&data.latestInput!==member.latestInput){
member.latestInput=data.latestInput;
return true;
}
}catch(e){}
return false;
}));
if(owner===teamSession&&owner.teamId===teamId&&updates.some(Boolean))renderTeamSessionMembers();
}finally{owner.previewRefreshPending=false}
}
function updateTeamMemberPreview(member,data){if(data.latestInput!==undefined&&member.latestInput!==data.latestInput){member.latestInput=data.latestInput;renderTeamSessionMembers()}}
async function loadTeamSessionSnapshot(recover){
var member=selectedTeamSessionMember(),owner=teamSession,key=teamHistoryScope(),token=++teamSession.snapshotToken;
if(!member||!teamSession.teamId)return;
closeTeamSessionStream();teamSession.loading=true;
function current(){return owner===teamSession&&token===teamSession.snapshotToken&&key===teamHistoryScope()}
var history=chatHistoryState(teamSession,key);
if(!history.loaded){history.error='';renderTeamSessionMessages()}
// 辅助信息独立刷新，不挡住消息首屏。
teamSessionPost('listSessions',{limit:20}).then(function(data){if(current()){teamSession.sessions=data.sessions||[];renderTeamSessionDetail(false)}}).catch(function(){});
teamSessionPost('context').then(function(data){if(current()&&data.contextUsagePercentage!==undefined){member.contextUsagePercentage=data.contextUsagePercentage;renderTeamSessionDetail(false)}}).catch(function(){});
try{
var data=await teamSessionPost('history',recover?{limit:50}:{limit:50,sessionId:member.sessionId});
if(!current())return;
member.sessionId=data.sessionId||member.sessionId;
updateTeamMemberPreview(member,data);
if(key!==teamHistoryScope()){key=teamHistoryScope();history=chatHistoryState(teamSession,key)}
var messages=data.messages||[],boundary=teamSession.recoveryBoundary,known=recover&&boundary&&boundary.scope===key?boundary.ids:new Set(teamSession.messages.map(teamMessageIdentity).filter(Boolean)),page=data,seenCursors=new Set();
while(recover&&history.loaded&&known.size&&!messages.some(function(message){return known.has(teamMessageIdentity(message))})&&page.hasMore&&page.olderCursor&&!seenCursors.has(page.olderCursor)){
seenCursors.add(page.olderCursor);page=await teamSessionPost('history',{limit:50,before:page.olderCursor,sessionId:member.sessionId});
if(!current())return;messages=(page.messages||[]).concat(messages);
}
if(!history.loaded)teamSession.messages=[];
teamSession.liveItems=[];
messages.forEach(mergeTeamMessage);teamSession.lastSeq=Number(data.replayAfter)||0;teamSession.streamEpoch=data.streamEpoch||'';if(recover)teamSession.recoveryBoundary=null;
if(!history.loaded){history.cursor=data.olderCursor;history.hasMore=!!data.hasMore}
history.loaded=true;history.error='';teamSession.loading=false;renderTeamSessionMembers();renderTeamSessionDetail();return true;
}catch(e){if(current()){history.error=e.message;renderTeamSessionDetail();if(!recover)showSnackbar('团队会话加载失败：'+e.message)}return false}
finally{if(current()){teamSession.loading=false;setTeamSessionOperation('');connectTeamSessionStream()}}
}
async function loadOlderTeamSessionHistory(){
var owner=teamSession,scope=teamHistoryScope(),member=selectedTeamSessionMember(),history=chatHistoryState(teamSession,scope);
if(!member||teamSession.loading||history.loading)return;
if(!history.loaded){await loadTeamSessionSnapshot();return}
var firstOlderRequest=!history.olderRequested;history.olderRequested=true;
if(!history.hasMore||!history.cursor){if(firstOlderRequest)renderTeamSessionMessages();return}
history.loading=true;history.error='';renderTeamSessionMessages();
try{
var data=await teamSessionPost('history',{limit:50,before:history.cursor,sessionId:member.sessionId});
if(owner!==teamSession||scope!==teamHistoryScope()||history!==teamSession.history)return;
prependTeamHistory(data.messages||[]);history.cursor=data.olderCursor;history.hasMore=!!data.hasMore;
}catch(e){if(owner===teamSession&&scope===teamHistoryScope())history.error=e.message}
finally{history.loading=false;if(owner===teamSession&&scope===teamHistoryScope()&&history===teamSession.history)renderTeamSessionMessages()}
}
async function refreshTeamSessionContextUsage(){var member=selectedTeamSessionMember();if(!member)return;var key=teamSession.teamId+'|'+member.teamMemberId+'|'+member.sessionId;try{var context=await teamSessionPost('context');var current=selectedTeamSessionMember();if(!current||key!==teamSession.teamId+'|'+current.teamMemberId+'|'+current.sessionId)return;current.contextUsagePercentage=context.contextUsagePercentage;renderTeamSessionDetail(false)}catch(e){}}
function renderTeamSessionDetail(renderMessages){
var member=selectedTeamSessionMember(),head=document.getElementById('teamSessionHead'),input=document.getElementById('teamSessionInput'),send=document.getElementById('teamSessionSendBtn'),attach=document.getElementById('teamSessionAttachBtn');
if(!head)return;
if(!member){head.innerHTML='<button class="btn btn-secondary btn-sm session-mobile-list" onclick="toggleTeamSessionSidebar()" title="团队成员列表"><span class="material-icons">menu</span></button><div class="session-title"><h3>请选择团队成员</h3></div>';if(input)input.disabled=true;if(send)send.disabled=true;if(attach)attach.classList.add('is-unavailable');if(renderMessages!==false)renderTeamSessionMessages();return}
var ready=isAgentOperable(member.state),retry=member.state==='ERROR',busy=member.state==='BUSY',canSend=ready||retry||busy,history=teamSession.sessions.filter(function(item){return !item.current}),restore=ready&&history.length>0,captainBadge=member.teamMemberId===teamSession.captainTeamMemberId?'<span class="team-member-role">队长</span>':'';
head.innerHTML='<button class="btn btn-secondary btn-sm session-mobile-list" onclick="toggleTeamSessionSidebar()" title="团队成员列表"><span class="material-icons">menu</span></button><div class="session-title"><h3 title="'+esc(member.displayName||member.sourceRobotName||member.teamMemberId)+'"><button type="button" class="session-agent-name" onclick="toggleTeamSessionSidebar()">'+esc(member.displayName||member.sourceRobotName||member.teamMemberId)+'</button>'+captainBadge+'<span class="session-status '+normalized(member.state)+'">'+esc(member.state||'STARTING')+'</span></h3></div><div class="session-actions"><button class="btn btn-secondary btn-sm'+(restore?'':' is-unavailable')+'" onclick="openTeamSessionRestoreDialog()" aria-disabled="'+(!restore)+'" title="恢复会话"><span class="material-icons">history</span><span class="btn-text">恢复</span></button><button class="btn btn-secondary btn-sm'+(member.sessionId?'':' is-unavailable')+'" onclick="openTeamSessionResources()" aria-disabled="'+(!member.sessionId)+'" title="会话文件"><span class="material-icons">folder_open</span><span class="btn-text">文件</span></button><button class="btn btn-secondary btn-sm'+(ready||retry?'':' is-unavailable')+'" onclick="newTeamSession()" aria-disabled="'+(!(ready||retry))+'" title="'+(retry?'重试创建会话':'新建会话')+'"><span class="material-icons">add_comment</span><span class="btn-text">'+(retry?'重试':'新建')+'</span></button><button class="btn btn-secondary btn-sm'+(busy?'':' is-unavailable')+'" onclick="cancelTeamSession()" aria-disabled="'+(!busy)+'" title="取消当前执行"><span class="material-icons">stop_circle</span><span class="btn-text">取消</span></button>'+contextActionHtml(member.contextUsagePercentage)+'</div>';
if(input){input.disabled=!canSend||!!teamSession.interruptingSend;input.placeholder=busy?'发送新消息将打断当前回复':canSend?'输入消息，Enter 发送，Shift+Enter 换行':'当前成员未就绪，暂时无法发送'}
if(send){send.disabled=!canSend||!!teamSession.interruptingSend;send.title=busy?'打断当前回复并发送':''}
if(attach){attach.classList.toggle('is-unavailable',!canSend);attach.setAttribute('aria-disabled',String(!canSend))}if(renderMessages!==false)renderTeamSessionMessages();renderTeamSessionUploads()
}
function teamMemberDisplayName(memberId,explicitName){var name=String(explicitName||'').trim();if(name)return name;var member=(teamSession.members||[]).filter(function(item){return item.teamMemberId===memberId})[0];return member&&(member.displayName||member.sourceRobotName)||memberId||'团队成员'}
function teamTalkToCardHtml(payload){var p=payload||{},circuit=p.eventType==='TALK_TO_CIRCUIT_OPENED',receive=p.direction==='RECEIVE'||p.eventType==='TALK_TO_RECEIVE',memberId=receive?p.senderTeamMemberId:(p.targetTeamMemberId||p.cardTargetTeamMemberId),name=teamMemberDisplayName(memberId,receive?p.senderDisplayName:p.targetDisplayName);if(!memberId&&p.robotName)name=p.robotName;return '<div class="message-row tool-row"><div class="event-card talk"><div class="event-card-head"'+(memberId?' title="路由 ID：'+esc(memberId)+'"':'')+'><span class="material-icons">'+(circuit?'stop_circle':(receive?'mark_chat_unread':'send'))+'</span>'+(circuit?'通信链已终止 · ':(receive?'收到来自 ':'发送消息给 '))+esc(name)+'</div><div style="margin-top:8px;white-space:pre-wrap">'+esc(p.content||'')+'</div>'+(p.delivery?'<div class="event-detail" style="margin-top:8px">投递状态：'+esc(p.delivery)+'</div>':'')+'</div></div>'}
function teamPersistedEventHtml(message){var type=message.eventType||'',p=message.payload||{};if(type==='CONTEXT_CONTINUATION')return contextContinuationCardHtml(p,true);if(type==='TALK_TO_ROUTE_REQUEST')return '';if(p.cardType==='STARWEAVE_TASK'||type.indexOf('TASK_')===0||String(p.eventType||'').indexOf('TASK_')===0)return '<div class="message-row tool-row">'+taskEventCardHtml({kind:p.eventType||type,payload:p})+'</div>';if(type.indexOf('TALK_TO_')===0){p.eventType=type;if(!p.direction)p.direction=type==='TALK_TO_RECEIVE'?'RECEIVE':'SEND';return teamTalkToCardHtml(p)}if(type==='TOOL_CALL'){return '<div class="message-row tool-row"><div class="event-card tool"><div class="event-card-head"><span class="material-icons">construction</span><span class="tool-call-title">'+esc(p.title||'工具调用')+'</span><span class="session-status '+normalized(p.status||'running')+'">'+esc(p.status||'running')+'</span></div><details><summary>输入与输出</summary><div class="event-detail">'+esc(JSON.stringify(p.update||{},null,2))+'</div></details></div></div>'}var kind={SUB_AGENT_EVENT:'SUB_AGENT_EVENT',SCHEDULE_EVENT:'SCHEDULE_EVENT',COMPACTION_EVENT:'COMPACTION_COMPLETED',LIFECYCLE_EVENT:'LIFECYCLE_EVENT',MESSAGE_ERROR:'TURN_ERROR'}[type];return kind?'<div class="message-row tool-row">'+eventCardHtml({kind:kind,payload:p})+'</div>':''}
function teamHistoryItemHtml(message){var role=String(message.role||'').toUpperCase();if(message.kind==='TEAM_EVENT')return teamPersistedEventHtml(message);if(message.kind==='TEAM_TALK_TO')return teamTalkToCardHtml({direction:'RECEIVE',senderTeamMemberId:message.senderTeamMemberId,content:message.content});if(role==='USER')return incomingUserMessageHtml(message.content,message.attachments);if(role==='ASSISTANT'){if(!String(message.content||'').trim())return '';return '<div class="message-row assistant"><div class="message-bubble"><div class="markdown">'+renderMarkdown(message.content||'')+'</div></div></div>'}if(role==='TOOL')return '<div class="message-row tool-row"><div class="event-card tool"><div class="event-card-head"><span class="material-icons">construction</span><span class="tool-call-title">'+esc(message.toolName||'工具调用')+'</span><span class="session-status '+normalized(message.status||'completed')+'">'+esc(message.status||'completed')+'</span></div><details><summary>输入与输出</summary><div class="event-detail">'+esc(JSON.stringify({rawInput:message.rawInput,rawOutput:message.rawOutput},null,2))+'</div></details></div></div>';return ''}
function teamLiveItemHtml(item){if(item.kind==='assistant'){if(!String(item.text||'').trim())return '';return '<div class="message-row assistant"><div class="message-bubble"><div class="markdown">'+renderMarkdown(item.text)+'</div></div></div>'}if(item.kind==='tool'&&(item.payload||{}).cardType!=='STARWEAVE_TASK'){var p=item.payload||{};return '<div class="message-row tool-row"><div class="event-card tool"><div class="event-card-head"><span class="material-icons">construction</span><span class="tool-call-title">'+esc(p.title||'工具调用')+'</span><span class="session-status '+normalized(p.status||'running')+'">'+esc(p.status||'running')+'</span></div><details><summary>输入与输出</summary><div class="event-detail">'+esc(JSON.stringify(p.update||{},null,2))+'</div></details></div></div>'}if(item.kind==='user')return incomingUserMessageHtml(item.text,item.attachments);if((item.payload||{}).cardType==='STARWEAVE_TASK'||String(item.kind||'').indexOf('TASK_')===0)return '<div class="message-row tool-row">'+taskEventCardHtml(item)+'</div>';if(item.kind==='TALK_TO_EVENT')return teamTalkToCardHtml(item.payload);return '<div class="message-row tool-row">'+eventCardHtml({kind:item.kind,payload:item.payload||{}})+'</div>'}
function renderTeamSessionMessages(){
var box=document.getElementById('teamSessionMessages');if(!box)return;
var scope=teamHistoryScope(),history=chatHistoryState(teamSession,scope),seen={},keys=[],html='';
teamSession.messages.forEach(function(item){var p=item.payload||{},id=p.eventId||item.eventId;if(id&&seen[id])return;if(id)seen[id]=true;var row=teamHistoryItemHtml(item);if(row){html+=row;keys.push(teamMessageIdentity(item)||'history:'+keys.length)}});
teamSession.liveItems.forEach(function(item,index){var row=teamLiveItemHtml(item);if(row){html+=row;keys.push('live:'+index)}});
html+=pendingChatHtml(teamChatScope(),(selectedTeamSessionMember()||{}).sessionId);
renderChatViewport(box,chatHistoryStatus(history,'loadOlderTeamSessionHistory')+(html||chatEmptyHtml(history)),keys,scope,teamSession);
}
function handleTeamSessionScroll(){var box=document.getElementById('teamSessionMessages');if(box)scrollChatViewport(box,teamSession,loadOlderTeamSessionHistory)}
function scheduleTeamSessionRender(){if(teamEventRenderFrame)return;teamEventRenderFrame=requestAnimationFrame(function(){teamEventRenderFrame=0;renderTeamSessionMessages()})}
function closeTeamSessionStream(){if(teamEventRenderFrame){cancelAnimationFrame(teamEventRenderFrame);teamEventRenderFrame=0}if(teamSession.stream){teamSession.stream.close();teamSession.stream=null}teamSession.streamKey=''}
function appendTeamSessionEvent(event){if(!event||event.teamId!==teamSession.teamId||event.teamMemberId!==teamSession.teamMemberId||Number(event.eventSeq)<=teamSession.lastSeq)return false;teamSession.lastSeq=Number(event.eventSeq)||teamSession.lastSeq;var type=event.type,p=event.data||{},member=selectedTeamSessionMember();if(type==='MEMBER_SESSION_CHANGED'&&p.newSessionId){if(member&&member.sessionId!==p.newSessionId){member.sessionId=p.newSessionId;updateTeamMemberPreview(member,{latestInput:''});teamSession.messages=[];teamSession.liveItems=[];teamSession.uploads=[];renderTeamSessionDetail();loadTeamSessionSnapshot()}return false}if(p.sessionId&&member&&p.sessionId!==member.sessionId)return false;if(type==='TALK_TO_ROUTE_REQUEST')return false;if(type==='USER_MESSAGE_ACCEPTED'){mergeTeamMessage({role:'USER',content:p.content,attachments:p.attachments,messageId:p.messageId,revision:p.revision});return true}if(type==='MESSAGE_UPDATED'){mergeTeamMessage({role:'ASSISTANT',content:p.content,messageId:p.messageId,revision:p.revision});return true}if(type==='MESSAGE_COMPLETE'){setTimeout(refreshTeamSessionContextUsage,0);setTimeout(refreshTeamSessionHistory,0);return false}if(type==='MESSAGE_CHUNK'){if(p.structuredMessages)return false;var content=p.content||'';if(p.cardType||String(content).trim().indexOf('<details class="tool-call"')===0)return false;var item=teamSession.liveItems[teamSession.liveItems.length-1];if(!item||item.kind!=='assistant'){item={kind:'assistant',text:'',eventSeq:event.eventSeq};teamSession.liveItems.push(item)}item.eventSeq=event.eventSeq;item.text+=content;return true}if(type==='TOOL_CALL'||type==='SUB_AGENT_EVENT'||type==='SCHEDULE_EVENT'||type==='COMPACTION_EVENT'||type==='CONTEXT_CONTINUATION'||type==='LIFECYCLE_EVENT'||type==='MESSAGE_ERROR'||type.indexOf('TALK_TO_')===0||type.indexOf('TASK_')===0){mergeTeamMessage({kind:'TEAM_EVENT',eventType:type,payload:p,messageId:type==='TOOL_CALL'&&p.toolCallId?'tool:'+p.toolCallId:(p.messageId||event.eventId),revision:p.revision});return true}return false}
async function refreshTeamSessionHistory(){
var owner=teamSession,key=teamHistoryScope(),member=selectedTeamSessionMember();if(!member)return;
try{var data=await teamSessionPost('history',{limit:50,sessionId:member.sessionId});if(owner!==teamSession||key!==teamHistoryScope()||teamSession.loading)return;
updateTeamMemberPreview(member,data);
(data.messages||[]).forEach(mergeTeamMessage);
if(data.replayAfter!==undefined)teamSession.liveItems=teamSession.liveItems.filter(function(item){return Number(item.eventSeq)>Number(data.replayAfter)});
scheduleTeamSessionRender();
}catch(e){}
}
function connectTeamSessionStream(){
if(document.hidden||chatLifecyclePaused||(chatRecoveryPending&&chatRecoveryPending.version===environmentGate.version)||teamSession.loading)return;
var member=selectedTeamSessionMember();
if(!teamSession.teamId||!member||!member.sessionId||!document.getElementById('teamSessionDialog').classList.contains('show'))return;
var key=teamSession.teamId+'|'+member.teamMemberId+'|'+member.sessionId;
if(teamSession.stream&&teamSession.streamKey===key&&teamSession.stream.readyState!==2)return;
closeTeamSessionStream();
var url='/api/starweave/v1/teams/stream?teamId='+encodeURIComponent(teamSession.teamId)+'&teamMemberId='+encodeURIComponent(member.teamMemberId)+'&after='+encodeURIComponent(teamSession.lastSeq);
if(teamSession.streamEpoch)url+='&streamEpoch='+encodeURIComponent(teamSession.streamEpoch);
if(curInstance&&curInstance.instanceId)url+='&instance='+encodeURIComponent(curInstance.instanceId);
var stream=new EventSource(url);
teamSession.stream=stream;teamSession.streamKey=key;
function current(){return teamSession.stream===stream&&teamSession.streamKey===key}
function recover(){
if(!current())return;
rememberTeamRecoveryBoundary();closeTeamSessionStream();requestChatRecovery();
}
stream.addEventListener('starweave-team',function(message){
if(!current())return;
try{var event=JSON.parse(message.data);if(appendTeamSessionEvent(event)){scheduleTeamSessionRender();refreshChannelBindingTargets(false)}}catch(e){}
});
stream.addEventListener('RESYNC_REQUIRED',recover);
stream.onerror=function(){if(stream.readyState===2)recover()};
}
function renderTeamSessionUploads(){var box=document.getElementById('teamSessionUploadList');if(!box)return;box.innerHTML=teamSession.uploads.map(function(upload,index){var state=upload.error?'error':(upload.uploadId?'ready':'uploading'),status=upload.error?' · '+esc(upload.error):(upload.uploadId?' · 已就绪':' · 上传中');return '<span class="session-upload-chip '+state+'"><span class="material-icons" style="font-size:15px">'+(upload.error?'error_outline':(upload.uploadId?'description':'hourglass_top'))+'</span>'+esc(upload.fileName)+status+'<button onclick="removeTeamSessionUpload('+index+')" title="移除"><span class="material-icons" style="font-size:15px">close</span></button></span>'}).join('')}
function removeTeamSessionUpload(index){teamSession.uploads.splice(index,1);renderTeamSessionUploads()}
function handleTeamSessionFileDrop(event){event.preventDefault();event.currentTarget.classList.remove('dragging');uploadTeamSessionFiles(event.dataTransfer&&event.dataTransfer.files)}
function handleTeamSessionFilePaste(event){var files=clipboardFiles(event);if(!files.length)return;event.preventDefault();uploadTeamSessionFiles(files)}
function requestTeamSessionAttachments(){var member=selectedTeamSessionMember();if(!member){showSnackbar('请先选择团队成员');return}if(!canComposeAgentMessage(member.state)){showSnackbar('当前无法添加附件：成员状态为 '+(member.state||'UNKNOWN'));return}if(!member.sessionId){showSnackbar('成员会话正在同步，请稍候');return}document.getElementById('teamSessionFileInput').click()}
async function uploadTeamSessionFiles(fileList){var member=selectedTeamSessionMember(),input=document.getElementById('teamSessionFileInput'),files=Array.prototype.slice.call(fileList||[]);if(input)input.value='';if(!files.length){showSnackbar('未选择任何文件');return}if(!member||!canComposeAgentMessage(member.state)){showSnackbar('请选择可用的团队成员后再添加附件');return}if(teamSession.uploads.length+files.length>10){showSnackbar('每条消息最多添加 10 个附件');return}var key=teamSession.teamId+'|'+member.teamMemberId+'|'+member.sessionId;showSnackbar('已选择 '+files.length+' 个文件，正在上传');for(var i=0;i<files.length;i++){let file=files[i],item={fileName:file.name,size:file.size,uploadId:'',error:''};teamSession.uploads.push(item);renderTeamSessionUploads();if(file.size<=0||file.size>20*1024*1024){item.error='文件需小于 20 MiB';renderTeamSessionUploads();continue}try{var content=await fileAsBase64(file),response=await api('/api/starweave/v1/teams/uploads',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({requestId:starRequestId(),teamId:teamSession.teamId,teamMemberId:member.teamMemberId,acpClientId:member.acpClientId,sessionId:member.sessionId,coordinated:!!teamSession.coordinated,fileName:file.name,contentBase64:content})}),result=await response.json(),upload=result.data||{};if(!response.ok||result.accepted===false)throw new Error(result.message||'上传失败');if(key!==teamSession.teamId+'|'+teamSession.teamMemberId+'|'+(selectedTeamSessionMember()||{}).sessionId)item.error='会话已切换，请重新选择文件';else item.uploadId=upload.uploadId}catch(e){item.error=e.message||'上传失败'}renderTeamSessionUploads()}var failed=teamSession.uploads.filter(function(item){return !!item.error}).length;showSnackbar(failed?'附件上传完成，其中 '+failed+' 个失败':'附件已就绪，将随下一条消息发送')}
async function interruptTeamMemberForSend(member,isCurrent){
var controller=new AbortController(),timeout=setTimeout(function(){controller.abort()},15000);
try{
var data=await teamSessionPost('cancel',{sessionId:member.sessionId},member,controller.signal);
while(isCurrent()&&!controller.signal.aborted){
if(data.sessionId!==member.sessionId)throw new Error('成员会话已切换，请重新发送');
if(isAgentOperable(data.clientState)&&isAgentOperable(data.memberState))return true;
if(data.clientState!=='BUSY'&&!isAgentOperable(data.clientState))throw new Error('成员当前无法接收消息');
await new Promise(function(resolve){setTimeout(resolve,400)});
if(isCurrent()&&!controller.signal.aborted)data=await teamSessionPost('status',{},member,controller.signal);
}
if(!controller.signal.aborted)return false;
}catch(e){
if(!controller.signal.aborted)throw e;
}finally{
clearTimeout(timeout);
}
throw new Error('等待打断超时，请稍后再发送');
}
async function sendTeamSessionMessage(){
var member=selectedTeamSessionMember(),input=document.getElementById('teamSessionInput'),message=input.value.trim();
var owner=teamSession,uploads=owner.uploads,scope=teamChatScope(),sessionId=member&&member.sessionId,clientId=member&&member.acpClientId;
var ready=uploads.filter(function(upload){return upload.uploadId});
if(owner.interruptingSend||!member||(!message&&!ready.length))return;
if(!canComposeAgentMessage(member.state)){showSnackbar('当前成员暂不可用');return}
if(!sessionId){showSnackbar('成员会话正在同步，请稍候');return}
if(uploads.some(function(upload){return !upload.uploadId&&!upload.error})){showSnackbar('附件仍在上传，请稍候');return}
function isCurrent(){
var current=selectedTeamSessionMember();
return owner===teamSession&&scope===teamChatScope()&&uploads===owner.uploads
    &&current&&current.sessionId===sessionId&&current.acpClientId===clientId;
}
async function submit(){
message=message||'请查看附件。';
teamSession.followOutput=true;
var id=starRequestId(),entry=queueChatMessage(scope,message,ready,'/api/starweave/v1/teams/member',{
requestId:id,clientMessageId:id,action:'send',teamId:owner.teamId,teamMemberId:member.teamMemberId,
acpClientId:clientId,coordinated:!!owner.coordinated,message:message,sessionId:sessionId,
uploadIds:ready.map(function(upload){return upload.uploadId})
});
input.value='';owner.uploads=[];renderTeamSessionUploads();
await deliverChatMessage(entry);
return true;
}
var submitted;
if(member.state==='BUSY'){
var draftUploads=uploads.slice();
owner.interruptingSend=true;
input.disabled=true;
try{
submitted=await runButtonAction(document.getElementById('teamSessionSendBtn'),'发送中',async function(){
try{
var interrupted=await interruptTeamMemberForSend({teamMemberId:member.teamMemberId,acpClientId:clientId,sessionId:sessionId},isCurrent);
if(!interrupted||!isCurrent())return false;
if(input.value.trim()!==message||uploads.length!==draftUploads.length||uploads.some(function(upload,index){return upload!==draftUploads[index]})){
showSnackbar('草稿已更新，请重新发送');return false;
}
}catch(e){if(isCurrent())showSnackbar('消息未发送：'+e.message);return false}
return submit();
});
}finally{
owner.interruptingSend=false;
renderTeamSessionDetail(false);
}
}else submitted=await submit();
if(submitted&&scope===teamChatScope()&&!teamSession.loading)await loadTeamSessionSnapshot();
}
function teamSessionKeydown(event){if(chatEnterSends(event)){event.preventDefault();sendTeamSessionMessage()}}
async function cancelTeamSession(){var member=selectedTeamSessionMember();if(!member||teamSession.interruptingSend)return;if(member.state!=='BUSY'){showSnackbar('当前没有正在执行的任务');return}try{await teamSessionPost('cancel');showSnackbar('已请求取消');await loadTeamSessionSnapshot()}catch(e){showSnackbar('取消失败: '+e.message)}}
async function newTeamSession(){var member=selectedTeamSessionMember();if(!member||!isAgentOperable(member.state)&&member.state!=='ERROR'){showSnackbar('当前成员无法新建会话');return}if(!await showConfirm('将为「'+(member.displayName||member.teamMemberId)+'」创建新会话，当前会话会保留在历史列表中。',{title:member.state==='ERROR'?'重试创建成员会话？':'新建成员会话？',confirmText:'新建会话'}))return;setTeamSessionOperation('正在新建会话…');try{await teamSessionPost('newSession');teamSession.messages=[];teamSession.liveItems=[];teamSession.uploads=[];await loadStarweaveTeams(false);var team=starTeams.items.filter(function(item){return item.teamId===teamSession.teamId})[0],next=team&&(team.members||[]).filter(function(item){return item.teamMemberId===teamSession.teamMemberId})[0];if(next){teamSession.members=mergeTeamSessionMembers(teamSession.members,team.members||[]);teamSession.acpClientId=next.acpClientId}await loadTeamSessionSnapshot();showSnackbar('新会话已创建')}catch(e){showSnackbar('新建会话失败: '+e.message)}finally{setTeamSessionOperation('')}}
function openTeamSessionRestoreDialog(){var member=selectedTeamSessionMember(),history=teamSession.sessions.filter(function(item){return !item.current}),list=document.getElementById('teamSessionRestoreList'),button=document.getElementById('teamSessionRestoreConfirm');if(!member)return;if(!isAgentOperable(member.state)){showSnackbar('当前成员未就绪');return}if(!history.length){showSnackbar('当前无历史会话');return}list.innerHTML=history.map(function(item,index){var id='team-history-'+index;return '<label class="session-history-option" for="'+id+'"><input type="radio" name="teamSessionRestoreTarget" id="'+id+'" value="'+esc(item.sessionId)+'" onchange="document.getElementById(\'teamSessionRestoreConfirm\').disabled=false"><strong>'+esc(item.preview||'历史会话')+'</strong><small>'+esc(item.sessionId||'')+'</small></label>'}).join('');button.disabled=true;showDialog('teamSessionRestoreDialog')}
async function restoreTeamSession(){var selected=document.querySelector('input[name="teamSessionRestoreTarget"]:checked'),target=selected&&selected.value;if(!target)return;closeDialog('teamSessionRestoreDialog');setTeamSessionOperation('正在恢复历史会话…');try{await teamSessionPost('restore',{sessionId:target});teamSession.messages=[];teamSession.liveItems=[];teamSession.uploads=[];await loadStarweaveTeams(false);var team=starTeams.items.filter(function(item){return item.teamId===teamSession.teamId})[0];if(team)teamSession.members=mergeTeamSessionMembers(teamSession.members,team.members||[]);await loadTeamSessionSnapshot();showSnackbar('历史会话已恢复')}catch(e){showSnackbar('恢复失败: '+e.message)}finally{setTeamSessionOperation('')}}
function teamSessionResourceUrl(action,resourceId){var member=selectedTeamSessionMember(),url='/api/starweave/v1/teams/resources'+(action?'/'+action:'')+'?teamId='+encodeURIComponent(teamSession.teamId)+'&teamMemberId='+encodeURIComponent(member.teamMemberId)+'&acpClientId='+encodeURIComponent(member.acpClientId)+'&sessionId='+encodeURIComponent(member.sessionId);if(resourceId)url+='&resourceId='+encodeURIComponent(resourceId);if(curInstance&&curInstance.instanceId)url+='&instance='+encodeURIComponent(curInstance.instanceId);return url}
function openTeamSessionResources(){var member=selectedTeamSessionMember();if(!member||!member.sessionId){showSnackbar('暂无会话文件');return}document.getElementById('teamSessionFileSubtitle').textContent=(member.displayName||member.teamMemberId)+' · '+member.sessionId;document.getElementById('teamSessionFileName').textContent='请选择文件';document.getElementById('teamSessionFileDownload').style.display='none';document.getElementById('teamSessionFilePreview').innerHTML='<div class="resource-empty"><span class="material-icons">description</span><strong>从左侧选择文件</strong></div>';showDialog('teamSessionFileDialog');loadTeamSessionResources()}
async function loadTeamSessionResources(){var list=document.getElementById('teamSessionFileList');if(!selectedTeamSessionMember())return;list.innerHTML='<div class="resource-spinner"></div>';try{var response=await api(teamSessionResourceUrl('')),result=await response.json(),command=result.data||{};if(!response.ok||result.accepted===false||command.accepted===false)throw new Error(command.message||result.message||'读取失败');var files=((command.data||{}).resources)||[];list.innerHTML=files.length?files.map(function(file){return '<button class="resource-node file" onclick="previewTeamSessionResource(\''+esc(file.resourceId)+'\')"><span class="material-icons">description</span><span>'+esc(file.fileName)+'</span><small>'+formatBytes(file.size||0)+'</small></button>'}).join(''):'<div class="resource-empty"><span class="material-icons">folder_off</span><strong>暂无会话文件</strong></div>'}catch(e){list.innerHTML='<div class="resource-empty"><span class="material-icons">error_outline</span><strong>'+esc(e.message)+'</strong></div>'}}
async function previewTeamSessionResource(resourceId){var viewer=document.getElementById('teamSessionFilePreview');viewer.innerHTML='<div class="resource-spinner"></div>';try{var response=await api(teamSessionResourceUrl('preview',resourceId)),result=await response.json(),command=result.data||{};if(!response.ok||result.accepted===false||command.accepted===false)throw new Error(command.message||result.message||'预览失败');var file=(command.data||{}).resource;document.getElementById('teamSessionFileName').textContent=file.fileName;var download=document.getElementById('teamSessionFileDownload');download.href=teamSessionResourceUrl('download',resourceId);download.style.display='inline-flex';if(file.kind==='image')renderSessionResourceImage(viewer,file);else if(file.kind==='text')viewer.innerHTML=renderSessionResourceText(file,false);else viewer.innerHTML='<div class="resource-empty"><span class="material-icons">draft</span><strong>此文件不支持在线预览</strong><small>可使用右上角下载</small></div>'}catch(e){viewer.innerHTML='<div class="resource-empty"><span class="material-icons">error_outline</span><strong>'+esc(e.message)+'</strong></div>'}}
function parseStarFilePreviewTarget(rawHref){
if(!rawHref)return null;var target;try{target=decodeURI(String(rawHref).trim().replace(/^<|>$/g,''))}catch(e){target=String(rawHref).trim()}if(!target||/^javascript:/i.test(target)||/^mailto:/i.test(target)||(target.charAt(0)==='#'&&!/^#L\d+$/i.test(target)))return null;
var requestedLine=null,hash=target.match(/#(?:L|line-)(\d+)$/i);if(hash){requestedLine=parseInt(hash[1],10);target=target.slice(0,hash.index)}var remote=/^https?:\/\//i.test(target);if(!remote){var suffix=target.match(/:(\d+)$/);if(suffix&&!/^[A-Za-z]:\d+$/.test(target)){requestedLine=parseInt(suffix[1],10);target=target.slice(0,suffix.index)}}
var local=/^file:\/\//i.test(target)||/^[A-Za-z]:[\\/]/.test(target)||/^\//.test(target)||/^\.\.?(?:[\\/]|$)/.test(target)||(!/^[a-z][a-z0-9+.-]*:/i.test(target)&&/\.[A-Za-z0-9_-]{1,12}(?:[?#].*)?$/.test(target));if(!remote&&!local)return null;return{target:target,requestedLine:requestedLine,remote:remote}
}
function fileLinkContext(useTeam){
if(useTeam){var member=selectedTeamSessionMember();if(!member||!member.sessionId)return null;return{type:'team',key:['team',teamSession.teamId,member.teamMemberId,member.sessionId].join('|'),path:'/api/starweave/v1/teams/file-preview',body:{teamId:teamSession.teamId,teamMemberId:member.teamMemberId,acpClientId:member.acpClientId,sessionId:member.sessionId,coordinated:!!teamSession.coordinated}}}
var session=selectedStarSession();if(!session||!session.sessionId)return null;return{type:'session',key:['session',session.groupId,session.sessionId,session.generation].join('|'),path:'/api/starweave/v1/sessions/file-preview',body:{groupId:session.groupId,sessionId:session.sessionId,generation:session.generation}}
}
function currentFileLinkContextKey(type){var context=fileLinkContext(type==='team');return context&&context.key}
function fileLinkName(target){var value=String(target||'').replace(/[?#].*$/,'').replace(/\\/g,'/');return value.slice(value.lastIndexOf('/')+1)||'文件预览'}
function fileLinkLanguage(fileName){var lower=String(fileName||'').toLowerCase(),types={'.java':'java','.kt':'kotlin','.kts':'kotlin','.js':'javascript','.mjs':'javascript','.cjs':'javascript','.ts':'typescript','.tsx':'typescript','.jsx':'javascript','.py':'python','.c':'c','.cpp':'cpp','.cc':'cpp','.h':'cpp','.hpp':'cpp','.cs':'csharp','.xml':'xml','.json':'json','.sh':'bash','.zsh':'bash','.sql':'sql','.yaml':'yaml','.yml':'yaml','.toml':'toml','.properties':'properties','.go':'go','.rs':'rust','.rb':'ruby','.php':'php','.swift':'swift','.css':'css','.scss':'scss','.less':'less','.html':'xml','.htm':'xml','.vue':'xml','.md':'markdown','.markdown':'markdown','.ini':'ini','.conf':'ini','.bash':'bash'};var keys=Object.keys(types);for(var i=0;i<keys.length;i++)if(lower.endsWith(keys[i]))return types[keys[i]];return'text'}
function fileLinkRenderMode(data){if(data.kind==='image'&&['image/png','image/jpeg','image/gif','image/webp'].indexOf(data.mediaType)>=0)return'IMAGE';var name=String(data.fileName||'').toLowerCase(),type=String(data.mediaType||'').toLowerCase();if(/\.(md|markdown)$/.test(name)||type.indexOf('markdown')>=0)return'MARKDOWN';if(/\.(html?|xhtml)$/.test(name)||type.indexOf('text/html')>=0||type.indexOf('xhtml')>=0)return'HTML';return fileLinkLanguage(name)==='text'?'TEXT':'CODE'}
function showFileLinkLoading(target){var skeleton=document.querySelector('#fileLinkPreviewLoading .file-link-skeleton'),html='';for(var i=0;i<24;i++)html+='<span></span>';skeleton.innerHTML=html;document.getElementById('fileLinkPreviewTitle').textContent=fileLinkName(target);document.getElementById('fileLinkPreviewMeta').textContent='正在准备文件预览';document.getElementById('fileLinkPreviewLoading').classList.add('show');document.getElementById('fileLinkModeButton').style.display='none';document.getElementById('fileLinkDownloadButton').style.display='none';hideFileLinkSurfaces();removeFileLinkError();showDialog('fileLinkPreviewDialog')}
function hideFileLinkSurfaces(){var image=document.getElementById('fileLinkPreviewImage');if(image){image.hidden=true;image.innerHTML=''}document.getElementById('fileLinkPreviewSource').hidden=true;document.getElementById('fileLinkPreviewMarkdown').hidden=true;var frame=document.getElementById('fileLinkPreviewFrame');frame.hidden=true;frame.srcdoc=''}
function removeFileLinkError(){var error=document.getElementById('fileLinkPreviewError');if(error)error.remove()}
async function openFileLinkPreview(parsed,useTeam){
if(!parsed||parsed.remote)return;var context=fileLinkContext(!!useTeam);if(!context){showSnackbar(useTeam?'请先选择有效的团队成员会话':'请先选择有效会话');return}var token=++fileLinkPreview.request;fileLinkPreview.context=context;fileLinkPreview.target=parsed.target;fileLinkPreview.instanceId=curInstance&&curInstance.instanceId;fileLinkPreview.data=null;showFileLinkLoading(parsed.target);var body=Object.assign({requestId:starRequestId(),target:parsed.target,requestedLine:parsed.requestedLine},context.body);
try{var response=await api(context.path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}),result=await response.json();if(token!==fileLinkPreview.request)return;if(context.key!==currentFileLinkContextKey(context.type)){closeFileLinkPreview();return}if(!response.ok||result.accepted===false){var failure=new Error(fileLinkErrorMessage(result.code,result.message));failure.code=result.code;throw failure}var data=result.data||{};data.renderMode=fileLinkRenderMode(data);fileLinkPreview.data=data;fileLinkPreview.mode=(data.renderMode==='MARKDOWN'||data.renderMode==='HTML'||data.renderMode==='IMAGE')?'PREVIEW':'SOURCE';renderFileLinkPreview()}catch(e){if(token!==fileLinkPreview.request)return;renderFileLinkError(e.message||'文件无法展示');if(['BINARY_FILE','FILE_TOO_LARGE','INVALID_ENCODING'].indexOf(e.code)>=0)document.getElementById('fileLinkDownloadButton').style.display='inline-flex'}
}
function fileLinkErrorMessage(code,message){var labels={FILE_NOT_FOUND:'文件不存在',FILE_TOO_LARGE:'文件超过预览限制（文本 1 MiB，图片 20 MiB）',BINARY_FILE:'二进制文件不支持在线预览',NOT_REGULAR_FILE:'该路径不是普通文件',PERMISSION_DENIED:'没有权限读取该文件',PATH_NOT_ALLOWED:'该路径不允许访问',INVALID_ENCODING:'暂不支持该文件编码',BUSY:'文件预览请求过多，请稍后重试',REMOTE_FILE_PREVIEW_UNSUPPORTED:'跨实例团队成员暂不支持文件预览',SESSION_STALE:'会话已经切换，请重新点击链接'};return labels[code]||message||code||'文件无法展示'}
function renderFileLinkPreview(){
var data=fileLinkPreview.data;if(!data)return;document.getElementById('fileLinkPreviewLoading').classList.remove('show');removeFileLinkError();document.getElementById('fileLinkPreviewTitle').textContent=data.fileName||'文件预览';document.getElementById('fileLinkDownloadButton').style.display='inline-flex';var meta=[];if(data.charset)meta.push(data.charset);if(data.lineCount!=null)meta.push(data.lineCount+' 行');if(data.bytesRead!=null)meta.push(formatResourceBytes(data.bytesRead));if(data.requestedLine)meta.push('定位 L'+data.requestedLine);document.getElementById('fileLinkPreviewMeta').textContent=meta.join(' · ');hideFileLinkSurfaces();var toggle=document.getElementById('fileLinkModeButton'),previewable=data.renderMode==='MARKDOWN'||data.renderMode==='HTML';toggle.style.display=previewable?'inline-flex':'none';toggle.textContent=fileLinkPreview.mode==='PREVIEW'?'源码':'预览';if(data.renderMode==='IMAGE'){var image=document.getElementById('fileLinkPreviewImage');image.hidden=false;renderSessionResourceImage(image,data);return}if(fileLinkPreview.mode==='SOURCE'){renderFileLinkSource(data);return}if(data.renderMode==='MARKDOWN'){var markdown=document.getElementById('fileLinkPreviewMarkdown');markdown.innerHTML='<article class="markdown-body">'+renderMarkdownDocument(data.content||'')+'</article>';markdown.hidden=false;return}renderFileLinkHtml(data)
}
function renderFileLinkSource(data){
var content=String(data.content||''),source=document.getElementById('fileLinkPreviewSource'),lines=Math.max(1,Number(data.lineCount)||content.split('\n').length),numbers=[];for(var i=1;i<=lines;i++)numbers.push(i);document.getElementById('fileLinkPreviewGutter').textContent=numbers.join('\n');document.getElementById('fileLinkPreviewCode').innerHTML=highlightResourceCode(content,fileLinkLanguage(data.fileName));source.hidden=false;source.scrollTop=0;source.scrollLeft=0;var focus=document.getElementById('fileLinkPreviewFocus');focus.style.display='none';if(data.requestedLine&&data.requestedLine<=lines){var lineHeight=window.innerWidth<=520?20:21,top=14+(data.requestedLine-1)*lineHeight;focus.style.top=top+'px';focus.style.display='block';requestAnimationFrame(function(){source.scrollTop=Math.max(0,top-source.clientHeight*.35)})}else if(data.requestedLine&&data.requestedLine>lines)showSnackbar('目标行超出文件范围')
}
function renderFileLinkHtml(data){
  var frame=document.getElementById('fileLinkPreviewFrame');
  var content=String(data.content||'').replace(/^\s*<!doctype html\s*>/i,'');
  var dark=document.documentElement.getAttribute('data-theme')==='dark';
  // Cordova exposes native message handlers to child frames, including sandboxed ones.
  var hasNativeBridge=window.cordova_iab||window.webkit?.messageHandlers?.cordova_iab;
  frame.setAttribute('sandbox',hasNativeBridge?'':'allow-scripts');
  var scriptSource=hasNativeBridge?"'none'":"'unsafe-inline'";
  var policy="default-src 'none'; base-uri 'none'; style-src 'unsafe-inline'; img-src data:; font-src data:; "
    +"script-src "+scriptSource+"; connect-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'";
  // Parse the policy before any preview markup, including scripts before a supplied head tag.
  var guard='<meta http-equiv="Content-Security-Policy" content="'+policy+'">'
    +'<style>html{color-scheme:'+(dark?'dark':'light')+'}body{margin:0;padding:24px 28px;background:'
    +(dark?'#151f32':'#fff')+';color:'+(dark?'#b8c3d4':'#263746')
    +';font:15px/1.7 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}img{max-width:100%}pre{overflow:auto}</style>';
  frame.srcdoc='<!doctype html>'+guard+content;
  frame.hidden=false;
}
function toggleFileLinkPreviewMode(){if(!fileLinkPreview.data)return;fileLinkPreview.mode=fileLinkPreview.mode==='PREVIEW'?'SOURCE':'PREVIEW';renderFileLinkPreview()}
function downloadFileLinkPreview(){
var context=fileLinkPreview.context,target=fileLinkPreview.target,instanceId=fileLinkPreview.instanceId;
if(!context||!target)return;
function current(){return context.key===currentFileLinkContextKey(context.type)&&instanceId===(curInstance&&curInstance.instanceId)}
if(!current()){showSnackbar('会话或环境已切换，请重新打开文件');return}
var url=context.path.replace('/file-preview','/file-download');
if(instanceId)url+='?instance='+encodeURIComponent(instanceId);
return downloadSessionFile(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(Object.assign({requestId:starRequestId(),target:target},context.body))},fileLinkName(target),document.getElementById('fileLinkDownloadButton'),current);
}
function renderFileLinkError(message){document.getElementById('fileLinkPreviewLoading').classList.remove('show');hideFileLinkSurfaces();removeFileLinkError();document.getElementById('fileLinkModeButton').style.display='none';document.getElementById('fileLinkDownloadButton').style.display='none';document.getElementById('fileLinkPreviewMeta').textContent='';document.getElementById('fileLinkPreviewBody').insertAdjacentHTML('beforeend','<div class="file-link-error" id="fileLinkPreviewError"><span class="material-icons">error_outline</span><strong>文件无法展示</strong><small>'+esc(message)+'</small></div>')}
function closeFileLinkPreview(){fileLinkPreview.request+=1;fileLinkPreview.data=null;fileLinkPreview.context=null;removeFileLinkError();hideFileLinkSurfaces();document.getElementById('fileLinkDownloadButton').style.display='none';document.getElementById('fileLinkPreviewLoading').classList.remove('show');closeDialog('fileLinkPreviewDialog')}
document.addEventListener('click',function(event){var target=event.target&&event.target.closest?event.target.closest('a.star-file-link'):null;if(!target)return;var teamRoot=target.closest('#teamSessionMessages'),sessionRoot=target.closest('#starSessionMessages'),viewerRoot=target.closest('#fileLinkPreviewDialog');if(!teamRoot&&!sessionRoot&&!viewerRoot)return;var parsed=parseStarFilePreviewTarget(target.getAttribute('data-file-target')||target.getAttribute('href'));if(!parsed||parsed.remote)return;event.preventDefault();event.stopPropagation();var useTeam=!!teamRoot||!!(viewerRoot&&fileLinkPreview.context&&fileLinkPreview.context.type==='team');openFileLinkPreview(parsed,useTeam)});
document.addEventListener('keydown',function(event){if(event.key==='Escape'&&document.getElementById('fileLinkPreviewDialog').classList.contains('show'))closeFileLinkPreview()});


// Restore authoritative history after WebView suspension; an OPEN EventSource may be a dead socket.
var chatLifecyclePaused=false,chatRecoveryInstalled=false,chatRecoveryPending=null,chatRecoveryTimer=0,chatRecoveryNeeded=false,chatRecoveryEpoch=0,chatRecoveryRetry=1000;
function chatRecoveryScope(){return environmentGate.version+'|'+((curInstance||{}).instanceId||'')+'|'+activePage+'|'+starHistoryScope()+'|'+teamHistoryScope()}
function chatRecoveryVisible(){return !document.hidden&&!chatLifecyclePaused&&!environmentGate.switching&&!environmentGate.recoveryRequired}
function rememberTeamRecoveryBoundary(){if(!teamSession.recoveryBoundary||teamSession.recoveryBoundary.scope!==teamHistoryScope())teamSession.recoveryBoundary={scope:teamHistoryScope(),ids:new Set(teamSession.messages.map(teamMessageIdentity).filter(Boolean))}}
function suspendChatStreams(){rememberTeamRecoveryBoundary();chatRecoveryEpoch+=1;chatRecoveryNeeded=true;clearTimeout(chatRecoveryTimer);chatRecoveryTimer=0;closeStarweaveStream();closeTeamSessionStream()}
function requestChatRecovery(){
if(chatRecoveryPending&&chatRecoveryPending.epoch===chatRecoveryEpoch&&chatRecoveryPending.scope===chatRecoveryScope())return chatRecoveryPending.promise;
chatRecoveryNeeded=true;
if(!chatRecoveryTimer&&!chatRecoveryPending&&!document.hidden&&!chatLifecyclePaused)chatRecoveryTimer=setTimeout(function(){chatRecoveryTimer=0;recoverVisibleChats()},100);
}
async function recoverVisibleChats(){
if(chatRecoveryPending)return chatRecoveryPending.promise;
if(!chatRecoveryVisible()){if(!document.hidden&&!chatLifecyclePaused&&!chatRecoveryTimer)chatRecoveryTimer=setTimeout(function(){chatRecoveryTimer=0;recoverVisibleChats()},1000);return}
var epoch=chatRecoveryEpoch,scope=chatRecoveryScope(),version=environmentGate.version,ordinary=activePage==='sessions'?selectedStarSession():null,ordinaryOwner=starSessions,groupId=ordinary&&ordinary.groupId;
var dialog=document.getElementById('teamSessionDialog'),team=dialog&&dialog.classList.contains('show')?selectedTeamSessionMember():null,teamOwner=teamSession,teamId=teamSession.teamId,memberId=team&&team.teamMemberId;
chatRecoveryNeeded=false;
if(!ordinary&&!team)return;
function current(){return epoch===chatRecoveryEpoch&&version===environmentGate.version&&chatRecoveryVisible()}
var pending={epoch:epoch,scope:scope,version:version,promise:null};chatRecoveryPending=pending;
pending.promise=(async function(){
try{
if(ordinary){
closeStarweaveStream();
if(await loadStarweaveSessions(false)===false)throw new Error('会话状态同步失败');
if(current()&&ordinaryOwner===starSessions&&activePage==='sessions'&&groupId===starSessions.selectedGroupId&&selectedStarSession()){
if(await loadStarweaveSnapshot(true)===false)throw new Error('会话历史补齐失败');
}
}
if(team&&current()&&teamOwner===teamSession&&teamId===teamSession.teamId&&memberId===teamSession.teamMemberId&&dialog.classList.contains('show')){
closeTeamSessionStream();
if(await loadStarweaveTeams(false)===false)throw new Error('团队状态同步失败');
if(!current()||teamOwner!==teamSession||teamId!==teamSession.teamId||memberId!==teamSession.teamMemberId||!dialog.classList.contains('show'))return;
var latest=starTeams.items.filter(function(item){return item.teamId===teamId})[0];
if(latest)teamSession.members=mergeTeamSessionMembers(teamSession.members,latest.members||[]);
refreshTeamMemberPreviews();
if(await loadTeamSessionSnapshot(true)===false)throw new Error('团队历史补齐失败');
}
chatRecoveryRetry=1000;
}catch(e){if(current()){chatRecoveryNeeded=true;chatRecoveryRetry=Math.min(30000,chatRecoveryRetry*2)}}
finally{
if(chatRecoveryPending===pending)chatRecoveryPending=null;
if(current()&&!chatRecoveryNeeded){connectStarweaveStream();connectTeamSessionStream()}
if(chatRecoveryNeeded&&!document.hidden&&!chatLifecyclePaused&&!chatRecoveryTimer)chatRecoveryTimer=setTimeout(function(){chatRecoveryTimer=0;recoverVisibleChats()},chatRecoveryRetry);
}
})();
return pending.promise;
}
function installChatRecoveryListeners(){
if(chatRecoveryInstalled)return;chatRecoveryInstalled=true;
document.addEventListener('visibilitychange',function(){if(document.hidden)suspendChatStreams();else requestChatRecovery()});
window.addEventListener('starweave:pause',function(){chatLifecyclePaused=true;suspendChatStreams()});
window.addEventListener('starweave:resume',function(){chatLifecyclePaused=false;requestChatRecovery()});
window.addEventListener('pageshow',requestChatRecovery);
window.addEventListener('online',function(){
var reconnecting=[starSessions.stream,teamSession.stream].some(function(stream){return stream&&stream.readyState===0});
if(chatRecoveryNeeded||!reconnecting)requestChatRecovery();
});
window.addEventListener('focus',requestChatRecovery);
}
