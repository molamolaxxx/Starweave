async function pollStarweaveTeamStates(){if(activePage!=='teams'||starTeams.polling)return;starTeams.polling=true;var instanceId=curInstance&&curInstance.instanceId,openTeamId=teamSession.teamId;try{var response=await api('/api/starweave/v1/teams'),result=await response.json();if(instanceId!==(curInstance&&curInstance.instanceId)||activePage!=='teams')return;if(!response.ok||result.accepted===false)throw new Error(result.message||'团队状态加载失败');var nextItems=(((result.data||{}).data||{}).teams)||[],changed=JSON.stringify(starTeams.items)!==JSON.stringify(nextItems);starTeams.items=nextItems;document.getElementById('teamCount').textContent=starTeams.items.length;if(changed)renderStarweaveTeams();if(openTeamId&&openTeamId===teamSession.teamId&&document.getElementById('teamSessionDialog').classList.contains('show')){var team=nextItems.filter(function(item){return item.teamId===openTeamId})[0];if(team){var previous=selectedTeamSessionMember(),previousSessionId=previous&&previous.sessionId;teamSession.members=mergeTeamSessionMembers(teamSession.members,team.members||[]);var selected=selectedTeamSessionMember();if(selected)teamSession.acpClientId=selected.acpClientId;renderTeamSessionMembers();renderTeamSessionDetail(false);if(selected&&selected.sessionId&&previousSessionId!==selected.sessionId){closeTeamSessionStream();teamSession.messages=[];teamSession.liveItems=[];teamSession.lastSeq=0;loadTeamSessionSnapshot()}else connectTeamSessionStream()}}if(changed)refreshChannelBindingTargets(false)}catch(e){}finally{starTeams.polling=false}}
function starResourceUrl(action,resourceId){var s=selectedStarSession(),url='/api/starweave/v1/sessions/resources'+(action?'/'+action:'')+'?groupId='+encodeURIComponent(s.groupId)+'&sessionId='+encodeURIComponent(s.sessionId)+'&generation='+encodeURIComponent(s.generation);if(resourceId)url+='&resourceId='+encodeURIComponent(resourceId);if(curInstance&&curInstance.instanceId)url+='&instance='+encodeURIComponent(curInstance.instanceId);return url}
function openStarweaveResources(){var s=selectedStarSession();if(!s){showSnackbar('请先选择会话');return}if(starSessionOperationPending())return;if(!s.sessionId){showSnackbar('暂无会话文件');return}document.getElementById('starFileSubtitle').textContent=s.robotName+' · '+s.sessionId;showDialog('starFileDialog');loadStarweaveResources()}
async function loadStarweaveResources(){var list=document.getElementById('starFileList');list.innerHTML='<div class="resource-spinner"></div>';try{var response=await api(starResourceUrl('')),result=await response.json();if(!response.ok||result.accepted===false)throw new Error(result.message||'读取失败');var files=(result.data&&result.data.resources)||[];list.innerHTML=files.length?files.map(function(file){return '<button class="resource-node file" onclick="previewStarweaveResource(\''+esc(file.resourceId)+'\')"><span class="material-icons">description</span><span>'+esc(file.fileName)+'</span><small>'+formatBytes(file.size||0)+'</small></button>'}).join(''):'<div class="resource-empty"><span class="material-icons">folder_off</span><strong>暂无会话文件</strong></div>'}catch(e){list.innerHTML='<div class="resource-empty"><span class="material-icons">error_outline</span><strong>'+esc(e.message)+'</strong></div>'}}
async function previewStarweaveResource(resourceId){var viewer=document.getElementById('starFilePreview');viewer.innerHTML='<div class="resource-spinner"></div>';try{var response=await api(starResourceUrl('preview',resourceId)),result=await response.json();if(!response.ok||result.accepted===false)throw new Error(result.message||'预览失败');var file=result.data.resource;document.getElementById('starFileName').textContent=file.fileName;var download=document.getElementById('starFileDownload');download.href=starResourceUrl('download',resourceId);download.style.display='inline-flex';if(file.kind==='image')renderSessionResourceImage(viewer,file);else if(file.kind==='text')viewer.innerHTML=renderSessionResourceText(file,true);else viewer.innerHTML='<div class="resource-empty"><span class="material-icons">draft</span><strong>此文件不支持在线预览</strong><small>可使用右上角下载</small></div>'}catch(e){viewer.innerHTML='<div class="resource-empty"><span class="material-icons">error_outline</span><strong>'+esc(e.message)+'</strong></div>'}}
var agentImportState=null;
async function exportAgentResources(index){
var robot=config.robots[index];if(!robot)return;
showSnackbar('正在打包智能体资源…');
try{var response=await api('/api/agent-resources/export?robot='+encodeURIComponent(robot.name||''));
if(!response.ok){var error=await response.json();throw new Error(error.message||'导出失败')}
var blob=await response.blob(),url=URL.createObjectURL(blob),link=document.createElement('a');link.href=url;link.download=(robot.name||'agent').replace(/[\\/:*?"<>|]/g,'_')+'-resources.zip';document.body.appendChild(link);link.click();link.remove();setTimeout(function(){URL.revokeObjectURL(url)},60000);showSnackbar('智能体资源已导出')
}catch(e){showSnackbar('导出失败：'+e.message)}
}
function openAgentImport(index){
if(agentImportState&&agentImportState.busy){showDialog('agentImportDialog');showSnackbar('请等待当前导入完成');return}
var robot=config.robots[index];if(!robot)return;
agentImportState={name:robot.name||'',instance:curInstance&&curInstance.instanceId,busy:false,validationShown:false};
document.getElementById('agentImportTarget').textContent='目标智能体：'+(robot.name||'未命名');
document.getElementById('agentImportFile').value='';document.getElementById('agentImportFile').disabled=false;document.querySelector('#agentImportFileError span:last-child').textContent='请先选择要导入的 ZIP 文件';
document.querySelectorAll('#agentImportKinds input').forEach(function(input){input.checked=false;input.disabled=false});
var result=document.getElementById('agentImportResult');result.textContent='';result.classList.remove('error');updateAgentImportSubmit();showDialog('agentImportDialog');
}
function selectedAgentImportKinds(){return Array.from(document.querySelectorAll('#agentImportKinds input:checked')).map(function(input){return input.value})}
function validateAgentImportSelection(reveal){var fileInput=document.getElementById('agentImportFile'),hasFile=!!fileInput.files.length,hasKinds=selectedAgentImportKinds().length>0,fileGroup=document.getElementById('agentImportFileGroup'),kindsGroup=document.getElementById('agentImportKindsGroup');fileGroup.classList.toggle('is-invalid',!!reveal&&!hasFile);kindsGroup.classList.toggle('is-invalid',!!reveal&&!hasKinds);fileInput.setAttribute('aria-invalid',String(!!reveal&&!hasFile));document.getElementById('agentImportKinds').setAttribute('aria-invalid',String(!!reveal&&!hasKinds));return hasFile&&hasKinds}
function updateAgentImportSubmit(){var state=agentImportState,valid=false;if(state){valid=validateAgentImportSelection(state.validationShown);if(document.getElementById('agentImportFile').files.length)document.querySelector('#agentImportFileError span:last-child').textContent='请先选择要导入的 ZIP 文件';if(state.validationShown&&valid){var result=document.getElementById('agentImportResult');if(result.classList.contains('error')){result.textContent='';result.classList.remove('error')}}}document.getElementById('agentImportSubmit').disabled=!state||state.busy}
async function submitAgentImport(){
var state=agentImportState,kinds=selectedAgentImportKinds(),file=document.getElementById('agentImportFile').files[0];
if(!state||state.busy)return;state.validationShown=true;
if(!validateAgentImportSelection(true)){var result=document.getElementById('agentImportResult');result.textContent=!file&&!kinds.length?'请选择 ZIP 文件并勾选要导入的资源':(!file?'请选择要导入的 ZIP 文件':'请至少勾选一种要导入的资源');result.classList.add('error');var first=document.querySelector('#agentImportDialog .agent-import-field.is-invalid input');if(first)first.focus();return}
if(file.size>64*1024*1024){var fileGroup=document.getElementById('agentImportFileGroup'),fileError=document.querySelector('#agentImportFileError span:last-child'),result=document.getElementById('agentImportResult');fileGroup.classList.add('is-invalid');fileError.textContent='ZIP 文件不能超过 64 MiB';result.textContent='请选择不超过 64 MiB 的 ZIP 文件';result.classList.add('error');document.getElementById('agentImportFile').focus();return}
var labels={mcp:'MCP',skill:'Skill',memory:'记忆'};
if(!await showConfirm('将向「'+state.name+'」导入 '+kinds.map(function(kind){return labels[kind]}).join('、')+'，并覆盖这些类别的已有同名文件。',{title:'确认导入资源？',confirmText:'继续导入'}))return;
state.busy=true;updateAgentImportSubmit();document.getElementById('agentImportFile').disabled=true;document.querySelectorAll('#agentImportKinds input').forEach(function(input){input.disabled=true});
var resultElement=document.getElementById('agentImportResult');resultElement.classList.remove('error');resultElement.textContent='正在校验、替换路径并导入…';
try{var url='/api/agent-resources/import?robot='+encodeURIComponent(state.name)+'&kinds='+encodeURIComponent(kinds.join(','))+'&overwrite=true';if(state.instance)url+='&instance='+encodeURIComponent(state.instance);
var response=await fetch(url,{method:'POST',headers:{'Content-Type':'application/zip'},body:file}),result=await response.json();
if(!response.ok)throw new Error(result.message||'导入失败');
var lines=kinds.map(function(kind){return labels[kind]+'：成功 '+((result.counts||{})[kind]||0)+' 个文件'});
if(result.failed&&result.failed.length){lines.push('失败 '+result.failed.length+' 个文件：');result.failed.forEach(function(item){lines.push(item.file+'：'+item.reason)})}
else lines.push((result.succeeded||[]).length?'导入成功。MCP 和 Skill 配置将在刷新智能体或新建会话后生效。':'所选类别在包中没有可导入文件，未修改任何文件。');
resultElement.textContent=lines.join('\n');showSnackbar(result.ok?'导入完成':'部分文件导入失败，请查看明细');
}catch(e){resultElement.classList.add('error');resultElement.textContent='导入失败：'+e.message;showSnackbar('导入失败，请查看明细')}
finally{state.busy=false;document.getElementById('agentImportFile').disabled=false;document.querySelectorAll('#agentImportKinds input').forEach(function(input){input.disabled=false});updateAgentImportSubmit()}
}
async function openAgentResource(index,kind){
var robot=config.robots[index];if(!robot)return;
closeAgentMemoryRecall(false);
if(resourceDream.timer)clearTimeout(resourceDream.timer);
resourceDream={robot:kind==='memory'?(robot.name||''): '',available:false,running:false,pending:kind==='memory',pendingText:'正在检查…',timer:null};
resourceState={robotIndex:index,kind:kind,selectedId:'',nodes:[]};
var conflictButton=document.getElementById('resourceConflictButton');if(conflictButton)conflictButton.style.display=robot.agentProvider==='REMOTE_STARCORE_ACP'&&robot.remotePlatform!=='BROWSER'&&(kind==='skill'||kind==='memory')?'inline-flex':'none';
document.getElementById('resourceDialog').classList.toggle('memory-resource-view',kind==='memory');
document.getElementById('resourceRecallButton').hidden=kind!=='memory';
var meta=resourceMeta(kind);
document.getElementById('resourceDialogTitle').textContent=meta.title;
document.getElementById('resourceDialogIcon').textContent=meta.icon;
document.getElementById('resourceTreeTitle').textContent=meta.tree;
document.getElementById('resourceDialogSubtitle').textContent=(robot.name||'未命名')+' · '+providerDisplayName(robot.agentProvider||'KIRO_CLI')+(robot.agentProvider==='REMOTE_STARCORE_ACP'&&robot.remotePlatform!=='BROWSER'&&(kind==='skill'||kind==='memory')?' · 查看 Starweave 持久副本；在线容器自动双向同步':'');
document.getElementById('resourceFileName').textContent='请选择文件';
document.getElementById('resourceFileMeta').textContent='';
updateAgentMemoryDreamButton();
showDialog('resourceDialog');
document.body.classList.add('resource-modal-open');
document.getElementById('resourceMemoryHealth').hidden=true;
if(kind==='memory')checkAgentMemoryDream();
await reloadAgentResource();
}
function closeAgentResource(){if(resourceDream.timer)clearTimeout(resourceDream.timer);resourceDream.robot='';closeDialog('resourceDialog');document.body.classList.remove('resource-modal-open');resourceState.selectedId=''}
var memoryRecallState=null;
var memoryEmbeddingTest=null;
var memoryEmbeddingEnvironment=-1;
var memoryEmbeddingDraft=null;
var memoryEmbeddingIndexRequest=null;
function renderMemoryEmbedding(){
    var url=document.getElementById('cfgEmbeddingUrl');
    if(!url)return;
    var changedEnvironment=memoryEmbeddingEnvironment!==environmentGate.version;
    if(changedEnvironment){
        if(memoryEmbeddingIndexRequest)clearTimeout(memoryEmbeddingIndexRequest.timer);
        memoryEmbeddingIndexRequest=null;
        memoryEmbeddingEnvironment=environmentGate.version;
        document.getElementById('cfgEmbeddingStatus').textContent='';
        document.getElementById('cfgEmbeddingIndexStatus').hidden=true;
    }
    var embedding=config.memoryEmbedding||{};
    url.value=embedding.url||'';
    document.getElementById('cfgEmbeddingKey').value=embedding.apiKey||'';
    document.getElementById('cfgEmbeddingModel').value=embedding.model||'';
    document.getElementById('cfgEmbeddingDimensions').value=embedding.dimensions==null?'':embedding.dimensions;
    renderMemoryEmbeddingControls(embedding);
    if(changedEnvironment&&embedding.url&&embedding.model&&embedding.apiKey)restoreMemoryEmbeddingProgress();
}

function renderMemoryEmbeddingControls(embedding){
    var complete=Boolean(embedding.url&&embedding.apiKey&&embedding.model);
    var slider=document.getElementById('cfgMemoryVectorPercent');
    slider.disabled=!complete;
    slider.value=complete?(embedding.vectorPercent??50):0;
    document.getElementById('cfgMemoryVectorValue').textContent=slider.value+'%';
    var test=document.getElementById('cfgEmbeddingTest');
    test.disabled=!complete||Boolean(memoryEmbeddingTest&&memoryEmbeddingTest.draft===embedding
        &&memoryEmbeddingTest.version===environmentGate.version);
    var index=document.getElementById('cfgEmbeddingIndex');
    var unsaved=embedding===memoryEmbeddingDraft;
    var updating=Boolean(memoryEmbeddingIndexRequest&&memoryEmbeddingIndexRequest.version===environmentGate.version);
    index.disabled=!complete||Number(slider.value)===0||unsaved||updating;
    index.setAttribute('aria-busy',String(updating));
    document.getElementById('cfgEmbeddingIndexSpinner').hidden=!updating;
    document.getElementById('cfgEmbeddingIndexLabel').textContent=updating?'更新中…':'更新向量索引';
    index.title=unsaved?'保存 Embedding 设置后可更新向量索引':'补算当前环境缺失或需要更新的记忆向量';
}

function updateMemoryEmbeddingDraft(){
    var slider=document.getElementById('cfgMemoryVectorPercent');
    var dimensions=document.getElementById('cfgEmbeddingDimensions');
    var embedding={
        url:document.getElementById('cfgEmbeddingUrl').value.trim(),
        apiKey:document.getElementById('cfgEmbeddingKey').value.trim(),
        model:document.getElementById('cfgEmbeddingModel').value.trim(),
        dimensions:dimensions.value===''?null:Number(dimensions.value)
    };
    var previous=config.memoryEmbedding;
    if(!slider.disabled)embedding.vectorPercent=Number(slider.value);
    else if(previous&&previous.vectorPercent!=null)embedding.vectorPercent=previous.vectorPercent;
    config.memoryEmbedding=embedding;
    memoryEmbeddingDraft=embedding;
    var status=document.getElementById('cfgEmbeddingStatus');
    status.textContent='';
    renderMemoryEmbeddingControls(embedding);
    markDirty();
}

async function updateMemoryEmbeddingIndex(){
    if(document.getElementById('cfgEmbeddingIndex').disabled)return;
    var request={version:environmentGate.version,errors:0};
    memoryEmbeddingIndexRequest=request;
    showMemoryEmbeddingProgress('正在提交索引更新…');
    renderMemoryEmbeddingControls(config.memoryEmbedding||{});
    await pollMemoryEmbeddingProgress(request,'POST');
}

async function restoreMemoryEmbeddingProgress(){
    var version=environmentGate.version;
    try{
        var response=await api('/api/memory-embedding/index');
        var data=await response.json();
        if(!response.ok||!data.ok||!data.scopes||version!==environmentGate.version||memoryEmbeddingIndexRequest)return;
        var request={version:version,errors:0};
        memoryEmbeddingIndexRequest=request;
        renderMemoryEmbeddingProgress(request,data);
    }catch(ignore){}
}

function showMemoryEmbeddingProgress(message,error){
    var status=document.getElementById('cfgEmbeddingIndexStatus');
    status.hidden=false;
    status.classList.toggle('error',Boolean(error));
    status.textContent=message;
}

function renderMemoryEmbeddingProgress(request,data){
    if(!Number.isInteger(data.pending)){
        memoryEmbeddingIndexRequest=null;
        showMemoryEmbeddingProgress(data.scopes?'该环境已提交索引更新，升级后可查看处理进度':'当前环境暂无记忆库');
        renderMemoryEmbeddingControls(config.memoryEmbedding||{});
        return;
    }
    var settled=data.scopes-data.pending;
    if(data.pending>0){
        showMemoryEmbeddingProgress('正在更新向量索引 · '+settled+' / '+data.scopes+' 个记忆库已处理'
            +(data.retrying?' · '+data.retrying+' 个出错，后台将重试':''));
        request.timer=setTimeout(function(){pollMemoryEmbeddingProgress(request,'GET')},data.retrying?2000:900);
    }else{
        memoryEmbeddingIndexRequest=null;
        var message=!data.scopes?'当前环境暂无记忆库':
            (data.cancelled?'本次处理结束 · '+data.completed+' / '+data.scopes+' 个记忆库完成':
                '向量索引更新完成 · '+data.completed+' 个记忆库');
        if(data.cancelled)message+=' · '+data.cancelled+' 个已停止';
        showMemoryEmbeddingProgress(message,data.cancelled);
    }
    renderMemoryEmbeddingControls(config.memoryEmbedding||{});
}

async function pollMemoryEmbeddingProgress(request,method){
    try{
        var response=await api('/api/memory-embedding/index',{method:method});
        var data=await response.json();
        if(memoryEmbeddingIndexRequest!==request||request.version!==environmentGate.version)return;
        if(!response.ok||!data.ok)throw new Error(data.message||'无法获取索引更新状态');
        request.errors=0;
        renderMemoryEmbeddingProgress(request,data);
    }catch(error){
        if(memoryEmbeddingIndexRequest!==request||request.version!==environmentGate.version)return;
        if(method==='GET'&&++request.errors<3){
            showMemoryEmbeddingProgress('暂时无法获取进度，正在重试');
            request.timer=setTimeout(function(){pollMemoryEmbeddingProgress(request,'GET')},2000);
        }else{
            memoryEmbeddingIndexRequest=null;
            showMemoryEmbeddingProgress(method==='GET'?'无法确认更新结果，请刷新页面查看状态':error.message,true);
            renderMemoryEmbeddingControls(config.memoryEmbedding||{});
        }
    }
}

async function testMemoryEmbedding(){
    var draft=config.memoryEmbedding, version=environmentGate.version;
    var button=document.getElementById('cfgEmbeddingTest');
    var status=document.getElementById('cfgEmbeddingStatus');
    if(!draft||button.disabled)return;
    status.classList.remove('error');
    status.textContent='正在连接…';
    var pending={draft:draft,version:version};
    memoryEmbeddingTest=pending;
    button.disabled=true;
    try{
        var response=await api('/api/memory-embedding/test',{
            method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(draft)
        });
        var data=await response.json();
        if(version!==environmentGate.version||draft!==config.memoryEmbedding)return;
        if(!response.ok||!data.ok)throw new Error(data.message||'连接失败');
        status.textContent='连接成功 · '+data.dimensions+' 维';
    }catch(error){
        if(version!==environmentGate.version||draft!==config.memoryEmbedding)return;
        status.classList.add('error');
        status.textContent=error.message;
    }finally{
        if(memoryEmbeddingTest===pending)memoryEmbeddingTest=null;
        if(version===environmentGate.version)renderMemoryEmbeddingControls(config.memoryEmbedding||{});
    }
}

function openAgentMemoryRecall(){
    var robot=config.robots[resourceState.robotIndex];
    if(!robot||resourceState.kind!=='memory'||memoryRecallState)return;
    memoryRecallState={robot:robot.name,request:null};
    var question=document.getElementById('memoryRecallQuestion');
    question.value='';
    question.readOnly=false;
    document.getElementById('memoryRecallSubmit').disabled=false;
    document.getElementById('memoryRecallResults').hidden=true;
    document.getElementById('memoryRecallCompare').hidden=true;
    document.getElementById('memoryRecallVectorStatus').hidden=true;
    document.getElementById('memoryRecallMode').value='hybrid';
    document.getElementById('memoryRecallList').replaceChildren();
    showDialog('memoryRecallDialog');
    question.focus();
}

function closeAgentMemoryRecall(restoreFocus=true){
    if(!memoryRecallState)return;
    if(memoryRecallState.request)memoryRecallState.request.abort();
    memoryRecallState=null;
    closeDialog('memoryRecallDialog');
    if(restoreFocus)document.getElementById('resourceRecallButton').focus();
}

function handleMemoryRecallKeydown(event){
    if(event.key==='Escape'){
        event.preventDefault();
        closeAgentMemoryRecall();
    }else if(event.key==='Tab'){
        var controls=Array.from(event.currentTarget.querySelectorAll(
            'button:not(:disabled),textarea,.memory-recall-compare:not([hidden]) select'));
        if(event.shiftKey&&document.activeElement===controls[0]){
            event.preventDefault();
            controls[controls.length-1].focus();
        }else if(!event.shiftKey&&document.activeElement===controls[controls.length-1]){
            event.preventDefault();
            controls[0].focus();
        }
    }
}

async function simulateAgentMemoryRecall(event){
    event.preventDefault();
    var state=memoryRecallState;
    if(!state||state.request)return;
    var input=document.getElementById('memoryRecallQuestion');
    var question=input.value.trim();
    var submit=document.getElementById('memoryRecallSubmit');
    var status=document.getElementById('memoryRecallStatus');
    var results=document.getElementById('memoryRecallResults');
    var list=document.getElementById('memoryRecallList');
    results.hidden=false;
    list.replaceChildren();
    state.results=null;
    document.getElementById('memoryRecallCompare').hidden=true;
    document.getElementById('memoryRecallVectorStatus').hidden=true;
    status.classList.remove('error');
    if(!question){
        status.textContent='请输入问题';
        input.focus();
        return;
    }
    state.request=new AbortController();
    input.readOnly=true;
    if(document.activeElement===submit)input.focus();
    submit.disabled=true;
    status.textContent='正在召回…';
    try{
        var response=await api('/api/agent-resources/memory-recall?robot='+encodeURIComponent(state.robot),{
            method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({question:question}),
            signal:state.request.signal
        });
        var data=await response.json();
        if(memoryRecallState!==state)return;
        if(!response.ok||!data.ok)throw new Error(data.message||'召回失败，请重试');
        state.results=data;
        document.getElementById('memoryRecallMode').value='hybrid';
        document.getElementById('memoryRecallCompare').hidden=!['ready','partial'].includes(data.vectorStatus)||!data.vectorPercent||!data.textResults;
        var vectorStatus=document.getElementById('memoryRecallVectorStatus');
        vectorStatus.textContent=data.vectorStatus==='building'
            ?'向量索引构建中 '+data.indexed+' / '+data.total+' · 当前使用文本检索'
            :(data.vectorStatus==='partial'?'向量索引更新中 '+data.indexed+' / '+data.total
                :(data.vectorStatus==='missing'?'尚无向量索引 · 可在系统设置中更新向量索引':(data.vectorStatus==='unavailable'?'向量暂不可用 · 当前使用文本检索':'')));
        vectorStatus.hidden=!vectorStatus.textContent;
        renderMemoryRecallResults();
    }catch(error){
        if(memoryRecallState!==state)return;
        status.classList.add('error');
        status.textContent=error.message||'召回失败，请重试';
    }finally{
        if(memoryRecallState===state){
            state.request=null;
            input.readOnly=false;
            submit.disabled=false;
        }
    }
}

function renderMemoryRecallResults(){
    var data=memoryRecallState&&memoryRecallState.results;
    if(!data)return;
    var hybrid=document.getElementById('memoryRecallMode').value==='hybrid';
    var rows=hybrid?data.results:(data.textResults||data.results);
    var pinned=rows.filter(function(row){return row.pinned}).length;
    document.getElementById('memoryRecallStatus').textContent=rows.length
        ?'普通 '+(rows.length-pinned)+' / '+data.limit+(pinned?' · 固定 '+pinned:''):'暂无可召回的记忆';
    document.getElementById('memoryRecallList').innerHTML=rows.map(function(row){
        var source='';
        if(hybrid&&['ready','partial'].includes(data.vectorStatus)&&!row.pinned){
            var label=row.vectorHit?(row.textHit?'文本 + 向量':'向量'):(row.textHit?'文本':'首轮补位');
            source='<span class="memory-tag">'+label+'</span>';
            if(typeof row.similarity==='number')source+='<span class="memory-tag">相似度 '+row.similarity.toFixed(3)+'</span>';
        }
        return '<li><div class="memory-recall-row"><strong>'+esc(row.title||'未命名记忆')+'</strong>'+
            '<span class="memory-type">'+esc(memoryTypeName(row.type))+'</span>'+
            (row.pinned?'<span class="memory-tag">固定</span>':'')+source+'</div>'+
            (row.summary?'<div class="memory-index-summary">'+esc(row.summary)+'</div>':'')+'</li>';
    }).join('');
}

function updateAgentMemoryDreamButton(){
var button=document.getElementById('resourceDreamButton'),label=document.getElementById('resourceDreamLabel');
button.style.display=resourceState.kind==='memory'?'inline-flex':'none';
button.disabled=resourceDream.pending||resourceDream.running||!resourceDream.available;
label.textContent=resourceDream.running?'记忆整理中…':(resourceDream.pending?resourceDream.pendingText:(resourceDream.available?'整理记忆':'暂不可整理'));
button.title=resourceDream.running?'记忆正在整理，请稍候':(resourceDream.available?'立即整理当前智能体的记忆':'记忆服务未运行或未开启写入');
}
function scheduleAgentMemoryDreamCheck(){
if(resourceDream.timer)clearTimeout(resourceDream.timer);
if(resourceDream.robot&&resourceDream.running)resourceDream.timer=setTimeout(checkAgentMemoryDream,2000);
}
async function checkAgentMemoryDream(){
var robot=resourceDream.robot;if(!robot)return;
try{
var response=await api('/api/agent-resources/dream?robot='+encodeURIComponent(robot)),data=await response.json();
if(resourceDream.robot!==robot)return;
if(!response.ok||data.ok===false)throw new Error(data.message||'状态读取失败');
var completed=resourceDream.running&&!data.running;
var health=data.health,healthLabel=document.getElementById('resourceMemoryHealth');
if(healthLabel){
healthLabel.hidden=!(health&&(health.error||typeof health.total==='number'));
if(!healthLabel.hidden)healthLabel.textContent=health.error?'记忆索引异常':'共 '+health.total+' 条 · 固定 '+health.pinned+(health.missing?' · 缺失 '+health.missing:'');
}
resourceDream.available=!!data.available;resourceDream.running=!!data.running;resourceDream.pending=false;
updateAgentMemoryDreamButton();
if(completed){showSnackbar('记忆整理已结束');reloadAgentResource()}
}catch(error){if(resourceDream.robot!==robot)return;resourceDream.pending=false;updateAgentMemoryDreamButton();if(!resourceDream.running)showSnackbar('记忆整理状态读取失败：'+error.message)}
scheduleAgentMemoryDreamCheck();
}
async function triggerAgentMemoryDream(){
var robot=resourceDream.robot;if(!robot||resourceDream.pending||resourceDream.running||!resourceDream.available)return;
resourceDream.pending=true;resourceDream.pendingText='正在触发整理…';updateAgentMemoryDreamButton();
try{
var response=await api('/api/agent-resources/dream?robot='+encodeURIComponent(robot),{method:'POST'}),data=await response.json();
if(resourceDream.robot!==robot)return;
if(!response.ok||data.ok===false){if(response.status===409){resourceDream.running=true;showSnackbar('记忆正在整理中')}else throw new Error(data.message||'触发失败')}
else{resourceDream.running=!!data.running;showSnackbar(resourceDream.running?'记忆整理已开始':'记忆整理已结束');if(!resourceDream.running)reloadAgentResource()}
}catch(error){if(resourceDream.robot!==robot)return;showSnackbar('触发记忆整理失败：'+error.message);await checkAgentMemoryDream()}
finally{if(resourceDream.robot===robot){resourceDream.pending=false;updateAgentMemoryDreamButton();scheduleAgentMemoryDreamCheck()}}
}
async function reloadAgentResource(){
var robot=config.robots[resourceState.robotIndex],kind=resourceState.kind;if(!robot||!kind)return;
var expectedRobot=resourceState.robotIndex,expectedKind=kind;
document.getElementById('resourceTree').innerHTML='<div class="resource-empty"><span class="resource-spinner"></span><small>正在读取目录…</small></div>';
document.getElementById('resourceViewer').innerHTML='<div class="resource-empty"><span class="material-icons">description</span><strong>请选择文件</strong></div>';
try{
var response=await api('/api/agent-resources/tree?robot='+encodeURIComponent(robot.name||'')+'&kind='+encodeURIComponent(kind));
var data=await response.json();
if(expectedRobot!==resourceState.robotIndex||expectedKind!==resourceState.kind)return;
if(!response.ok||data.ok===false)throw new Error(data.message||data.error||'目录读取失败');
resourceState.nodes=data.nodes||[];renderAgentResourceTree();
var first=kind==='skill'?null:findFirstResourceFile(resourceState.nodes);if(first)loadAgentResourceContent(first.id,first.name);
}catch(error){
document.getElementById('resourceTree').innerHTML=resourceEmptyHtml('error_outline','目录读取失败',error.message);
}
}
function resourceEmptyHtml(icon,title,detail){return '<div class="resource-empty"><span class="material-icons">'+esc(icon)+'</span><strong>'+esc(title)+'</strong><small>'+esc(detail||'')+'</small></div>'}
function findFirstResourceFile(nodes){
for(var i=0;i<(nodes||[]).length;i++){if(nodes[i].type==='file')return nodes[i];var found=findFirstResourceFile(nodes[i].children||[]);if(found)return found}return null;
}
function renderAgentResourceTree(){
var tree=document.getElementById('resourceTree'),meta=resourceMeta(resourceState.kind);
if(!resourceState.nodes.length){tree.innerHTML=resourceEmptyHtml(meta.icon,'暂无可查看内容',meta.empty);return}
tree.innerHTML=resourceState.nodes.map(function(node){return resourceTreeNodeHtml(node,0)}).join('');
}
function resourceTreeNodeHtml(node,depth){
var isDir=node.type==='directory',active=node.id===resourceState.selectedId;
var collapsed=isDir&&resourceState.kind==='skill';
var icon=isDir?(collapsed?'folder':'folder_open'):(node.renderMode==='markdown'?'description':(node.renderMode==='structured'?'dashboard':'code'));
var row='<button type="button" class="resource-tree-row'+(active?' active':'')+'" style="padding-left:'+(8+depth*16)+'px" data-resource-id="'+esc(node.id)+'" data-resource-name="'+esc(node.name)+'" onclick="'+(isDir?'toggleResourceNode(this)':'selectResourceNode(this)')+'"><span class="material-icons resource-node-icon">'+icon+'</span><span class="resource-tree-label" title="'+esc(node.name)+'">'+esc(node.name)+'</span></button>';
if(!isDir)return row;
return '<div class="resource-tree-branch">'+row+'<div class="resource-tree-children'+(collapsed?' collapsed':'')+'">'+(node.children||[]).map(function(child){return resourceTreeNodeHtml(child,depth+1)}).join('')+'</div></div>';
}
function toggleResourceNode(button){
var children=button.nextElementSibling;if(!children)return;var collapsed=children.classList.toggle('collapsed');var icon=button.querySelector('.resource-node-icon');if(icon)icon.textContent=collapsed?'folder':'folder_open';
}
function selectResourceNode(button){loadAgentResourceContent(button.getAttribute('data-resource-id'),button.getAttribute('data-resource-name'))}
async function loadAgentResourceContent(id,name){
var robot=config.robots[resourceState.robotIndex],kind=resourceState.kind;if(!robot)return;
resourceState.selectedId=id;
var activeRow=null;document.querySelectorAll('#resourceTree .resource-tree-row').forEach(function(row){var active=row.getAttribute('data-resource-id')===id;row.classList.toggle('active',active);if(active)activeRow=row});
if(activeRow)revealResourceTreeRow(activeRow);
document.getElementById('resourceFileName').textContent=name||'文件内容';document.getElementById('resourceFileMeta').textContent='';
var viewer=document.getElementById('resourceViewer');viewer.scrollTop=0;viewer.innerHTML='<div class="resource-empty"><span class="resource-spinner"></span><small>正在读取文件…</small></div>';
try{
var response=await api('/api/agent-resources/content?robot='+encodeURIComponent(robot.name||'')+'&kind='+encodeURIComponent(kind)+'&resource='+encodeURIComponent(id));
var data=await response.json();if(id!==resourceState.selectedId)return;
if(!response.ok||data.ok===false)throw new Error(data.message||data.error||data.code||'文件读取失败');
renderAgentResourceContent(data.data||{});
}catch(error){document.getElementById('resourceViewer').innerHTML=resourceEmptyHtml('error_outline','文件无法展示',error.message)}
}
function revealResourceTreeRow(row){
var current=row.parentElement;while(current&&current.id!=='resourceTree'){if(current.classList&&current.classList.contains('resource-tree-children')){current.classList.remove('collapsed');var folder=current.previousElementSibling,icon=folder&&folder.querySelector('.resource-node-icon');if(icon)icon.textContent='folder_open'}current=current.parentElement}row.scrollIntoView({block:'nearest'})
}
function renderAgentResourceContent(data){
document.getElementById('resourceFileName').textContent=data.displayName||data.fileName||'文件内容';
document.getElementById('resourceFileMeta').textContent=(data.lineCount||0)+' 行 · '+formatResourceBytes(data.bytesRead||0)+' · '+(data.charset||'UTF-8');
var viewer=document.getElementById('resourceViewer'),content=String(data.content||'');
if(data.renderMode==='markdown')viewer.innerHTML='<article class="markdown-body">'+renderMarkdownDocument(content)+'</article>';
else if(data.renderMode==='structured')viewer.innerHTML=renderStructuredMemory(content,data.displayName||data.fileName,data.fileName);
else viewer.innerHTML='<pre class="resource-code"><code>'+highlightResourceCode(content,data.language&&data.language!=='text'?data.language:fileLinkLanguage(data.fileName))+'</code></pre>';
}
function renderSessionResourceText(file,format){
var content=String(file.content||''),limit=128*1024,truncated=file.truncated||content.length>limit;
if(content.length>limit){var end=limit,last=content.charCodeAt(end-1);if(last>=0xd800&&last<=0xdbff)end--;content=content.slice(0,end)}
var preview=format&&content.length<=32*1024?renderResourceTextPreview(content,file.fileName):'<pre class="resource-code">'+esc(content)+'</pre>';
return preview+(truncated?'<div class="resource-truncated">预览已截断，可下载完整文件</div>':'');
}
function renderResourceTextPreview(content,fileName){
if(/\.(md|markdown)$/i.test(fileName||''))return '<article class="markdown-body">'+renderMarkdownDocument(content)+'</article>';
return '<pre class="resource-code"><code>'+highlightResourceCode(content,fileLinkLanguage(fileName))+'</code></pre>';
}
function formatResourceBytes(bytes){if(bytes<1024)return bytes+' B';if(bytes<1024*1024)return (bytes/1024).toFixed(1)+' KB';return (bytes/1024/1024).toFixed(1)+' MB'}
function highlightResourceCode(content,language){
var source=String(content==null?'':content),name=String(language||'text').toLowerCase();
var aliases={html:'xml',xhtml:'xml',markup:'xml',toml:'ini',properties:'ini',shell:'bash',sh:'bash',js:'javascript',ts:'typescript',py:'python',kt:'kotlin',md:'markdown'};
name=aliases[name]||name;
if(name==='text'||name==='plaintext'||typeof hljs==='undefined'||!hljs.getLanguage(name))return esc(source);
try{return hljs.highlight(source,{language:name,ignoreIllegals:true}).value}catch(error){return esc(source)}
}
function renderMarkdownDocument(markdown){
var source=String(markdown||'').replace(/\r\n?/g,'\n'),header=source.match(/^\uFEFF?---[ \t]*\n([\s\S]*?)\n(?:---|\.\.\.)[ \t]*(?:\n|$)/);
if(!header||!header[1].split('\n').some(function(line){return /^[A-Za-z_][\w-]*\s*:/.test(line)}))return renderMarkdown(source);
return '<section class="markdown-metadata" aria-label="文件信息"><div class="markdown-metadata-title">文件信息</div><pre><code>'+highlightResourceCode(header[1],'yaml')+'</code></pre></section>'+renderMarkdown(source.slice(header[0].length));
}
function inlineMarkdown(text){
var tokens=[],value=String(text==null?'':text),token=function(html){var key='\u0000'+tokens.length+'\u0000';tokens.push(html);return key};
// Scan escapes and code together so code contents stay literal, including trailing backslashes.
value=value.replace(/\\\(([\s\S]*?)\\\)|\\\[([^\n]*?)\\\]|\$\$([^\n]+?)\$\$|\$(?![\s$])([^\s$](?:[^$\n]*?[^\s$])?)\$(?![\d$])|((?:\\\(|\\\[|\$\$)[^\n]*$)|\\([\\`*{}\[\]()#+\-.!_|>~$])|(`+)([\s\S]*?[^`])\7(?!`)/g,function(all,paren,bracket,display,dollar,pending,ch,ticks,code){
if(pending!==undefined)return token(esc(pending));
if(paren!==undefined||bracket!==undefined||display!==undefined||dollar!==undefined)return token(renderMarkdownMath(paren!==undefined?paren:bracket!==undefined?bracket:display!==undefined?display:dollar,bracket!==undefined||display!==undefined,all));
return token(ch!==undefined?esc(ch):'<code>'+esc(code.trim())+'</code>')});
value=value.replace(/!\[([^\]]*)\]\((https?:\/\/[^\s)]+)(?:\s+["']([^"']*)["'])?\)/gi,function(all,alt,url,title){return token('<img src="'+esc(url)+'" alt="'+esc(alt)+'"'+(title?' title="'+esc(title)+'"':'')+' loading="lazy" referrerpolicy="no-referrer">')});
value=value.replace(/\[([^\]]+)\]\(((?:https?:\/\/|mailto:)[^\s)]+)(?:\s+["']([^"']*)["'])?\)/gi,function(all,label,url,title){return token('<a href="'+esc(url)+'" target="_blank" rel="noopener noreferrer"'+(title?' title="'+esc(title)+'"':'')+'>'+inlineMarkdown(label)+'</a>')});
value=value.replace(/\[([^\]]+)\]\(([^\s)]+)(?:\s+["']([^"']*)["'])?\)/g,function(all,label,url,title){var parsed=parseStarFilePreviewTarget(url);if(!parsed||parsed.remote)return all;return token('<a class="star-file-link" href="'+esc(url)+'" data-file-target="'+esc(url)+'"'+(title?' title="'+esc(title)+'"':'')+'>'+inlineMarkdown(label)+'</a>')});
value=value.replace(/<(https?:\/\/[^\s<>]+|mailto:[^\s<>]+)>/gi,function(all,url){return token('<a href="'+esc(url)+'" target="_blank" rel="noopener noreferrer">'+esc(url)+'</a>')});
value=value.replace(/(^|[\s(])(https?:\/\/[^\s<>"')\]]+)/gi,function(all,prefix,url){var trailing=url.match(/[.,!?;:]+$/),suffix=trailing?trailing[0]:'';if(suffix)url=url.slice(0,-suffix.length);return prefix+token('<a href="'+esc(url)+'" target="_blank" rel="noopener noreferrer">'+esc(url)+'</a>')+suffix});
// Underscores inside identifiers are literal, including Unicode identifiers.
value=esc(value);value=value.replace(/\*\*([^*\n]+)\*\*/g,'<strong>$1</strong>');value=value.replace(/(^|[^\p{L}\p{N}\p{M}_])__([^_\s](?:[^_\n]*?[^_\s])?)__(?![\p{L}\p{N}\p{M}_])/gu,'$1<strong>$2</strong>');value=value.replace(/~~([^~\n]+)~~/g,'<del>$1</del>');value=value.replace(/(^|[^*])\*([^*\n]+)\*(?!\*)/g,'$1<em>$2</em>');value=value.replace(/(^|[^\p{L}\p{N}\p{M}_])_([^_\s](?:[^_\n]*?[^_\s])?)_(?![\p{L}\p{N}\p{M}_])/gu,'$1<em>$2</em>');
return value.replace(/\u0000(\d+)\u0000/g,function(all,index){return tokens[Number(index)]||''});
}
// Keep formulas out of Markdown escaping, links and emphasis. Each render has isolated macros.
function renderMarkdownMath(source,display,fallback){
if(source===null||typeof katex==='undefined')return '<span class="math-source">'+esc(fallback)+'</span>';
try{return katex.renderToString(source,{displayMode:display,throwOnError:true,trust:false,strict:'ignore',maxExpand:1000,maxSize:20,output:'htmlAndMathml'})}
catch(error){return '<span class="math-source">'+esc(fallback)+'</span>'}
}
function markdownMathBlock(lines,index){
var match=lines[index].match(/^ {0,3}(\$\$|\\\[)(.*)$/);if(!match)return null;
var closing=match[1]==='$$'?'$$':'\\]',parts=[],tail=match[2];
for(var end=index;end<lines.length;end++){
if(end>index)tail=lines[end];
var at=tail.indexOf(closing);
if(at>=0){if(tail.slice(at+closing.length).trim())return null;parts.push(tail.slice(0,at));return {end:end,source:parts.join('\n'),raw:lines.slice(index,end+1).join('\n')}}
parts.push(tail);
}
return {end:lines.length-1,source:null,raw:lines.slice(index).join('\n')};
}
function splitMarkdownTableRow(line){
var value=String(line||'').trim(),cells=[],cell='',escaped=false,inCode=false;if(value.charAt(0)==='|')value=value.slice(1);if(value.charAt(value.length-1)==='|')value=value.slice(0,-1);
for(var i=0;i<value.length;i++){var ch=value.charAt(i);if(escaped){cell+=ch;escaped=false;continue}if(ch==='\\'){cell+=ch;escaped=true;continue}if(ch==='`'){inCode=!inCode;cell+=ch;continue}if(ch==='|'&&!inCode){cells.push(cell.trim());cell=''}else cell+=ch}cells.push(cell.trim());return cells;
}
function markdownTableAlignments(line){var cells=splitMarkdownTableRow(line);if(!cells.length||cells.some(function(cell){return !/^:?-{3,}:?$/.test(cell)}))return null;return cells.map(function(cell){return cell.charAt(0)===':'&&cell.charAt(cell.length-1)===':'?'center':(cell.charAt(cell.length-1)===':'?'right':(cell.charAt(0)===':'?'left':''))})}
function markdownListMarker(line){
var match=line.match(/^( {0,3})([-+*]|\d{1,9}[.)])([ \t]+)(.*)$/);if(!match)return null;
var ordered=/^\d/.test(match[2]),padding=match[3].replace(/\t/g,'    ').length;
return {indent:match[1].length,type:ordered?'ol':'ul',delimiter:ordered?match[2].slice(-1):match[2],start:ordered?Number.parseInt(match[2],10):null,contentIndent:match[1].length+match[2].length+(padding>4?1:padding),text:(padding>4?' '.repeat(padding-1):'')+match[4]};
}
function renderMarkdownList(lines,start){
var first=markdownListMarker(lines[start]),items=[],i=start,loose=false;
function sameList(marker){return marker&&marker.indent===first.indent&&marker.type===first.type&&marker.delimiter===first.delimiter}
while(i<lines.length){
var marker=markdownListMarker(lines[i]);if(!sameList(marker))break;
var body=[marker.text],blank=false;i++;
while(i<lines.length){
var line=lines[i],next=markdownListMarker(line);
if(!line.trim()){
var after=i;while(after<lines.length&&!lines[after].trim())after++;
if(after===lines.length){i=after;break}
var following=markdownListMarker(lines[after]),spaces=(lines[after].match(/^ */)||[''])[0].length;
if(sameList(following)){loose=true;i=after;break}
if(spaces<marker.contentIndent)break;
body.push('');blank=true;i=after;continue;
}
var indent=(line.match(/^ */)||[''])[0].length;
if(indent>=marker.contentIndent){body.push(line.slice(marker.contentIndent));if(blank)loose=true;blank=false;i++;continue}
if(next||blank||/^(?: {0,3})(?:#{1,6}\s|>|`{3,}|~{3,}|([-*_])(?:\s*\1){2,}\s*$)/.test(line))break;
// Unindented text may continue a paragraph, but cannot continue a fenced/code block.
if(!body[body.length-1].trim()||/^\s*(?:`{3,}|~{3,})/.test(body[body.length-1]))break;
body.push(line);i++;
}
items.push(body.join('\n'));
}
var html='<'+first.type+(first.type==='ol'&&first.start!==1?' start="'+first.start+'"':'')+'>';
items.forEach(function(body){var task=body.match(/^\[([ xX])\]\s+/),checkbox='';if(task){body=body.slice(task[0].length);checkbox='<input class="markdown-task" type="checkbox" disabled'+(task[1].toLowerCase()==='x'?' checked':'')+'>'}html+='<li'+(task?' class="task-list-item"':'')+'>'+checkbox+renderMarkdown(body,!loose)+'</li>'});
return {html:html+'</'+first.type+'>',next:i};
}
function renderMarkdown(markdown,tightParagraphs){
var lines=String(markdown||'').replace(/\r\n?/g,'\n').split('\n'),html=[],i=0;
function isBlockStart(index){var line=lines[index]||'',next=lines[index+1]||'';return markdownMathBlock(lines,index)!==null||!line.trim()||/^\s*(?:`{3,}|~{3,})/.test(line)||/^(?:#{1,6})\s+/.test(line)||/^\s*([-*_])(?:\s*\1){2,}\s*$/.test(line)||/^>/.test(line)||/^\s*(?:[-+*]|\d+[.)])\s+/.test(line)||/^ {4}\S/.test(line)||markdownTableAlignments(next)!==null||index+1<lines.length&&/^\s*(?:=+|-+)\s*$/.test(next)}
while(i<lines.length){var line=lines[i],next=lines[i+1]||'';if(!line.trim()){i++;continue}
var fenceStart=line.match(/^\s*(`{3,}|~{3,})\s*([^\s]*)?.*$/);if(fenceStart){var marker=fenceStart[1],language=String(fenceStart[2]||'').replace(/[^\w-]/g,''),fence=[],close=new RegExp('^\\s*'+marker.charAt(0)+'{'+marker.length+',}\\s*$');i++;while(i<lines.length&&!close.test(lines[i]))fence.push(lines[i++]);if(i<lines.length)i++;html.push('<pre><code'+(language?' class="language-'+esc(language)+'"':'')+'>'+highlightResourceCode(fence.join('\n'),language)+'</code></pre>');continue}
var mathBlock=markdownMathBlock(lines,i);if(mathBlock){html.push('<div class="markdown-math-block">'+renderMarkdownMath(mathBlock.source,true,mathBlock.raw)+'</div>');i=mathBlock.end+1;continue}
var heading=line.match(/^(#{1,6})\s+(.+?)\s*#*\s*$/);if(heading){var level=heading[1].length;html.push('<h'+level+'>'+inlineMarkdown(heading[2])+'</h'+level+'>');i++;continue}
var setext=next.match(/^\s*(=+|-+)\s*$/);if(setext&&line.trim()){var setextLevel=setext[1].charAt(0)==='='?1:2;html.push('<h'+setextLevel+'>'+inlineMarkdown(line.trim())+'</h'+setextLevel+'>');i+=2;continue}
if(/^\s*([-*_])(?:\s*\1){2,}\s*$/.test(line)){html.push('<hr>');i++;continue}
if(/^>/.test(line)){var quotes=[];while(i<lines.length&&/^>/.test(lines[i]))quotes.push(lines[i++].replace(/^>\s?/,''));html.push('<blockquote>'+renderMarkdown(quotes.join('\n'))+'</blockquote>');continue}
if(/^ {4}\S/.test(line)){var indented=[];while(i<lines.length&&(/^ {4}/.test(lines[i])||!lines[i].trim()))indented.push(lines[i++].replace(/^ {4}/,''));html.push('<pre><code>'+esc(indented.join('\n').replace(/\n+$/,''))+'</code></pre>');continue}
var alignments=markdownTableAlignments(next);if(line.indexOf('|')>=0&&alignments){var headers=splitMarkdownTableRow(line);if(headers.length===alignments.length){i+=2;var rows=[];while(i<lines.length&&lines[i].indexOf('|')>=0&&lines[i].trim()){var cells=splitMarkdownTableRow(lines[i]);if(cells.length!==headers.length)break;rows.push(cells);i++}var table='<div class="markdown-table-wrap"><table><thead><tr>'+headers.map(function(cell,index){return '<th'+(alignments[index]?' style="text-align:'+alignments[index]+'"':'')+'>'+inlineMarkdown(cell)+'</th>'}).join('')+'</tr></thead><tbody>'+rows.map(function(row){return '<tr>'+row.map(function(cell,index){return '<td'+(alignments[index]?' style="text-align:'+alignments[index]+'"':'')+'>'+inlineMarkdown(cell)+'</td>'}).join('')+'</tr>'}).join('')+'</tbody></table></div>';html.push(table);continue}}
var listMatch=markdownListMarker(line);if(listMatch){var list=renderMarkdownList(lines,i);html.push(list.html);i=list.next;continue}
var paragraph=[];while(i<lines.length&&!isBlockStart(i)){paragraph.push(lines[i++])}if(!paragraph.length){paragraph.push(lines[i++])}html.push((tightParagraphs?'':'<p>')+paragraph.map(function(value,index){var hard=/ {2,}$/.test(value)||/\\$/.test(value),clean=value.replace(/(?: {2,}|\\)$/,'').trim();return inlineMarkdown(clean)+(hard&&index<paragraph.length-1?'<br>':(index<paragraph.length-1?' ':''))}).join('')+(tightParagraphs?'':'</p>'));
}
return html.join('');
}
function renderStructuredMemory(content,title,fileName){
try{var value=JSON.parse(content);if(String(fileName||'').toUpperCase()==='MEMORY_INDEX.JSON')return renderMemoryIndex(value,title);var entries=Object.keys(value||{}).map(function(key){var item=value[key],complex=item!==null&&typeof item==='object';return '<div class="structured-item"><div class="structured-key">'+esc(key)+'</div><div class="structured-value'+(complex?' complex':'')+'">'+esc(complex?JSON.stringify(item,null,2):String(item===null?'null':item))+'</div></div>'}).join('');return '<section class="structured-view"><div class="structured-hero"><h3>'+esc(title||'记忆状态')+'</h3></div><div class="structured-grid">'+entries+'</div></section>'}catch(error){return '<pre class="resource-code"><code>'+highlightResourceCode(content,'json')+'</code></pre>'}
}
function renderMemoryIndex(index,title){
var memories=Array.isArray(index&&index.memories)?index.memories:[];
var cards=memories.map(function(memory){var fileName=pathBaseName(memory.file||''),tags=Array.isArray(memory.tags)?memory.tags:[],skills=Array.isArray(memory.relatedSkills)?memory.relatedSkills:[];var chips=tags.slice(0,6).map(function(tag){return '<span class="memory-tag">'+esc(tag)+'</span>'}).join('');if(skills.length)chips+='<span class="memory-tag">关联 Skill · '+esc(skills.join('、'))+'</span>';return '<button type="button" class="memory-index-card" data-memory-file="'+esc(fileName)+'" onclick="openMemoryDetail(this)"><div class="memory-index-row"><span class="memory-type">'+esc(memoryTypeName(memory.type))+'</span><span class="memory-index-title">'+esc(memory.title||memory.id||'未命名记忆')+'</span><span class="material-icons memory-index-arrow">arrow_forward</span></div><div class="memory-index-summary">'+esc(memory.summary||'暂无概要')+'</div><div class="memory-index-meta">'+chips+'<span class="memory-updated">'+esc(formatMemoryTime(memory.updatedAt||memory.createdAt))+'</span></div></button>'}).join('');
if(!cards)cards='<div class="memory-index-empty">当前索引中还没有记忆条目</div>';
return '<section class="structured-view"><div class="structured-hero memory-index-head"><div><h3>'+esc(title||'记忆索引')+'</h3><p>版本 '+esc(String(index&&index.version||1))+' · 最近更新 '+esc(formatMemoryTime(index&&index.lastUpdated))+'</p></div><div class="memory-index-count">'+memories.length+' 条记忆</div></div><div class="memory-index-list">'+cards+'</div></section>';
}
function memoryTypeName(type){var names={user:'用户画像',feedback:'反馈偏好',project:'项目记忆',reference:'参考信息'};return names[String(type||'').toLowerCase()]||type||'记忆'}
function formatMemoryTime(value){if(!value)return '时间未知';return String(value).replace('T',' ').replace(/\.\d+(?=[+-]|Z|$)/,'').replace(/([+-]\d\d:\d\d|Z)$/,'').slice(0,16)}
function findResourceFileNode(nodes,fileName){for(var i=0;i<(nodes||[]).length;i++){var node=nodes[i];if(node.type==='file'&&node.fileName===fileName)return node;var found=findResourceFileNode(node.children||[],fileName);if(found)return found}return null}
function openMemoryDetail(button){var fileName=button.getAttribute('data-memory-file'),node=findResourceFileNode(resourceState.nodes,fileName);if(!node){showSnackbar('未找到对应的记忆明细文件');return}loadAgentResourceContent(node.id,node.name)}

var remoteResourceConflictSelection=null;
async function showRemoteResourceConflicts(){
var robot=config.robots[resourceState.robotIndex];if(!robot||robot.agentProvider!=='REMOTE_STARCORE_ACP'||robot.remotePlatform==='BROWSER')return;
var name=robot.name;remoteResourceConflictSelection=null;
try{var response=await api('/api/remote-acp/resource-conflicts?robot='+encodeURIComponent(name)),data=await response.json();if(!response.ok||!data.ok)throw new Error(data.message||'读取失败');
if(!config.robots[resourceState.robotIndex]||config.robots[resourceState.robotIndex].name!==name)return;
window.remoteResourceConflictList=data.conflicts||[];
document.getElementById('resourceViewer').innerHTML='<div class="resource-content"><h3>资源同步冲突</h3><p>双方副本均已保留。选择一个文件查看并决定使用哪个版本。</p>'+remoteResourceConflictList.map(function(item,i){return '<p><button class="btn btn-secondary btn-sm" onclick="viewRemoteResourceConflict('+i+')">'+esc(item.path)+'</button></p>'}).join('')+(!remoteResourceConflictList.length?'<p>当前没有待处理冲突。</p>':'')+'</div>';
}catch(e){showSnackbar('读取同步冲突失败：'+e.message)}
}
async function viewRemoteResourceConflict(index){
var robot=config.robots[resourceState.robotIndex],item=(window.remoteResourceConflictList||[])[index];if(!robot||!item)return;
var name=robot.name;
try{var response=await api('/api/remote-acp/resource-conflicts?robot='+encodeURIComponent(name)+'&id='+encodeURIComponent(item.id)),data=await response.json();if(!response.ok||!data.ok)throw new Error(data.message||'读取失败');
if(!config.robots[resourceState.robotIndex]||config.robots[resourceState.robotIndex].name!==name)return;
remoteResourceConflictSelection={robot:name,detail:data.conflict};var detail=data.conflict;
document.getElementById('resourceViewer').innerHTML='<div class="resource-content"><h3>'+esc(detail.path)+'</h3><button class="btn btn-secondary btn-sm" onclick="resolveRemoteResourceConflict(&quot;starweave&quot;)">保留 Starweave 版本</button> <button class="btn btn-secondary btn-sm" onclick="resolveRemoteResourceConflict(&quot;container&quot;)">采用容器版本</button><h4>Starweave '+(detail.starweaveDeleted?'（已删除）':'')+'</h4><pre>'+esc(detail.starweave)+'</pre><h4>容器 '+(detail.containerDeleted?'（已删除）':'')+'</h4><pre>'+esc(detail.container)+'</pre></div>';
}catch(e){showSnackbar('读取冲突内容失败：'+e.message)}
}
async function resolveRemoteResourceConflict(choice){
var selection=remoteResourceConflictSelection;if(!selection)return;
if(!await showConfirm('将采用'+(choice==='container'?'容器':'Starweave')+'版本，并在后续同步中应用到容器。原冲突副本仍保留。',{title:'处理同步冲突？',confirmText:'确认采用'}))return;
try{var response=await api('/api/remote-acp/resource-conflicts?robot='+encodeURIComponent(selection.robot),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:selection.detail.id,head:selection.detail.head,choice:choice})}),data=await response.json();if(!response.ok||!data.ok)throw new Error(data.message||'处理失败');showSnackbar('已保存冲突处理结果，在线容器将在后续同步中应用');await showRemoteResourceConflicts();
}catch(e){showSnackbar('处理同步冲突失败：'+e.message)}
}

// Read protected downloads in the same authenticated WebView, including environment routing.
var sessionFileDownloadBusy=false;
async function downloadSessionFile(url,options,fallbackName,button,isCurrent){
if(sessionFileDownloadBusy)return;
sessionFileDownloadBusy=true;
var original=button&&button.innerHTML,timer=setTimeout(function(){if(button){button.classList.add('file-download-loading');button.innerHTML='<span class="material-icons">hourglass_top</span><span>下载中…</span>'}},180);
if(button){button.setAttribute('aria-disabled','true');button.disabled=true}
try{
var response=await api(url,options);
if(!response.ok){var error;try{error=await response.json()}catch(ignore){}throw new Error(error&&(error.message||error.error)||'下载失败（HTTP '+response.status+'）')}
if(isCurrent&&!isCurrent())throw new Error('会话已切换，请重新下载');
var blob=await response.blob();if(blob.size>20*1024*1024)throw new Error('文件超过 20 MiB 下载限制');
var disposition=response.headers.get('Content-Disposition')||'',match=disposition.match(/filename\*=UTF-8''([^;]+)/i),name=fallbackName||'download';
if(match)try{name=decodeURIComponent(match[1])}catch(ignore){}
if(typeof window.starweaveSaveFile==='function'){
var saved=await window.starweaveSaveFile(blob,name);showSnackbar(saved&&saved.cancelled?'已取消保存':'文件已保存');
}else{
// Old mobile clients cannot save blob URLs. Explain the required update instead of silently failing.
if(window.starweaveMobileControlsInstalled)throw new Error('请更新客户端后保存文件');
var objectUrl=URL.createObjectURL(blob),link=document.createElement('a');link.href=objectUrl;link.download=name;document.body.appendChild(link);link.click();link.remove();setTimeout(function(){URL.revokeObjectURL(objectUrl)},60000);
showSnackbar('已开始下载');
}
}catch(error){showSnackbar(error.message||'下载失败')}
finally{clearTimeout(timer);sessionFileDownloadBusy=false;if(button){button.classList.remove('file-download-loading');button.innerHTML=original;button.disabled=false;button.removeAttribute('aria-disabled')}}
}
if(typeof document!=='undefined'&&typeof document.addEventListener==='function')document.addEventListener('click',function(event){
var link=event.target&&event.target.closest?event.target.closest('#starFileDownload,#teamSessionFileDownload'):null;if(!link)return;
event.preventDefault();
var url=link.getAttribute('href');if(!url)return;
downloadSessionFile(url,undefined,link.id==='starFileDownload'?document.getElementById('starFileName').textContent:document.getElementById('teamSessionFileName').textContent,link);
},true); // Claim protected downloads before the registry navigation listener runs.

function renderSessionResourceImage(viewer,file){
var type=file.mediaType||file.contentType;
function failed(){viewer.innerHTML='<div class="resource-empty"><span class="material-icons">broken_image</span><strong>图片无法解码</strong><small>可尝试下载原文件查看</small></div>'}
if(['image/png','image/jpeg','image/gif','image/webp'].indexOf(type)<0||typeof file.contentBase64!=='string'||file.contentBase64.length>27962028){failed();return}
var image=document.createElement('img');image.className='resource-image';image.alt=file.fileName||'图片';
image.onerror=function(){if(image.parentNode===viewer)failed()};
viewer.innerHTML='';viewer.appendChild(image);image.src='data:'+type+';base64,'+file.contentBase64;
}
