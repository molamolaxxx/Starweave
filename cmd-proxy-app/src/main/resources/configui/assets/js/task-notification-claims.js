'use strict';

function claimTaskNotification(id){
  return new Promise(function(resolve,reject){
    var open=indexedDB.open('starweave-task-notifications',1);
    open.onupgradeneeded=function(){open.result.createObjectStore('events').createIndex('time','time')};
    open.onerror=function(){reject(open.error)};
    open.onsuccess=function(){
      var db=open.result,transaction=db.transaction('events','readwrite'),store=transaction.objectStore('events');
      var add=store.add({time:Date.now()},id),claimed=false;
      add.onsuccess=function(){claimed=true};
      add.onerror=function(event){
        if(add.error.name==='ConstraintError'){event.preventDefault();event.stopPropagation()}
      };
      var old=store.index('time').openCursor(IDBKeyRange.upperBound(Date.now()-7*86400000));
      old.onsuccess=function(){var cursor=old.result;if(cursor){cursor.delete();cursor.continue()}};
      transaction.oncomplete=function(){db.close();resolve(claimed)};
      transaction.onabort=function(){db.close();reject(transaction.error)};
    };
  });
}
