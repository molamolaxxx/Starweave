const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const {chromium} = require('playwright');

const root = path.resolve(__dirname, '../../main/resources/configui');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
  .replace(/<script[^>]*src="https?:[^>]*><\/script>/g, '')
  .replace(/<link[^>]*href="https?:[^>]*>/g, '')
  .replace('<script src="/assets/js/app.js"></script>', '');
const readers = new Set();
const server = http.createServer((req, res) => {
  if (req.url.startsWith('/api/starweave/v1/tasks/notifications?')) {
    res.writeHead(200, {'Content-Type': 'text/event-stream'});
    readers.add(res);
    res.write(': ready\n\n');
    res.on('close', () => readers.delete(res));
  } else if (req.url.startsWith('/assets/')) {
    const file = path.join(root, req.url.split('?')[0]);
    if (!fs.existsSync(file)) { res.writeHead(404); res.end(); return; }
    res.setHeader('Content-Type', file.endsWith('.css') ? 'text/css' : 'application/javascript');
    res.end(fs.readFileSync(file));
  } else {
    res.setHeader('Content-Type', 'text/html');
    res.end(html);
  }
});

(async () => {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
    headless: true, args: ['--no-sandbox','--no-proxy-server','--host-resolver-rules=MAP starweave-test.invalid 127.0.0.1']});
  const context = await browser.newContext({permissions: ['notifications']});
  try {
    const pages = [];
    for (const width of [1440, 390]) {
      const page = await context.newPage({viewport: {width, height: 850}});
      pages.push(page);
      await page.goto(`http://127.0.0.1:${server.address().port}`);
      await page.evaluate(() => {
        var admin = {id:'confirm',name:'用户确认事项',status:'PENDING_CONFIRMATION',revision:1,contentVersion:1,
          assignee:{surface:'ADMIN',displayNameSnapshot:'用户（admin）'},assignmentState:'ASSIGNED'};
        var closed = {...admin,id:'done',name:'确认历史',status:'COMPLETED'};
        var other = {id:'other',name:'Agent 事项',status:'COMPLETED',assignmentState:'ASSIGNED'};
        instances = [{instanceId:'local'},{instanceId:'remote'}];
        curInstance = instances[0];
        ensureRegistryEnvironmentAccess = async () => true;
        switchInstance = async id => { curInstance = instances.find(env => env.instanceId === id); taskState = newTaskState(); };
        api = async (url, options) => {
          const mine = url.includes('adminOnly=true');
          const all = [admin,closed,other].filter(task => !mine || task.assignee?.surface === 'ADMIN');
          const status = new URL(url, location.origin).searchParams.get('status');
          let data;
          if(url.includes('/stats')) {
            data = Object.fromEntries(taskStatuses.map(k => [k, all.filter(t => t.status === k).length]));
          } else if(url.endsWith('/confirm/status')) {
            if(JSON.parse(options.body).status !== 'COMPLETED') throw new Error('unexpected status');
            admin.status = 'COMPLETED';
            data = {task:admin};
          } else if(url.endsWith('/confirm')) {
            data = {task:admin};
          } else {
            const items = all.filter(task => !status || task.status === status);
            data = {items,total:items.length,page:1};
          }
          return new Response(JSON.stringify({accepted:true,data}));
        };
        taskNotificationReady = true;
        syncTaskNotificationStreams();
        switchPage('tasks');
      });
      await page.waitForFunction(() => document.querySelector('.task-stat.completed strong')?.textContent === '2');
      await page.locator('.task-stat.mine').click();
      await page.waitForFunction(() => document.querySelector('.task-stat.completed strong')?.textContent === '1');
      assert.doesNotMatch(await page.locator('#taskList').innerText(), /Agent 事项/);
      await page.locator('.task-stat.completed').click();
      await page.waitForFunction(() => !document.getElementById('taskList').textContent.includes('用户确认事项'));
      assert.equal(await page.locator('.task-stat.pending-confirmation strong').textContent(), '1');
      await page.locator('.task-stat.mine').click();
      await page.waitForFunction(() => document.querySelector('.task-stat.completed strong')?.textContent === '2');
    }
    await pages[0].evaluate(async () => waitForTaskNotificationWorker(await registerTaskNotificationWorker()));
    assert.equal(readers.size, 1, 'tabs share one SSE connection');
    const serviceWorker = context.serviceWorkers()[0];
    await serviceWorker.evaluate(() => {
      self.shownTasks = [];
      const show = self.registration.showNotification.bind(self.registration);
      self.registration.showNotification = (title, options) => {
        self.shownTasks.push({title, options});
        return show(title, options);
      };
    });
    const event = {eventId: 'test-event', taskId: 'confirm', instanceId: 'remote'};
    for (const reader of readers) reader.write('event: task-assigned\ndata: '+JSON.stringify(event)+'\n\n');
    let link;
    for (let attempt=0;attempt<50&&!link;attempt++){
      link=await serviceWorker.evaluate(()=>self.shownTasks?.find(item=>item.options.tag==='test-event')?.options.data.url);
      if(!link)await new Promise(resolve=>setTimeout(resolve,100));
    }
    assert.ok(link,'the service worker displayed the system notification');
    await pages[1].evaluate(link => { location.hash = new URL(link).hash; }, link);
    await pages[1].waitForFunction(() => curInstance.instanceId === 'remote' &&
      document.querySelector('.task-notification-focus')?.textContent.includes('用户确认事项'));
    assert.match(await pages[1].locator('#taskList').innerText(), /确认历史/);
    await pages[1].locator('.task-notification-focus button[title="查看"]').click();
    await pages[1].locator('#taskConfirmButton').click();
    await pages[1].waitForFunction(() => document.querySelector('.task-stat.completed strong')?.textContent === '2');
    assert.equal(await pages[1].locator('.task-stat.mine strong').textContent(), '0');
    await context.close();
    const httpContext = await browser.newContext();
    const httpPages = [];
    for (let i=0;i<2;i++){
      const page=await httpContext.newPage();
      httpPages.push(page);
      await page.route('**/favicon.ico', route => route.abort());
      await page.goto(`http://starweave-test.invalid:${server.address().port}`);
      assert.equal(await page.evaluate(()=>window.isSecureContext),false);
      await page.evaluate(() => {
        instances=[{instanceId:'remote'}];
        taskNotificationReady=true;
        window.openTaskNotification=(instance,task)=>window.openedTask={instance,task};
        syncTaskNotificationStreams();
      });
    }
    await httpPages[1].bringToFront();
    await Promise.all(httpPages.map(page=>page.waitForFunction(()=>taskNotificationStream?.readyState===EventSource.OPEN)));
    assert.equal(readers.size,2);
    for (const reader of readers) reader.write('event: task-assigned\ndata: '+JSON.stringify({
      eventId:'http-test-event',taskId:'http-task',instanceId:'remote'
    })+'\n\n');
    await Promise.any(httpPages.map(page=>page.locator('.task-notification-toast').waitFor({timeout:3000})));
    await Promise.all(httpPages.map(page=>page.evaluate(()=>new Promise(resolve=>setTimeout(resolve,500)))));
    const counts=await Promise.all(httpPages.map(page=>page.locator('.task-notification-toast').count()));
    assert.equal(counts.reduce((sum,count)=>sum+count,0),1,'one in-page reminder across HTTP tabs');
    const notified=httpPages[counts.indexOf(1)];
    await notified.getByRole('button',{name:/有待办需要确认/}).click();
    assert.deepEqual(await notified.evaluate(()=>window.openedTask),{instance:'remote',task:'http-task'});
    await httpContext.close();
    console.log('In-page reminder on non-secure HTTP passed, including cross-tab dedup and task navigation.');
    console.log('Admin assignments, personal statistics, browser notification and deep link passed.');
  } finally {
    await browser.close();
    for (const reader of readers) reader.end();
    server.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
