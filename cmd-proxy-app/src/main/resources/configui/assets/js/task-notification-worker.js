'use strict';

self.addEventListener('install',function(event){event.waitUntil(self.skipWaiting())});

importScripts('task-notification-claims.js');

function taskLink(raw){
  var url=new URL(raw,self.location.origin);
  var params=new URLSearchParams(url.hash.slice(1));
  if(url.origin!==self.location.origin||params.get('page')!=='tasks'||params.get('mine')!=='1'
      ||!params.get('task')||!params.get('instance'))return null;
  return url;
}

self.addEventListener('message',function(event){
  var data=event.data;
  if(!data||data.type!=='task-assigned'||typeof data.eventId!=='string'||!event.source)return;
  var url=taskLink(data.url),source=new URL(event.source.url);
  if(!url||source.origin!==url.origin||source.pathname!==url.pathname)return;
  event.waitUntil(claimTaskNotification(data.eventId).then(function(claimed){
    if(claimed)return self.registration.showNotification('有待办需要确认',{
      body:'点击查看我的待办',tag:data.eventId,data:{url:url.href}
    });
  }));
});

self.addEventListener('notificationclick',function(event){
  event.notification.close();
  var url=taskLink(event.notification.data&&event.notification.data.url);
  if(!url)return;
  event.waitUntil(self.clients.matchAll({type:'window',includeUncontrolled:true}).then(async function(clients){
    for(var client of clients){
      var current=new URL(client.url);
      if(current.origin!==url.origin||current.pathname!==url.pathname)continue;
      await client.focus();
      client.postMessage({type:'open-task-notification',url:url.href});
      return;
    }
    await self.clients.openWindow(url.href);
  }));
});
