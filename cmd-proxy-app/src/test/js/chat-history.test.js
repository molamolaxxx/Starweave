const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const root='cmd-proxy-app/src/main/resources/configui/assets/js/';
function fixture(){
 const c={console,setTimeout,clearTimeout,curInstance:{instanceId:'remote'},activePage:'sessions',
  starSessions:{items:[{groupId:'g',sessionId:'s',generation:1}],selectedGroupId:'g',events:[],lastSeq:0,snapshotToken:0,transitionId:0},
  teamSession:{teamId:'t',teamMemberId:'m',members:[{teamMemberId:'m',sessionId:'ts'}],messages:[],liveItems:[],lastSeq:0,snapshotToken:0},
  document:{addEventListener(){}},showSnackbar(){},starEventRenderFrame:0,teamEventRenderFrame:0};
 vm.createContext(c);for(const file of ['chat-history.js','starweave.js'])vm.runInContext(fs.readFileSync(root+file,'utf8'),c);
 for(const name of ['renderStarweaveEvents','renderTeamSessionMessages','renderTeamSessionMembers','renderTeamSessionDetail','setTeamSessionOperation','connectStarweaveStream','connectTeamSessionStream','scheduleTeamSessionRender'])c[name]=()=>{};
 return c;
}
function deferred(){let resolve;const promise=new Promise(r=>resolve=r);return{promise,resolve}}
function response(events,extra={}){return {ok:true,json:async()=>({accepted:true,data:{events,replayAfter:200,hasMore:true,olderCursor:'cursor',...extra}})}}
test('initial load and older load use a spinner while errors stay retryable',()=>{
 const c=fixture(),history=c.chatHistoryState(c.starSessions,c.starHistoryScope());
 assert.match(c.chatEmptyHtml(history),/chat-loading-spinner/);assert.match(c.chatEmptyHtml(history),/正在加载消息/);
 history.loaded=true;history.loading=true;
 assert.match(c.chatHistoryStatus(history,'retry'),/chat-loading-spinner/);assert.match(c.chatHistoryStatus(history,'retry'),/正在加载历史消息/);
 history.loading=false;history.error='failed';
 assert.match(c.chatHistoryStatus(history,'retry'),/onclick="retry\(\)"/);assert.doesNotMatch(c.chatHistoryStatus(history,'retry'),/chat-loading-spinner/);
});
test('end of history stays hidden until an older-history action, including single-page sessions',async()=>{
 for(const [owner,scope,action] of [['starSessions','starHistoryScope','loadOlderStarweaveHistory'],['teamSession','teamHistoryScope','loadOlderTeamSessionHistory']]){
  const c=fixture(),history=c.chatHistoryState(c[owner],c[scope]());history.loaded=true;
  assert.equal(c.chatHistoryStatus(history,'retry'),'');
  await c[action]();assert.match(c.chatHistoryStatus(history,'retry'),/没有更早的消息了/);
  assert.equal(c.chatHistoryStatus(c.chatHistoryState(c[owner],'another-session'),'retry'),'');
 }
});
test('first page uses visible-message limit and resumes SSE after hidden terminal events',async()=>{
 const c=fixture();let url;c.api=async u=>{url=u;return response([{eventSeq:151,type:'ASSISTANT_MESSAGE_DELTA',turnId:'turn',messageId:'assistant:151',payload:{text:'complete'}}])};
 await c.loadStarweaveSnapshot();assert.match(url,/limit=50/);assert.ok(!url.includes('after=0'));assert.equal(c.starSessions.lastSeq,200);assert.equal(c.starSessions.events.length,1);assert.equal(c.starSessions.history.cursor,'cursor');
});
test('older requests are coalesced, preserve replay position and reject stale session responses',async()=>{
 const c=fixture();c.api=async()=>response([{eventSeq:151}]);await c.loadStarweaveSnapshot();
 const pending=deferred();let calls=0;c.api=()=>{calls++;return pending.promise};
 const load=c.loadOlderStarweaveHistory();await c.loadOlderStarweaveHistory();assert.equal(calls,1);
 pending.resolve(response([{eventSeq:101}],{olderCursor:'older'}));await load;
 assert.equal(c.starSessions.events[0].eventSeq,101);assert.equal(c.starSessions.lastSeq,200);
 const stale=deferred();c.api=()=>stale.promise;const late=c.loadOlderStarweaveHistory();c.starSessions.items[0].sessionId='new';c.starSessions.events=[];
 stale.resolve(response([{eventSeq:1}]));await late;assert.equal(c.starSessions.events.length,0);
});
test('refreshing latest page retains loaded history without duplicating streamed assistant deltas',async()=>{
 const c=fixture();c.api=async()=>response([{eventSeq:151,type:'ASSISTANT_MESSAGE_DELTA',turnId:'turn',messageId:'assistant:151',payload:{text:'hello'}}],{replayAfter:151});
 await c.loadStarweaveSnapshot();c.starSessions.events.unshift({eventSeq:100,type:'USER_MESSAGE_ACCEPTED',payload:{content:'old'}});
 c.appendStarweaveEvent({groupId:'g',sessionId:'s',generation:1,eventSeq:152,type:'ASSISTANT_MESSAGE_DELTA',turnId:'turn',payload:{text:' world'}},true);
 c.api=async()=>response([{eventSeq:151,type:'ASSISTANT_MESSAGE_DELTA',turnId:'turn',messageId:'assistant:151',payload:{text:'hello world'}}],{replayAfter:152});
 await c.loadStarweaveSnapshot();const items=c.reduceStarweaveEvents(c.starSessions.events);assert.equal(items.length,2);assert.equal(items[1].text,'hello world');
});
test('live incoming agent communication refreshes the session sidebar',()=>{
 const c=fixture(),refreshes=[];
 c.loadStarweaveSessions=notify=>refreshes.push(notify);
 c.setTimeout=callback=>callback();
 const base={groupId:'g',sessionId:'s',generation:1,type:'TALK_TO_EVENT'};
 c.appendStarweaveEvent({...base,eventSeq:1,payload:{eventType:'TALK_TO_SEND'}},true);
 c.appendStarweaveEvent({...base,eventSeq:2,payload:{eventType:'TALK_TO_RECEIVE'}},false);
 assert.deepEqual(refreshes,[]);
 c.appendStarweaveEvent({...base,eventSeq:3,payload:{eventType:'TALK_TO_RECEIVE',content:'收到测试消息'}},true);
 assert.deepEqual(refreshes,[false]);
});
test('team first page and stream do not wait for context or session listing',async()=>{
 const c=fixture();const metadata=deferred();let connected=0;c.connectTeamSessionStream=()=>connected++;
 c.teamSessionPost=async(action,body)=>action==='history'?{sessionId:'ts',messages:[{messageId:'u',role:'USER',content:'hi'}],replayAfter:200,hasMore:true,olderCursor:'older'}:metadata.promise;
 await c.loadTeamSessionSnapshot();assert.equal(c.teamSession.messages.length,1);assert.equal(connected,1);assert.equal(c.teamSession.loading,false);metadata.resolve({});
});
test('normalized reply segments keep their identities even when tool updates coalesce',()=>{
 const c=fixture();const items=c.reduceStarweaveEvents([
  {eventSeq:1,type:'TOOL_CALL_UPDATED',turnId:'t',messageId:'tool:one',payload:{toolCallId:'one'}},
  {eventSeq:2,type:'ASSISTANT_MESSAGE_DELTA',turnId:'t',messageId:'assistant:2',payload:{text:'before completion'}},
  {eventSeq:4,type:'ASSISTANT_MESSAGE_DELTA',turnId:'t',messageId:'assistant:4',payload:{text:'after completion'}},
  {eventSeq:5,type:'ASSISTANT_MESSAGE_DELTA',turnId:'t',payload:{text:' continued'}}]);
 assert.equal(items.length,3);assert.equal(items[2].text,'after completion continued');assert.equal(items[2].key,'assistant:4');
});
test('team older history cannot replace newer live revisions and completed chunks merge once',async()=>{
 const c=fixture();c.teamSession.messages=[{messageId:'reply',role:'ASSISTANT',content:'complete',revision:20}];
 c.prependTeamHistory([{messageId:'old',role:'USER',content:'earlier'},{messageId:'reply',role:'ASSISTANT',content:'partial',revision:2}]);
 assert.equal(c.teamSession.messages.length,2);assert.equal(c.teamSession.messages[1].content,'complete');
 c.teamSession.liveItems=[{kind:'assistant',text:'complete',eventSeq:199},{kind:'assistant',text:'next',eventSeq:201}];
 c.teamSessionPost=async()=>({messages:[],replayAfter:200});await c.refreshTeamSessionHistory();
 assert.equal(c.teamSession.liveItems.length,1);assert.equal(c.teamSession.liveItems[0].text,'next');
});

test('visible business cards split assistant text in realtime and normalized history',()=>{
 const c=fixture();
 for(const type of ['SCHEDULE_EVENT','SUB_AGENT_EVENT','TALK_TO_EVENT','TASK_EVENT','TASK_CREATED','COMPACTION_COMPLETED','LIFECYCLE_EVENT','USER_MESSAGE_ACCEPTED']) {
  for(const normalized of [false,true]) {
   const events=[
    {eventSeq:1,turnId:'t',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'准备执行。'}},
    {eventSeq:2,turnId:'t',type,payload:{eventId:'card',source:'CHANNEL'}},
    {eventSeq:3,turnId:'t',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'执行完成。'}},
    {eventSeq:4,turnId:'t',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'继续说明。'}}];
   if(normalized){events[0].messageId='assistant:1';events[2].messageId='assistant:3';}
   const items=c.reduceStarweaveEvents(events);
   assert.equal(items.length,3,type);
   assert.equal(items[0].text,'准备执行。',type);
   assert.equal(items[2].text,'执行完成。继续说明。',type);
   assert.notEqual(items[0].key,items[2].key,type);
  }
 }
});
test('duplicate task cards and hidden events do not split an active assistant segment',()=>{
 const c=fixture();
 const events=[
  {eventSeq:1,turnId:'t',type:'TASK_EVENT',payload:{eventId:'one'}},
  {eventSeq:2,turnId:'t',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'开始'}},
  {eventSeq:3,turnId:'t',type:'TASK_EVENT',payload:{eventId:'one'}},
  {eventSeq:4,turnId:'t',type:'SESSION_STATE_CHANGED',payload:{}},
  {eventSeq:5,turnId:'t',type:'USER_MESSAGE_ACCEPTED',payload:{source:'HISTORY',content:'[Starweave Task]\ninternal'}},
  {eventSeq:6,turnId:'t',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'结束'}}];
 const items=c.reduceStarweaveEvents(events);
 assert.equal(items.length,2);assert.equal(items[1].text,'开始结束');
});
test('a business card in another turn leaves the current turn segment intact',()=>{
 const c=fixture();
 const items=c.reduceStarweaveEvents([
  {eventSeq:1,turnId:'first',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'开始'}},
  {eventSeq:2,turnId:'other',type:'SCHEDULE_EVENT',payload:{}},
  {eventSeq:3,turnId:'first',type:'ASSISTANT_MESSAGE_DELTA',payload:{text:'结束'}}]);
 assert.equal(items.length,2);assert.equal(items[0].text,'开始结束');
});
