'use strict';

var taskNotificationStream=null,taskNotificationScope=null,taskNotificationRegistration=null;
var taskNotificationPaused=false,taskNotificationReady=false;
var taskNativeNotifications=null;
var taskNotificationLeader=false,taskNotificationLock=null;
var taskNotificationChannel=typeof BroadcastChannel==='function'?new BroadcastChannel('starweave-task-notifications'):null;

function updateTaskNotificationLeadership(enabled){
if(enabled&&!taskNotificationLock){
  var lock=new AbortController();
  taskNotificationLock=lock;
  navigator.locks.request('starweave-task-notification-stream',{signal:lock.signal},function(){
    if(lock.signal.aborted)return;
    return new Promise(function(release){
      lock.signal.addEventListener('abort',release,{once:true});
      taskNotificationLeader=true;
      syncTaskNotificationStreams();
    });
  }).catch(function(){});
}else if(!enabled&&taskNotificationLock){
  taskNotificationLock.abort();
  taskNotificationLock=null;
  taskNotificationLeader=false;
}
}

function taskNotificationTarget(instanceId,taskId){
var url=new URL(location.pathname,location.href);
url.hash=new URLSearchParams({instance:instanceId,page:'tasks',mine:'1',task:taskId});
return url.href;
}

async function openTaskNotification(instanceId,taskId){
if(!instanceId||!taskId)return;
var dialog=document.getElementById('taskDialog');
if(dialog.classList.contains('show')){
  await closeTaskDialog();
  if(dialog.classList.contains('show'))return;
}
if(!curInstance||curInstance.instanceId!==instanceId){
  if(!instances.some(function(item){return item.instanceId===instanceId})){
    await loadInstances(false);
    if(!instances.some(function(item){return item.instanceId===instanceId})){
      showSnackbar('待办所属环境暂不可用');return;
    }
  }
  await switchInstance(instanceId);
  if(!curInstance||curInstance.instanceId!==instanceId)return;
}
if(!await ensureRegistryEnvironmentAccess(instanceId))return;
setMyTaskScope(true,taskId);
switchPage('tasks');
}

async function consumeTaskNotificationLink(){
if(!taskNotificationReady)return false;
var params=new URLSearchParams(location.hash.slice(1));
if(params.get('page')!=='tasks'||params.get('mine')!=='1'||!params.get('task'))return false;
var instanceId=params.get('instance'),taskId=params.get('task');
history.replaceState(null,'',location.pathname+location.search+'#instance='+encodeURIComponent(instanceId||''));
await openTaskNotification(instanceId,taskId);
return true;
}

function canShowTaskSystemNotification(){
return window.isSecureContext&&'Notification' in window&&!!navigator.serviceWorker;
}

async function showTaskPageNotification(payload){
// Give a foreground tab the first chance to display the shared event.
if(document.hidden)await new Promise(function(resolve){setTimeout(resolve,300)});
if(taskNotificationPaused||!await claimTaskNotification(payload.eventId))return;
var host=document.getElementById('taskNotificationToasts');
if(!host)return;
var row=document.createElement('div'),open=document.createElement('button'),close=document.createElement('button');
row.className='task-notification-toast';
open.type='button';open.textContent='有待办需要确认 · 查看我的待办';
close.type='button';close.textContent='×';close.setAttribute('aria-label','关闭待办提醒');
open.addEventListener('click',function(){row.remove();openTaskNotification(payload.instanceId,payload.taskId)});
close.addEventListener('click',function(){row.remove()});
row.append(open,close);
host.append(row);
setTimeout(function(){row.remove()},15000);
}

function updateTaskNotificationButton(){
var button=document.getElementById('taskNotificationEnable');
if(!button)return;
button.hidden=taskNativeNotifications!==null?taskNativeNotifications!=='default':
  !canShowTaskSystemNotification()||Notification.permission!=='default';
}

async function enableTaskNotifications(){
if(taskNativeNotifications!==null){
  if(window.starweaveTaskNotification)window.starweaveTaskNotification('enable');
  return;
}
try{
  if(await Notification.requestPermission()!=='granted'){updateTaskNotificationButton();return}
  await registerTaskNotificationWorker();
  syncTaskNotificationStreams();
}catch(e){showSnackbar('待办提醒开启失败')}
finally{updateTaskNotificationButton()}
}

function registerTaskNotificationWorker(){
if(!taskNotificationRegistration){
  taskNotificationRegistration=navigator.serviceWorker.register('/assets/js/task-notification-worker.js')
    .catch(function(error){taskNotificationRegistration=null;throw error});
}
return taskNotificationRegistration;
}

function waitForTaskNotificationWorker(registration){
if(registration.active)return Promise.resolve(registration.active);
var worker=registration.installing||registration.waiting;
if(!worker)return Promise.resolve(null);
return new Promise(function(resolve){
  function changed(){
    if(worker.state!=='activated'&&worker.state!=='redundant')return;
    worker.removeEventListener('statechange',changed);
    resolve(worker.state==='activated'?worker:null);
  }
  worker.addEventListener('statechange',changed);
  changed();
});
}

async function showTaskNotification(event){
var payload;
try{payload=JSON.parse(event.data)}catch(e){return}
if(!payload||!payload.eventId||!payload.taskId||!payload.instanceId)return;
if(activePage==='tasks'&&(curInstance||{}).instanceId===payload.instanceId)loadTasks(false);
if(taskNotificationChannel)taskNotificationChannel.postMessage({type:'refresh-tasks',instanceId:payload.instanceId});
if(taskNativeNotifications!==null){
  if(taskNativeNotifications==='granted')window.starweaveTaskNotification('show',payload);
  return;
}
if(!canShowTaskSystemNotification()||Notification.permission!=='granted'){
  try{await showTaskPageNotification(payload)}catch(e){}
  return;
}
try{
  var worker=await waitForTaskNotificationWorker(await registerTaskNotificationWorker());
  if(worker)worker.postMessage({type:'task-assigned',eventId:payload.eventId,url:taskNotificationTarget(payload.instanceId,payload.taskId)});
}catch(e){}
}

function syncTaskNotificationStreams(){
if(!taskNotificationReady)return;
var isMobile=!!(window.starweaveNative||window.cordova_iab||
   (window.webkit&&window.webkit.messageHandlers&&window.webkit.messageHandlers.cordova_iab));
var enabled=!taskNotificationPaused&&(!isMobile||taskNativeNotifications==='granted');
var systemNotice=!isMobile&&canShowTaskSystemNotification()&&Notification.permission==='granted';
if(!isMobile&&navigator.locks){
  updateTaskNotificationLeadership(enabled&&systemNotice);
  if(systemNotice)enabled=enabled&&taskNotificationLeader;
}
var scope=enabled?instances.filter(function(item){return item.online!==false&&item.configUiPort!==0})
  .map(function(item){return item.instanceId}).sort().join(','):'';
if(scope!==taskNotificationScope){
  if(taskNotificationStream)taskNotificationStream.close();
  taskNotificationScope=scope;
  taskNotificationStream=null;
  if(scope){
    var stream=new EventSource('/api/starweave/v1/tasks/notifications?scope='+encodeURIComponent(scope));
    taskNotificationStream=stream;
    stream.addEventListener('task-assigned',function(event){
      if(taskNotificationStream===stream)showTaskNotification(event);
    });
    stream.onerror=function(){
      if(stream.readyState===EventSource.CLOSED&&taskNotificationStream===stream)taskNotificationScope=null;
    };
  }
}
updateTaskNotificationButton();
}

window.starweaveTaskNotificationState=function(state){
taskNativeNotifications=state;
syncTaskNotificationStreams();
};
window.addEventListener('starweave:resume',function(){
taskNotificationPaused=false;
if(window.starweaveTaskNotification)window.starweaveTaskNotification('status');
syncTaskNotificationStreams();
});
window.addEventListener('pageshow',function(){taskNotificationPaused=false;syncTaskNotificationStreams()});
window.addEventListener('pagehide',function(){taskNotificationPaused=true;syncTaskNotificationStreams()});
window.addEventListener('hashchange',consumeTaskNotificationLink);
function resetTaskNotificationAccess(){
taskNotificationScope=null;
syncTaskNotificationStreams();
}
window.addEventListener('starweave:environment-authorized',function(){
resetTaskNotificationAccess();
if(taskNotificationChannel)taskNotificationChannel.postMessage('environment-authorized');
});
if(taskNotificationChannel)taskNotificationChannel.onmessage=function(event){
if(event.data==='environment-authorized')resetTaskNotificationAccess();
else if(event.data&&event.data.type==='refresh-tasks'&&activePage==='tasks'
        &&(curInstance||{}).instanceId===event.data.instanceId)loadTasks(false);
};
if(navigator.serviceWorker)navigator.serviceWorker.addEventListener('message',function(event){
if(event.data&&event.data.type==='open-task-notification'){
  var url=new URL(event.data.url,location.href);
  if(url.origin!==location.origin||url.pathname!==location.pathname)return;
  var params=new URLSearchParams(url.hash.slice(1));
  if(taskNotificationReady)openTaskNotification(params.get('instance'),params.get('task'));
  else location.hash=url.hash;
}
});
