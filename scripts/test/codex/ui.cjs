const {chromium}=require('playwright');
const assert=require('node:assert/strict');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_BIN,headless:true});
 try{
 for (const width of [390,1280]) for (const colorScheme of ['dark','light']) {
 const p=await browser.newPage({viewport:{width,height:900},colorScheme});
 const errors=[];
 p.on('pageerror',e=>errors.push(e.message));
 await p.setContent('<div id="dlgTitle"></div><div id="dlgBody"></div><button id="robotDialogSubmit"></button>');
 await p.evaluate(()=>{
 Object.assign(window,{nextRobotCopyName:name=>name+"-copy",providerReleaseCache:{},environmentGate:{version:0},config:{robots:[{agentProvider:'CODEX_ACP',providerVersion:'2.14.0',name:'mock',workDir:'/tmp'}]},esc:String,api:async(url,req)=>{
 let r=req?JSON.parse(req.body):{};
 const data=url.includes('releases')?{versions:url.endsWith('=CODEX')?['0.177.1','0.176.1']:['2.14.0'],installedVersions:['0.177.1']}:
 r.action==='test'?{account:'chatgpt',choices:2}:{models:[{id:'astra[medium]',name:'Astra · medium'}]};
 return {ok:true,json:async()=>data};
 }});
 });
 for(const f of ['providers','agents'])await p.addScriptTag({path:'cmd-proxy-app/src/main/resources/configui/assets/js/'+f+'.js'});
 await p.evaluate(()=>{for(const f of ['showDialog','renderTeamSharedOwners','renderSubAgents','renderContacts','switchRobotTab'])window[f]=()=>{};openRobotDialog(0,'edit')});
 assert.equal(await p.inputValue('#dProvider'),'CODEX_ACP');
 await p.selectOption('#dProvider','CODEX');
 assert.equal(await p.inputValue('#dCodexPolicy'),'ALLOW_ALWAYS');
 await p.selectOption('#dProviderVersion','0.177.1');
 await p.click('#codexNativeGroup button');
 console.log(await p.textContent('#codexNativeStatus'),await p.textContent('#dProviderVersion'));
 assert.equal(await p.evaluate(()=>robotModelRequest('list').providerVersion),'0.177.1');
 await p.selectOption('#dProvider','CODEX_ACP');
 assert.equal(await p.inputValue('#dProviderVersion'),'');
 assert.equal(await p.isVisible('#codexNativeGroup'),false);
 for (const [provider,policy,mode,expected] of [
   ['CODEX_ACP','REJECT','edit','REJECT'],['CODEX_ACP',null,'copy','REJECT'],
   ['CODEX',null,'edit','REJECT'],['CODEX','ALLOW_ONCE','edit','ALLOW_ONCE']]) {
   await p.evaluate(([agentProvider,permissionPolicy,mode])=>{
     Object.assign(config.robots[0],{agentProvider,permissionPolicy});
     openRobotDialog(0,mode);
   },[provider,policy,mode]);
   await p.selectOption('#dProvider','CODEX');
   assert.equal(await p.inputValue('#dCodexPolicy'),expected);
 }
 assert.deepEqual(errors,[]);
 await p.close();
 console.log('Browser checks passed',width,colorScheme);
 }
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
