var mcpAuthLoadSequence = 0;
var mcpAuthCountSequence = 0;
var mcpToolPicker = null;

async function loadMcpServers() {
    var runtime = mcpAuthRuntime;
    var sequence = ++mcpAuthCountSequence;
    try {
        var response = await api('/api/mcp-auth/v1/servers', {cache:'no-store'});
        if (!response.ok) throw new Error('工具服务加载失败');
        var data = await response.json();
        if (!Array.isArray(data.servers)) throw new Error('工具服务数据无效');
        if (runtime === mcpAuthRuntime && sequence === mcpAuthCountSequence) {
            runtime.serverCount = data.servers.length;
            renderMcpServerCount();
        }
        return data.servers;
    } catch (error) {
        if (runtime === mcpAuthRuntime && sequence === mcpAuthCountSequence && runtime.serverCount == null) {
            runtime.serverCount = '—';
            renderMcpServerCount();
        }
        throw error;
    }
}

async function loadMcpServerCount() {
    try { await loadMcpServers(); } catch (error) { /* The sidebar already reflects the load failure. */ }
}

async function loadMcpAuth(button) {
    return runButtonAction(button, '刷新中…', async function () {
        var runtime = mcpAuthRuntime;
        var sequence = ++mcpAuthLoadSequence;
        try {
            var data = await Promise.all([
                loadMcpServers(),
                api('/api/mcp-auth/v1/principals', {cache:'no-store'})
            ]);
            if (!data[1].ok) throw new Error('工具权限数据加载失败');
            var principals = await data[1].json();
            if (runtime !== mcpAuthRuntime || sequence !== mcpAuthLoadSequence) return;

            var previous = new Map(runtime.servers.map(function (server) { return [server.serverId, server]; }));
            runtime.servers = data[0].map(function (server) {
                var current = previous.get(server.serverId);
                if (!current || !current.draft) return server;
                if (current.policySaving) return current;
                server.draft = current.draft;
                server.policySaveStatus = current.policySaveStatus;
                return server;
            });
            runtime.principals = principals.principals || [];
            runtime.loadError = '';
            renderMcpAuth();
        } catch (error) {
            if (runtime !== mcpAuthRuntime || sequence !== mcpAuthLoadSequence) return;
            runtime.loadError = error.message;
            if (runtime.servers.length) showSnackbar(error.message);
            else renderMcpAuth();
        }
    });
}

function mcpToolName(tool) {
    return typeof tool === 'string' ? tool : (tool && tool.name) || '';
}

function mcpPolicyValues(server) {
    var tools = server.requiredToolNames;
    if (!Array.isArray(tools)) {
        tools = server.authEnabled ? (server.tools || []).map(mcpToolName).filter(Boolean) : [];
    }
    return {
        authEnabled: !!server.authEnabled,
        requiredToolNames: tools.slice(),
        allowedPrincipalIds: (server.allowedPrincipalIds || []).slice(),
        expectedVersion: server.editVersion
    };
}

function mcpPolicyDraft(server) {
    if (!server.draft) server.draft = mcpPolicyValues(server);
    return server.draft;
}

function renderMcpServerCount() {
    var count = document.getElementById('mcpServerCount');
    if (count) count.textContent = mcpAuthRuntime.serverCount == null ? '…' : mcpAuthRuntime.serverCount;
}

function renderMcpAuth() {
    var runtime = mcpAuthRuntime;
    renderMcpServerCount();
    var container = document.getElementById('mcpAuthList');
    if (!container) return;
    if (!runtime.servers.length) {
        container.innerHTML = runtime.loadError
            ? '<div class="filter-empty"><span class="material-icons">error_outline</span><p>'+esc(runtime.loadError)+'</p></div>'
            : '<div class="filter-empty"><span class="material-icons">auto_awesome</span><p>还没有工具服务</p><small>工具服务连接到 Starweave 后会显示在这里</small></div>';
        return;
    }
    container.innerHTML = runtime.servers.map(renderMcpAuthCard).join('');
}

function mcpAuthToolNames(server, policy) {
    return Array.from(new Set((server.tools || []).map(mcpToolName).filter(Boolean)
        .concat(policy.requiredToolNames)));
}

function mcpAuthToolCount(selected, total) {
    return total ? '已选 '+selected+' / '+total : '暂无工具';
}

function renderMcpAuthSaveStatus(server, index) {
    if (server.policySaveStatus === 'saving') {
        return '<span class="button-loading-spinner" aria-hidden="true"></span>'
            +'<span class="toggle-desc" role="status">保存中…</span>';
    }
    if (server.policySaveStatus === 'failed') {
        return '<span class="mcp-auth-error" role="status">保存失败</span>'
            +'<button type="button" class="btn btn-secondary btn-sm" onclick="saveMcpAuth('+index+')">重试</button>';
    }
    return '';
}

function renderMcpAuthCard(server, index) {
    var policy = server.draft || mcpPolicyValues(server);
    var tools = mcpAuthToolNames(server, policy);
    return '<div class="card" id="mcpAuthCard_'+index+'">'
        +'<div class="card-header"><h2>'+esc(server.name || server.serverId)
        +(server.name && server.name !== server.serverId ? ' <small>'+esc(server.serverId)+'</small>' : '')
        +'</h2><span class="status-badge '+(server.online ? 'running' : '')+'">'+(server.online ? '已注册' : '历史配置')+'</span></div>'
        +'<div class="card-body"><fieldset class="mcp-auth-fields"'+(server.policySaving ? ' disabled' : '')+'>'
        +'<div class="toggle-row"><div><div class="toggle-label">启用白名单</div>'
        +'<div class="toggle-desc">所选工具仅允许白名单中的用户调用。无用户身份的来源沿用现有放行规则。</div></div>'
        +'<label class="switch"><input type="checkbox" id="mcpAuthEnabled_'+index+'" aria-label="启用白名单"'
        +(policy.authEnabled ? ' checked' : '')
        +' onchange="changeMcpAuthEnabled('+index+',this)"><span class="slider"></span></label></div>'
        +'<div class="mcp-auth-tool-summary"><div><div class="section-title">需要鉴权的工具</div>'
        +'<div class="toggle-desc" id="mcpAuthToolCount_'+index+'">'
        +mcpAuthToolCount(policy.requiredToolNames.length, tools.length)+'</div></div>'
        +'<button class="btn btn-secondary btn-sm" type="button" id="mcpAuthChooseTools_'+index+'"'
        +' aria-haspopup="dialog" onclick="openMcpToolPicker('+index+')"'+(tools.length ? '' : ' disabled')
        +'>选择工具</button></div>'
        +'<div id="mcpAuthError_'+index+'" class="mcp-auth-error" role="status"></div>'
        +'<div class="section-title">用户 ID 白名单</div>'
        +'<div id="mcpAuthUsers_'+index+'" class="chip-list">'+renderMcpAuthUsers(policy.allowedPrincipalIds,index)+'</div>'
        +'<div class="field-group mcp-auth-user-field"><label for="mcpAuthSearch_'+index+'">添加用户</label>'
        +'<div class="chip-input-row"><input type="search" id="mcpAuthSearch_'+index+'" autocomplete="off"'
        +' placeholder="搜索名称、用户 ID 或最新消息" aria-controls="mcpAuthCandidates_'+index+'" aria-expanded="false"'
        +' onfocus="showMcpAuthCandidates('+index+')" onclick="if(this.getAttribute(\'aria-expanded\')===\'false\')showMcpAuthCandidates('+index+')"'
        +' oninput="showMcpAuthCandidates('+index+')"'
        +' onkeydown="handleMcpAuthSearch('+index+',event)">'
        +'<button class="btn btn-secondary btn-sm" type="button" onclick="addMcpAuthIds('+index+')">'
        +'<span class="material-icons" aria-hidden="true">add</span>添加 ID</button></div>'
        +'<div id="mcpAuthCandidates_'+index+'" class="mcp-auth-candidates" aria-label="匹配的企微用户" hidden></div></div>'
        +'</fieldset><div id="mcpAuthSaveStatus_'+index+'" class="mcp-auth-save-status">'
        +renderMcpAuthSaveStatus(server,index)+'</div></div></div>';
}

function renderMcpAuthUsers(ids, index) {
    var known = new Map(mcpAuthRuntime.principals.map(function (user) { return [user.principalId, user]; }));
    return ids.map(function (id) {
        var user = known.get(id);
        var title = user && user.lastMessagePreview ? '最新消息：'+user.lastMessagePreview : id;
        var label = user && user.displayName && user.displayName !== id ? user.displayName+' · '+id : id;
        return '<span class="chip" title="'+esc(title)+'">'+esc(label)
            +'<button type="button" class="mcp-auth-chip-remove" aria-label="'+esc('移除 '+label)+'" data-id="'+esc(id)
            +'" onclick="editMcpAuthUsers('+index+',this.dataset.id,false)"><span class="material-icons" aria-hidden="true">close</span></button></span>';
    }).join('') || '<span class="toggle-desc">白名单为空</span>';
}

function showMcpAuthCandidates(index) {
    var server = mcpAuthRuntime.servers[index];
    var input = document.getElementById('mcpAuthSearch_'+index);
    var candidates = document.getElementById('mcpAuthCandidates_'+index);
    var selected = new Set((server.draft || mcpPolicyValues(server)).allowedPrincipalIds);
    var query = input.value.trim().toLowerCase();
    var matches = mcpAuthRuntime.principals.filter(function (user) {
        return !selected.has(user.principalId) && [user.principalId, user.displayName, user.lastMessagePreview]
            .some(function (value) { return String(value || '').toLowerCase().includes(query); });
    });
    candidates.innerHTML = matches.map(function (user) {
        return '<button type="button" class="model-option" data-id="'+esc(user.principalId)
            +'" onclick="editMcpAuthUsers('+index+',this.dataset.id,true)">'
            +'<span class="model-option-name">'+esc(user.displayName || user.principalId)+'</span>'
            +'<span class="model-option-detail">用户 ID：'+esc(user.principalId)+'</span>'
            +(user.lastMessagePreview ? '<span class="model-option-detail" title="'+esc(user.lastMessagePreview)+'">最新消息：'+esc(user.lastMessagePreview)+'</span>' : '')
            +'</button>';
    }).join('') || '<div class="model-option-empty">'+(query ? '没有匹配的用户，可以手动添加用户 ID' : '暂无可添加的企微用户')+'</div>';
    candidates.hidden = false;
    input.setAttribute('aria-expanded','true');
}

function hideMcpAuthCandidates(candidates) {
    candidates.hidden = true;
    candidates.parentElement.querySelector('input').setAttribute('aria-expanded','false');
}

function dismissMcpAuthCandidates(event) {
    document.querySelectorAll('#mcpAuthList .mcp-auth-candidates:not([hidden])').forEach(function (candidates) {
        var input = candidates.parentElement.querySelector('input');
        if (event.target !== input && !candidates.contains(event.target)) hideMcpAuthCandidates(candidates);
    });
}

document.addEventListener('click', dismissMcpAuthCandidates, true);
document.addEventListener('focusin', dismissMcpAuthCandidates);

function handleMcpAuthSearch(index, event) {
    var candidates = document.getElementById('mcpAuthCandidates_'+index);
    if (event.key === 'Escape' && !candidates.hidden) {
        event.preventDefault();
        hideMcpAuthCandidates(candidates);
    } else if (event.key === 'ArrowDown') {
        event.preventDefault();
        if (candidates.hidden) showMcpAuthCandidates(index);
        var first = candidates.querySelector('button');
        if (first) first.focus();
    } else if (event.key === 'Enter') {
        event.preventDefault();
        var match = candidates.hidden ? null : candidates.querySelector('button');
        if (match) match.click();
        else addMcpAuthIds(index);
    }
}

function addMcpAuthIds(index) {
    var input = document.getElementById('mcpAuthSearch_'+index);
    var ids = input.value.split(/[,，\n]+/).map(function (id) { return id.trim(); }).filter(Boolean);
    if (!ids.length) return;
    input.value = '';
    editMcpAuthUsers(index, ids, true);
}

function editMcpAuthUsers(index, ids, add) {
    var server = mcpAuthRuntime.servers[index];
    if (!server || server.policySaving) return;
    var before = (server.draft || mcpPolicyValues(server)).allowedPrincipalIds;
    var after = add
        ? Array.from(new Set(before.concat(ids)))
        : before.filter(function (id) { return id !== ids; });
    if (before.length === after.length) return;
    mcpPolicyDraft(server).allowedPrincipalIds = after;
    document.getElementById('mcpAuthUsers_'+index).innerHTML = renderMcpAuthUsers(after,index);
    if (add) hideMcpAuthCandidates(document.getElementById('mcpAuthCandidates_'+index));
    return saveMcpAuth(index);
}

function changeMcpAuthEnabled(index, input) {
    var server = mcpAuthRuntime.servers[index];
    if (!server || server.policySaving) return;
    var policy = server.draft || mcpPolicyValues(server);
    var error = document.getElementById('mcpAuthError_'+index);
    error.textContent = '';
    if (input.checked && !policy.requiredToolNames.length) {
        input.checked = false;
        if (mcpAuthToolNames(server, policy).length) openMcpToolPicker(index, true);
        else error.textContent = '暂无可选工具';
        return;
    }
    mcpPolicyDraft(server).authEnabled = input.checked;
    return saveMcpAuth(index);
}

function openMcpToolPicker(index, enableOnConfirm) {
    var server = mcpAuthRuntime.servers[index];
    if (!server || server.policySaving) return;
    var policy = server.draft || mcpPolicyValues(server);
    var tools = mcpAuthToolNames(server, policy);
    if (!tools.length) return;
    mcpToolPicker = {
        runtime: mcpAuthRuntime,
        serverId: server.serverId,
        policy: policy,
        enableOnConfirm: !!enableOnConfirm,
        tools: tools,
        selected: new Set(policy.requiredToolNames),
        visible: []
    };
    var search = document.getElementById('mcpToolSearch');
    search.value = '';
    document.getElementById('mcpToolFilter').value = 'all';
    document.getElementById('mcpToolError').textContent = '';
    renderMcpToolPicker(true);
    showDialog('mcpToolDialog');
    document.getElementById('mcpToolTitle').focus({preventScroll:true});
}

function renderMcpToolPicker(resetScroll) {
    var picker = mcpToolPicker;
    var query = document.getElementById('mcpToolSearch').value.trim().toLowerCase();
    var selectedOnly = document.getElementById('mcpToolFilter').value === 'selected';
    picker.visible = picker.tools.filter(function (name) {
        return (!selectedOnly || picker.selected.has(name)) && name.toLowerCase().includes(query);
    });
    var list = document.getElementById('mcpToolList');
    list.innerHTML = picker.visible.map(function (name) {
        return '<label class="mcp-auth-tool"><input type="checkbox" value="'+esc(name)+'"'
            +(picker.selected.has(name) ? ' checked' : '')
            +' onchange="changeMcpToolSelection(this)"><span>'+esc(name)+'</span></label>';
    }).join('') || '<div class="mcp-tool-empty toggle-desc">'
        +(query ? '没有匹配的工具' : '暂无已选工具')+'</div>';
    if (resetScroll) list.scrollTop = 0;
    updateMcpToolPicker();
}

function updateMcpToolPicker() {
    var picker = mcpToolPicker;
    var bulk = document.getElementById('mcpToolBulk');
    var selectedCount = picker.visible.filter(function (name) { return picker.selected.has(name); }).length;
    bulk.parentElement.hidden = document.getElementById('mcpToolFilter').value === 'selected';
    bulk.disabled = !picker.visible.length;
    bulk.checked = selectedCount > 0 && selectedCount === picker.visible.length;
    bulk.indeterminate = selectedCount > 0 && !bulk.checked;
    document.getElementById('mcpToolSelectionCount').textContent = mcpAuthToolCount(picker.selected.size, picker.tools.length);
    if (picker.selected.size) document.getElementById('mcpToolError').textContent = '';
}

function changeMcpToolSelection(input) {
    if (input.checked) mcpToolPicker.selected.add(input.value);
    else mcpToolPicker.selected.delete(input.value);
    if (document.getElementById('mcpToolFilter').value === 'selected') {
        var row = input.closest('label');
        var next = row.nextElementSibling || row.previousElementSibling;
        if (next) {
            row.remove();
            mcpToolPicker.visible = mcpToolPicker.visible.filter(function (name) { return name !== input.value; });
            updateMcpToolPicker();
            next.querySelector('input').focus();
        } else {
            renderMcpToolPicker();
            document.getElementById('mcpToolFilter').focus();
        }
    } else {
        updateMcpToolPicker();
    }
}

function changeMcpToolResults(checked) {
    mcpToolPicker.visible.forEach(function (name) {
        if (checked) mcpToolPicker.selected.add(name);
        else mcpToolPicker.selected.delete(name);
    });
    renderMcpToolPicker();
}

function finishMcpToolPicker(apply) {
    var picker = mcpToolPicker;
    if (!picker) return;
    var index = picker.runtime === mcpAuthRuntime
        ? picker.runtime.servers.findIndex(function (server) { return server.serverId === picker.serverId; }) : -1;
    var server = picker.runtime.servers[index];
    if (apply && server && !picker.selected.size
        && (picker.enableOnConfirm || (server.draft || mcpPolicyValues(server)).authEnabled)) {
        document.getElementById('mcpToolError').textContent = '请至少选择一个工具';
        return;
    }
    closeDialog('mcpToolDialog');
    if (!server) return;
    var toggle = document.getElementById('mcpAuthEnabled_'+index);
    var trigger = picker.enableOnConfirm ? toggle : document.getElementById('mcpAuthChooseTools_'+index);
    trigger.focus();
    var original = picker.policy.requiredToolNames;
    if (apply && !server.policySaving
        && (picker.enableOnConfirm || original.length !== picker.selected.size
            || original.some(function (name) { return !picker.selected.has(name); }))) {
        var draft = mcpPolicyDraft(server);
        draft.expectedVersion = picker.policy.expectedVersion;
        draft.requiredToolNames = Array.from(picker.selected);
        if (picker.enableOnConfirm) toggle.checked = draft.authEnabled = true;
        document.getElementById('mcpAuthToolCount_'+index).textContent =
            mcpAuthToolCount(draft.requiredToolNames.length, mcpAuthToolNames(server, draft).length);
        return saveMcpAuth(index);
    }
}

function handleMcpToolPickerKey(event) {
    if (event.key === 'Escape') {
        event.preventDefault();
        finishMcpToolPicker(false);
    }
    if (event.key !== 'Tab') return;
    var first = document.getElementById('mcpToolSearch');
    var last = document.getElementById('mcpToolConfirm');
    if (event.shiftKey ? event.target === first || event.target.id === 'mcpToolTitle' : event.target === last) {
        event.preventDefault();
        (event.shiftKey ? last : first).focus();
    }
}

function updateMcpAuthSaveState(runtime, server) {
    if (runtime !== mcpAuthRuntime) return;
    var index = runtime.servers.indexOf(server);
    var card = document.getElementById('mcpAuthCard_'+index);
    if (!card) return;
    card.querySelector('fieldset').disabled = server.policySaving;
    document.getElementById('mcpAuthSaveStatus_'+index).innerHTML = renderMcpAuthSaveStatus(server,index);
}

async function saveMcpAuth(index) {
    var runtime = mcpAuthRuntime;
    var server = runtime.servers[index];
    if (!server || !server.draft || server.policySaving) return;
    var draft = server.draft;
    var errorNotice = document.getElementById('mcpAuthError_'+index);
    if (draft.authEnabled && !draft.requiredToolNames.length) {
        errorNotice.textContent = '请至少选择一个工具';
        return;
    }
    errorNotice.textContent = '';
    server.policySaving = true;
    server.policySaveStatus = null;
    updateMcpAuthSaveState(runtime, server);
    var timer = setTimeout(function () {
        server.policySaveStatus = 'saving';
        updateMcpAuthSaveState(runtime, server);
    }, 300);
    try {
        var response = await api('/api/mcp-auth/v1/policies', {
            method: 'PUT', headers: {'Content-Type':'application/json'},
            body: JSON.stringify(Object.assign({serverId:server.serverId}, draft))
        });
        if (response.configConflictHandled || runtime !== mcpAuthRuntime) return;
        var result = await response.json();
        if (!response.ok || !result.success) throw new Error(result.message || '保存失败');
        server.authEnabled = draft.authEnabled;
        server.requiredToolNames = draft.requiredToolNames;
        server.allowedPrincipalIds = draft.allowedPrincipalIds;
        server.editVersion = result.editVersion;
        server.draft = null;
        ++mcpAuthLoadSequence;
    } catch (error) {
        server.policySaveStatus = 'failed';
        if (runtime === mcpAuthRuntime) showSnackbar('工具权限保存失败：'+error.message);
    } finally {
        clearTimeout(timer);
        server.policySaving = false;
        if (server.policySaveStatus === 'saving') server.policySaveStatus = null;
        updateMcpAuthSaveState(runtime, server);
    }
}
