async function loadMcpAuth(){
try{var responses=await Promise.all([api('/api/mcp-auth/v1/servers'),api('/api/mcp-auth/v1/principals')]),sr=responses[0],pr=responses[1];
var sd=sr.ok?await sr.json():{servers:[]},pd=pr.ok?await pr.json():{principals:[]};
mcpAuthRuntime={servers:sd.servers||[],principals:pd.principals||[]};renderMcpAuth();}
catch(e){mcpAuthRuntime={servers:[],principals:[]}}
}

function renderMcpAuth(){
var count=document.getElementById('mcpServerCount');if(count)count.textContent=(mcpAuthRuntime.servers||[]).length;
var opts=document.getElementById('wecomPrincipalOptions');if(opts)opts.innerHTML=(mcpAuthRuntime.principals||[]).map(function(p){return '<option value="'+esc(p.principalId)+'">'+esc(p.displayName||p.principalId)+'</option>'}).join('');
var c=document.getElementById('mcpAuthList');if(!c)return;
if(!mcpAuthRuntime.servers.length){c.innerHTML='<div class="filter-empty"><span class="material-icons">auto_awesome</span><p>还没有工具服务</p><small>工具服务连接到 Starweave 后会显示在这里</small></div>';return}
c.innerHTML=mcpAuthRuntime.servers.map(function(s,i){var ids=s.allowedPrincipalIds||[],tools=s.tools||[];
var chips=ids.length?ids.map(function(id,j){var p=(mcpAuthRuntime.principals||[]).filter(function(v){return v.principalId===id})[0];return '<span class="chip">'+esc((p&&p.displayName?p.displayName+' · ':'')+id)+'<span class="material-icons" onclick="removeMcpUser('+i+','+j+')">close</span></span>'}).join(''):'<span style="color:#9e9e9e;font-size:13px">白名单为空</span>';
return '<div class="card"><div class="card-header"><h2>'+esc(s.name||s.serverId)+' <small style="color:#8a94a6">'+esc(s.serverId)+'</small></h2><span class="status-badge '+(s.online?'running':'')+'">'+(s.online?'已注册':'历史配置')+'</span></div><div class="card-body">'
+'<div class="toggle-row"><div><div class="toggle-label">启用用户鉴权</div><div class="toggle-desc">有身份的请求仅允许白名单用户 ID；无身份来源继续放行</div></div><label class="switch"><input type="checkbox" '+(s.authEnabled?'checked':'')+' onchange="setMcpAuthEnabled('+i+',this.checked)"><span class="slider"></span></label></div>'
+'<div class="section-title">用户 ID 白名单</div><div class="chip-input-row"><input id="mcpUserInput_'+i+'" list="wecomPrincipalOptions" placeholder="输入用户 ID，支持逗号或换行批量添加" onkeydown="if(event.key===\'Enter\'){event.preventDefault();addMcpUsers('+i+')}"><button class="btn btn-secondary btn-sm" onclick="addMcpUsers('+i+')"><span class="material-icons">add</span>添加</button></div><div class="chip-list">'+chips+'</div>'
+'<div style="margin-top:16px;color:#757575;font-size:12px">已注册工具：'+esc(tools.map(mcpToolName).filter(Boolean).join('、')||'未上报')+'</div></div></div>'}).join('');
}

function mcpToolName(tool){return typeof tool==='string'?tool:(tool&&tool.name)||''}

async function saveMcpPolicy(server,changes){
if(!server)return false;
if(server.policySaving){showSnackbar('工具权限正在保存，请稍后再试');return false}
server.policySaving=true;
try{
    var draft=Object.assign({},server,changes);
    var response=await api('/api/mcp-auth/v1/policies',{method:'PUT',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({serverId:server.serverId,expectedVersion:server.editVersion,
            authEnabled:!!draft.authEnabled,allowedPrincipalIds:draft.allowedPrincipalIds||[]})});
    if(response.configConflictHandled)return false;
    var data=await response.json();
    if(!response.ok||!data.success)throw new Error(data.message||'保存失败');
    Object.assign(server,changes,{editVersion:data.editVersion});
    showSnackbar('工具权限已保存并生效');
    return true;
}catch(error){
    showSnackbar('工具权限保存失败：'+error.message);
    return false;
}finally{server.policySaving=false}
}

async function setMcpAuthEnabled(index,enabled){
var server=mcpAuthRuntime.servers[index];
await saveMcpPolicy(server,{authEnabled:enabled});
renderMcpAuth();
}

async function addMcpUsers(index){
var input=document.getElementById('mcpUserInput_'+index),server=mcpAuthRuntime.servers[index];
var values=(input.value||'').split(/[,，\n]+/).map(function(value){return value.trim()}).filter(Boolean);
if(!server||!values.length)return;
var allowed=Array.from(new Set((server.allowedPrincipalIds||[]).concat(values)));
if(await saveMcpPolicy(server,{allowedPrincipalIds:allowed}))renderMcpAuth();
}

async function removeMcpUser(index,userIndex){
var server=mcpAuthRuntime.servers[index];
if(!server)return;
var allowed=(server.allowedPrincipalIds||[]).slice();
allowed.splice(userIndex,1);
if(await saveMcpPolicy(server,{allowedPrincipalIds:allowed}))renderMcpAuth();
}
