// node cmd-proxy-app/src/test/js/environment-switch-browser-test.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('playwright');
const root = path.resolve(__dirname, '../../main/resources/configui');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace(/<script[^>]*src="https?:[^>]*><\/script>/g, '')
    .replace(/<link[^>]*href="https?:[^>]*>/g, '')
    .replace('<script src="/assets/js/app.js"></script>', '');
const server = http.createServer((req,res) => {
    if(req.url.startsWith('/assets/')) {
        res.setHeader('Content-Type',req.url.includes('.css')?'text/css':'application/javascript');
        res.end(fs.readFileSync(path.join(root,req.url.split('?')[0])));
    } else {res.setHeader('Content-Type','text/html');res.end(html);}
});
(async()=>{
    await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
    const browser=await chromium.launch({executablePath:process.env.CHROME_BIN||'/usr/bin/google-chrome',headless:true,args:['--no-sandbox']});
    try {
        for(const width of [1440,390]) {
            const page=await browser.newPage({viewport:{width,height:900}}),errors=[],calls=[];
            let failSessions=false,releaseSidebar,configSnapshot=null,registrySnapshot={},configResponseGate=null;
            const sidebarWait=new Promise(resolve=>{releaseSidebar=resolve;});
            page.on('pageerror',error=>errors.push(error.stack));
            await page.route('**/api/**',async route=>{
                const url=new URL(route.request().url()),p=url.pathname,id=url.searchParams.get('instance');
                calls.push({p,id});
                if(id==='remote-a'&&(p.endsWith('/stats')||p==='/api/starweave/v1/teams'||p==='/api/mcp-auth/v1/servers'))await sidebarWait;
                let data={};
                if(p==='/api/registry/access')data={authenticated:true};
                if(p==='/api/config')data=configSnapshot||{robots:[{name:id,agentProvider:'JAVA_PI_ACP',enabled:false}],channels:[],chatterIds:[],configUi:{port:10528}};
                if(p==='/api/config'&&configResponseGate)await configResponseGate;
                if(p==='/api/registry/settings')data=registrySnapshot;
                if(p==='/api/channels/status')data={statuses:{},errors:{}};
                if(p==='/api/item-refresh-status')data={robots:{},channels:{}};
                if(p==='/api/team/sharing-status')data={grants:[]};
                if(p==='/api/starweave/v1/sessions')data={accepted:true,data:{sessions:[]}};
                if(p==='/api/starweave/v1/teams')data={accepted:true,data:{data:{teams:[]}}};
                if(p==='/api/channels/binding-targets')data={sessions:[],teams:[]};
                if(p==='/api/mcp-auth/v1/servers')data={servers:Array.from({length:{local:1,'remote-a':2,'remote-b':0}[id]||0},
                    (_,index)=>({serverId:'tool-server-'+index}))};
                if(p==='/api/mcp-auth/v1/principals')data={principals:[]};
                const failed=failSessions&&id==='remote-b'&&p==='/api/starweave/v1/sessions';
                try{await route.fulfill({status:failed?503:200,contentType:'application/json',body:JSON.stringify(data)});}catch(error){if(!page.isClosed())throw error;}
            });
            await page.goto(`http://127.0.0.1:${server.address().port}`,{waitUntil:'domcontentloaded'});
            await page.evaluate(()=>{
                installEnvironmentGuards();showSnackbar=text=>{window.lastNotice=text;};
                curInstance={instanceId:'local',displayName:'Local'};
                instances=[curInstance,{instanceId:'remote-a',displayName:'A',remote:true,online:true},{instanceId:'remote-b',displayName:'B',remote:true,online:true}];
                activePage='acp';renderEnvTabs();
            });
            await page.evaluate(()=>loadConfig());
            await page.waitForFunction(()=>document.getElementById('mcpServerCount').textContent==='1');
            assert.ok(!calls.some(x=>x.p==='/api/mcp-auth/v1/principals'));
            // Sidebar responses remain blocked; the visible page must still finish switching.
            await page.evaluate(()=>switchInstance('remote-a'));
            assert.equal(await page.evaluate(()=>environmentGate.switching),false);
            assert.equal(await page.evaluate(()=>document.querySelector('.app-layout').inert),false);
            assert.equal(await page.evaluate(()=>lastNotice),'已切换到 A');
            assert.match(await page.locator('#robotList').innerText(),/remote-a/);
            assert.equal(calls.filter(x=>x.p==='/api/registry/access'&&x.id==='remote-a').length,1);
            assert.ok(!calls.some(x=>x.p==='/api/channels/binding-targets'||x.p==='/api/mcp-auth/v1/principals'||x.p==='/api/registry/settings'));
            assert.equal(await page.locator('#mcpServerCount').textContent(),'…');
            releaseSidebar();
            await page.waitForFunction(()=>document.getElementById('taskCount').textContent==='0'&&
                document.getElementById('mcpServerCount').textContent==='2'&&environmentGate.reads.size===0);
            // Lazy pages query the selected environment when entered.
            await page.evaluate(()=>switchPage('mcp-auth'));
            await page.waitForFunction(()=>environmentGate.reads.size===0);
            assert.equal(calls.filter(x=>x.id==='remote-a'&&x.p==='/api/mcp-auth/v1/servers').length,2);
            assert.equal(calls.filter(x=>x.id==='remote-a'&&x.p==='/api/mcp-auth/v1/principals').length,1);
            failSessions=true;
            await page.evaluate(()=>{activePage='sessions';return switchInstance('remote-b');});
            assert.equal(await page.evaluate(()=>curInstance.instanceId),'remote-a');
            assert.equal(await page.evaluate(()=>environmentGate.recoveryRequired),false);
            assert.match(await page.evaluate(()=>lastNotice),/失败，仍在原环境/);
            failSessions=false;
            await page.evaluate(()=>{activePage='acp';return switchInstance('remote-b');});
            await page.waitForFunction(()=>environmentGate.reads.size===0&&document.getElementById('taskCount').textContent==='0'&&
                document.getElementById('mcpServerCount').textContent==='0');
            assert.match(await page.locator('#robotList').innerText(),/remote-b/);
            assert.equal(await page.evaluate(()=>location.hash),'#instance=remote-b');
            configSnapshot={_configVersion:'new',robots:[{name:'new-robot',agentProvider:'JAVA_PI_ACP',enabled:false}],
                channels:[{id:'new-channel',type:'WECOM_WS',enabled:false}],
                externalTaskApis:[{id:'new-external',name:'new-external'}],
                agentGateways:[{id:'new-gateway',name:'new-gateway'}],configUi:{port:10529}};
            await page.locator('.nav-item[data-page="acp"]').click();
            await page.waitForFunction(()=>document.getElementById('robotList').textContent.includes('new-robot'));
            configSnapshot={...configSnapshot,_configVersion:'channel-revision',
                channels:[{id:'updated-channel',type:'WECOM_WS',enabled:false}]};
            await page.locator('.nav-item[data-page="channels"]').click();
            await page.waitForFunction(()=>config._configVersion==='channel-revision');
            for (const id of ['updated-channel','new-external','new-gateway']) {
                assert.ok(await page.evaluate(value=>document.getElementById('page-channels').textContent.includes(value),id));
            }
            configSnapshot={...configSnapshot,_configVersion:'settings-revision',configUi:{port:10531}};
            registrySnapshot={displayName:'saved-name',configVersion:'registry-version'};
            await page.locator('.nav-item[data-page="basic"]').click();
            await page.waitForFunction(()=>document.getElementById('cfgPort').value==='10531'&&
                document.getElementById('registryDisplayName').value==='saved-name');
            configSnapshot={...configSnapshot,_configVersion:'in-flight-revision',configUi:{port:10535}};
            let releaseConfig;
            configResponseGate=new Promise(resolve=>{releaseConfig=resolve;});
            const queuedRead=page.waitForRequest(request=>new URL(request.url()).pathname==='/api/config');
            await page.locator('.nav-item[data-page="basic"]').click();
            await queuedRead;
            await page.locator('#cfgPort').fill('10532');
            await page.locator('#registryDisplayName').fill('registry-draft');
            const completedRead=page.waitForResponse(response=>new URL(response.url()).pathname==='/api/config');
            configResponseGate=null;
            releaseConfig();
            await completedRead;
            configSnapshot={...configSnapshot,_configVersion:'other-tab-save',configUi:{port:10533}};
            registrySnapshot={displayName:'other-registry-save',configVersion:'other-registry-version'};
            const configReads=calls.filter(x=>x.p==='/api/config').length;
            await page.locator('.nav-item[data-page="acp"]').click();
            await page.locator('.nav-item[data-page="basic"]').click();
            await page.waitForFunction(()=>registryState.configVersion==='other-registry-version');
            assert.equal(calls.filter(x=>x.p==='/api/config').length,configReads);
            assert.equal(await page.locator('#cfgPort').inputValue(),'10532');
            assert.equal(await page.locator('#registryDisplayName').inputValue(),'registry-draft');
            assert.deepEqual(await page.evaluate(()=>[config._configVersion,registryDraftVersion]),['settings-revision','registry-version']);
            assert.ok(calls.filter(x=>x.p==='/api/config').slice(-3).every(x=>x.id==='remote-b'));
            assert.deepEqual(errors,[]);
            console.log(`PASS environment switching, tab refresh and configuration drafts at ${width}px`);
            await page.close();
        }
    } finally {await browser.close();await new Promise(resolve=>server.close(resolve));}
})().catch(error=>{console.error(error);process.exitCode=1;});
